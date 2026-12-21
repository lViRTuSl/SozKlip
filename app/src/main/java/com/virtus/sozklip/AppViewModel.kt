package com.virtus.sozklip

import android.app.Application
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.virtus.sozklip.ai.*
import com.virtus.sozklip.data.*
import com.virtus.sozklip.render.AudioTools
import com.virtus.sozklip.render.VideoRenderer
import com.virtus.sozklip.render.VideoFrames
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

enum class Screen { HOME, SCENES, EXPORT }

class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val ctx get() = getApplication<Application>()
    val prefs = Prefs(app)
    private val http = OkHttpClient.Builder().dns(SafeDns.create()).connectTimeout(30, TimeUnit.SECONDS).readTimeout(180, TimeUnit.SECONDS).build()
    val ai = CloudAi(http, prefs)
    var quotaTick by mutableStateOf(0)

    /** Ana ekrandaki servis listesi için: kalan hak / anahtar durumu sorgusu. */
    fun checkQuotas() = viewModelScope.launch {
        Providers.all.filter { prefs.on(it) && (!it.needsKey || prefs.key(it).isNotBlank()) }
            .map { pr -> async { ai.check(pr) } }.awaitAll()
        quotaTick++
    }
    fun toggle(pr: Provider, on: Boolean) { prefs.setOn(pr, on); if (on) prefs.clearExhausted(pr); quotaTick++ }
    private fun saveToProject(name: String, bytes: ByteArray, mime: String) = ProjectStore.save(ctx, songTitle, name, bytes, mime)
    private val images = ImageGen(ai, prefs) { notice = it }
    private val work = File(app.filesDir, "work").apply { mkdirs() }

    var screen by mutableStateOf(Screen.HOME)
    var songName by mutableStateOf("")
    var songTitle by mutableStateOf("")
    var songDurationMs by mutableStateOf(0L)
    var lyricsText by mutableStateOf("")
    var extraPrompt by mutableStateOf("")
    var styleIdx by mutableStateOf(0)
    var aspect by mutableStateOf(Aspect.LANDSCAPE)
    var karaoke by mutableStateOf(true)
    var scenes by mutableStateOf(listOf<Scene>())
    var busy by mutableStateOf(false)
    var stage by mutableStateOf("")
    var progress by mutableStateOf(0f)
    var error by mutableStateOf<String?>(null)
    var outputUri by mutableStateOf<Uri?>(null)
    var social by mutableStateOf<String?>(null)
    var engineInfo by mutableStateOf("")
    /** Bir servis hata verip sıradakine geçildiğinde kısa bilgi. */
    var notice by mutableStateOf<String?>(null)

    private var lines: List<LyricLine> = emptyList()
    private var analysis: AudioTools.Analysis? = null
    private var bible = ""
    private var job: Job? = null
    private val songFile get() = File(work, "song.mp3")
    private val style get() = STYLES[styleIdx].desc
    private val gemini get() = Providers.byId("gemini")
    /** Zamanlama (sesi dinleme) yalnız Gemini ile yapılabilir. */
    private fun cloud(): GeminiCloud? = gemini.takeIf { prefs.usable(it) }?.let { GeminiCloud(prefs.key(it), http) }

    /** Etkin metin sağlayıcılarını sırayla dener. */
    private suspend fun askText(prompt: String, json: Boolean = true): Pair<String, String> {
        var last: Exception? = null
        var failed: String? = null
        for (pr in prefs.active(Kind.TEXT)) {
            failed?.let { notice = "$it; ${pr.name} kullanılıyor" }
            try { return ai.text(pr, prompt, json) to pr.name } catch (e: CancellationException) { throw e } catch (e: Exception) {
                last = e; failed = "${pr.name} hata verdi (${e.message?.take(60)})"
            }
        }
        throw last ?: Exception("etkin metin servisi yok")
    }

    // ---------- girişler ----------
    fun pickSong(uri: Uri) = viewModelScope.launch {
        error = null
        try {
            withContext(Dispatchers.IO) {
                ctx.contentResolver.openInputStream(uri)!!.use { i -> songFile.outputStream().use { i.copyTo(it) } }
            }
            songName = queryName(uri) ?: "şarkı.mp3"
            if (songTitle.isBlank()) songTitle = songName.substringBeforeLast('.').replace('_', ' ')
            busy = true; stage = "Şarkı analiz ediliyor…"
            analysis = withContext(Dispatchers.Default) { AudioTools.analyze(songFile.path) }
            songDurationMs = analysis!!.durationMs
        } catch (e: Exception) { error = "Ses dosyası okunamadı: ${e.message}" } finally { busy = false; stage = "" }
    }

    fun loadLyricsFile(uri: Uri) = viewModelScope.launch {
        lyricsText = withContext(Dispatchers.IO) { ctx.contentResolver.openInputStream(uri)?.bufferedReader()?.readText().orEmpty() }
    }

    private fun queryName(uri: Uri): String? = ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
        val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME); if (c.moveToFirst() && i >= 0) c.getString(i) else null
    }

    /** Sözleri şarkıya oturtur: 1) Groq Whisper kelime zamanları + hizalama, 2) Gemini sesi dinleyerek, 3) tahmini yayma. */
    private suspend fun alignAuto(parsed: List<LyricLine>, durationMs: Long, cl: GeminiCloud?): List<LyricLine> {
        val groq = Providers.byId("groq")
        val bytes = withContext(Dispatchers.IO) { songFile.readBytes() }
        if (prefs.usable(groq) && !prefs.exhausted(groq) && bytes.size < 25_000_000) {
            stage = "Şarkıdaki sözler dinleniyor (Whisper, kelime kelime)…"
            try {
                val tr = parsed.any { l -> l.text.any { it in "çğıöşüÇĞİÖŞÜ" } }
                val heard = ai.transcribeWords(groq, bytes, if (tr) "tr" else null)
                WordAlign.align(parsed, heard, durationMs)?.let { engineInfo = "Zamanlama: Whisper (kelime kelime)"; return it }
                engineInfo = "Zamanlama: Whisper sözleri yeterince eşleştiremedi"
            } catch (e: CancellationException) { throw e } catch (e: Exception) { engineInfo = "Zamanlama: Whisper olmadı (${e.message?.take(50)})" }
        }
        if (cl != null) {
            stage = "Gemini şarkıyı dinleyip sözleri zamanlıyor…"
            try {
                return Planner.alignWithCloud(cl, prefs.model(gemini), bytes, parsed, durationMs).also { engineInfo = "Zamanlama: Gemini (ses)" }
            } catch (e: CancellationException) { throw e } catch (e: Exception) { engineInfo = "Zamanlama: tahmini (${e.message?.take(60)})" }
        } else if (!engineInfo.startsWith("Zamanlama: Whisper")) engineInfo = "Zamanlama: tahmini (Groq ya da Gemini anahtarıyla kesinleşir)"
        return Lyrics.distribute(parsed, durationMs)
    }

    // ---------- sahneleri oluştur ----------
    fun buildScenes() {
        val an = analysis ?: run { error = "Önce MP3 seç"; return }
        job?.cancel()
        job = viewModelScope.launch {
            busy = true; error = null; progress = 0f; screen = Screen.SCENES; scenes = emptyList(); engineInfo = ""; notice = null
            try {
                val cl = cloud()
                val parsed = Lyrics.parse(lyricsText)
                // 1) zamanlama
                lines = when {
                    parsed.isEmpty() -> emptyList()
                    parsed.first().startMs >= 0 -> parsed.also { engineInfo = "Zamanlama: LRC" }
                    else -> alignAuto(parsed, an.durationMs, cl)
                }
                // 2) ritme oturan sahneler
                stage = "Sahneler ritme göre bölünüyor…"
                var sc = Planner.segment(lines, an.durationMs, an.beatsMs)
                scenes = sc
                // 3) yönetmen promptları: etkin metin servisleri sırayla (Gemini → Groq → …), olmazsa yedek
                stage = "Sözlerin anlamı ve duygusu sahnelere çevriliyor…"
                val plan = try {
                    var who = ""
                    Planner.writeWithLlm({ p -> askText(p).let { who = it.second; it.first } }, songTitle, style, extraPrompt, aspect, lines, sc)
                        .also { engineInfo += " · Metin: $who" }
                } catch (e: CancellationException) { throw e } catch (e: Exception) {
                    engineInfo += " · Metin: yedek (${e.message?.take(60)})"
                    Planner.Plan("", sc.map { it.copy(prompt = Planner.fallbackPrompt(it, style, extraPrompt)) })
                }
                bible = plan.bible; sc = plan.scenes; scenes = sc
                saveToProject("sahneler.txt", buildString {
                    appendLine("$songTitle — ${STYLES[styleIdx].label}"); appendLine(engineInfo); appendLine("Hikâye: $bible"); appendLine()
                    sc.forEach { appendLine("Sahne ${it.id + 1}  ${Lyrics.fmt(it.startMs)}–${Lyrics.fmt(it.endMs)}\nSöz: ${it.lyrics}\nİstem: ${it.prompt}\n") }
                }.toByteArray(), "text/plain")
                // 4) görseller
                generateImages(sc.map { it.id })
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) { error = e.message } finally { busy = false; stage = "" }
        }
    }

    private suspend fun generateImages(ids: List<Int>): Unit = coroutineScope {
        images.reset()
        var down: String? = null; var done = 0
        for (id in ids) {
            if (down != null) { update(id) { it.copy(status = SceneStatus.FAILED, error = "atlandı") }; continue }
            stage = "Sahne ${done + 1}/${ids.size} görseli üretiliyor…"
            val s = scenes.firstOrNull { it.id == id } ?: continue
            if (s.userPhoto) { done++; continue }
            update(id) { it.copy(status = SceneStatus.WORKING, error = null) }
            try {
                val f = File(work, "scene_${id}_${System.currentTimeMillis()}.jpg")
                val src = images.generate(Planner.finalPrompt(s, bible, style, aspect), aspect.w, aspect.h, seed = 1000 + id, out = f)
                update(id) { it.copy(imagePath = f.path, status = SceneStatus.DONE, source = src, framesDir = null) }
                saveToProject("sahne_%02d.jpg".format(id + 1), f.readBytes(), "image/jpeg")
            } catch (e: CancellationException) { throw e
            } catch (e: ProviderDown) {
                down = e.message; update(id) { it.copy(status = SceneStatus.FAILED, error = "servis yok") }
            } catch (e: Exception) {
                update(id) { it.copy(status = SceneStatus.FAILED, error = e.message) }
            }
            done++; progress = done / ids.size.toFloat()
        }
        down?.let { error = "$it\n\nAyarlar'dan bir görsel servisi etkinleştirip \"Başarısız sahneleri yeniden dene\"ye bas."; return@coroutineScope }
        val failed = scenes.filter { it.id in ids && it.status == SceneStatus.FAILED }.map { it.id }
        if (failed.isNotEmpty() && ids.size > 1) { stage = "Başarısız sahneler yeniden deneniyor…"; generateImages(failed); return@coroutineScope }
        makeVideos(ids)
    }

    /** Video sağlayıcısı etkinse her sahnenin görselini kısa AI videoya çevirir; olmazsa sahne hareketli görsel kalır. */
    private suspend fun makeVideos(ids: List<Int>) {
        val pr = prefs.active(Kind.VIDEO).firstOrNull() ?: return
        val ratio = if (aspect.w == aspect.h) "1:1" else if (aspect.w > aspect.h) "16:9" else "9:16"
        var n = 0; var fails = 0
        for (id in ids) {
            val s = scenes.firstOrNull { it.id == id } ?: continue
            val img = s.imagePath ?: continue
            n++
            stage = "Sahne $n/${ids.size} videosu (${pr.name})…"
            try {
                val mp4 = ai.video(pr, withContext(Dispatchers.IO) { File(img).readBytes() }, Planner.finalPrompt(s, bible, style, aspect), ratio) {
                    stage = "Sahne $n/${ids.size} videosu (${pr.name}): $it"
                }
                saveToProject("sahne_%02d.mp4".format(id + 1), mp4, "video/mp4")
                val dir = withContext(Dispatchers.Default) { VideoFrames.extract(mp4, File(work, "frames_${id}_${System.currentTimeMillis()}"), aspect.w) }
                update(id) { it.copy(framesDir = dir.path, source = "${it.source} + ${pr.name}") }
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) {
                fails++; update(id) { it.copy(error = "video: ${e.message?.take(80)}") }
                if (fails >= 3 && fails == n) { error = "Video servisi çalışmadı (${e.message?.take(120)}). Sahneler hareketli görsel olarak kalacak."; return }
            }
        }
    }

    fun retryFailed() = viewModelScope.launch {
        busy = true
        try { generateImages(scenes.filter { it.status == SceneStatus.FAILED || it.imagePath == null }.map { it.id }) } finally { busy = false; stage = "" }
    }

    private fun update(id: Int, f: (Scene) -> Scene) { scenes = scenes.map { if (it.id == id) f(it) else it } }

    // ---------- sahne düzenleme ----------
    fun regenerate(id: Int) = viewModelScope.launch {
        update(id) { it.copy(userPhoto = false) }
        generateImages(listOf(id)); stage = ""
    }
    fun editPrompt(id: Int, p: String) { update(id) { it.copy(prompt = p) }; regenerate(id) }
    fun setPhoto(id: Int, uri: Uri) = viewModelScope.launch {
        val f = File(work, "photo_${id}_${System.currentTimeMillis()}.jpg")
        withContext(Dispatchers.IO) { ctx.contentResolver.openInputStream(uri)!!.use { i -> f.outputStream().use { i.copyTo(it) } } }
        update(id) { it.copy(imagePath = f.path, userPhoto = true, status = SceneStatus.DONE, source = "Fotoğrafın") }
    }
    fun deleteScene(id: Int) {
        val list = scenes.toMutableList(); val i = list.indexOfFirst { it.id == id }
        if (i < 0 || list.size <= 1) return
        val s = list.removeAt(i)
        if (i > 0) list[i - 1] = list[i - 1].copy(endMs = s.endMs) else list[0] = list[0].copy(startMs = 0)
        scenes = list
    }

    // ---------- video ----------
    fun render() {
        val an = analysis ?: return
        if (scenes.any { it.imagePath == null }) { error = "Görseli olmayan sahneler var, yenile ya da fotoğraf ekle"; return }
        job?.cancel()
        job = viewModelScope.launch {
            screen = Screen.EXPORT; busy = true; error = null; progress = 0f; outputUri = null; social = null
            val socialJob = async { runCatching { Planner.socialText({ askText(it, json = false).first }, songTitle, lines) }.getOrNull() }
            try {
                val v = File(ctx.cacheDir, "v.mp4"); val a = File(ctx.cacheDir, "a.m4a"); val out = File(ctx.cacheDir, "klip.mp4")
                stage = "Video çiziliyor…"
                withContext(Dispatchers.Default) {
                    VideoRenderer(aspect, scenes, lines, an, songTitle, karaoke)
                        .render(v, { progress = it * 0.9f }, { !isActive })
                }
                stage = "Ses ekleniyor…"
                withContext(Dispatchers.Default) {
                    AudioTools.transcodeToAac(songFile.path, a, an.durationMs * 1000)
                    AudioTools.mux(v, a, out)
                }
                stage = "Galeriye kaydediliyor…"
                outputUri = withContext(Dispatchers.IO) { saveToGallery(out) }
                v.delete(); a.delete()
                progress = 1f
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) { error = "Video oluşturulamadı: ${e.message}" } finally { busy = false; stage = "" }
            social = socialJob.await()?.replace("**", "")?.trim()
        }
    }

    private fun saveToGallery(f: File): Uri {
        val name = "SozMuzikKlip_${songTitle.take(30).replace(Regex("[^\\p{L}\\p{N}]+"), "_")}_${aspect.label.replace(':', 'x')}_${System.currentTimeMillis() / 1000}.mp4"
        val cv = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= 29) { put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/SozMuzikKlipAI"); put(MediaStore.Video.Media.IS_PENDING, 1) }
        }
        val r = ctx.contentResolver
        val uri = r.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cv)!!
        r.openOutputStream(uri)!!.use { o -> f.inputStream().use { it.copyTo(o) } }
        if (Build.VERSION.SDK_INT >= 29) r.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
        return uri
    }

    fun shareIntent(): Intent? = outputUri?.let {
        Intent.createChooser(Intent(Intent.ACTION_SEND).setType("video/mp4").putExtra(Intent.EXTRA_STREAM, it)
            .putExtra(Intent.EXTRA_TEXT, social ?: songTitle).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Paylaş")
    }

    fun cancel() { job?.cancel(); busy = false; stage = "" }
}
