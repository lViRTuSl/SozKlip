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
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

enum class Screen { HOME, SCENES, EXPORT, PC, JOBS }

class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val ctx get() = getApplication<Application>()
    val prefs = Prefs(app)
    private val http = OkHttpClient.Builder().dns(SafeDns.create()).connectTimeout(30, TimeUnit.SECONDS).readTimeout(180, TimeUnit.SECONDS).build()
    val localGen = com.virtus.sozklip.ai.LocalDiffusion(app, http)
    private val images = ImageGen(http, localGen)
    val pc = com.virtus.sozklip.pc.PcClient(http).also { it.host = prefs.pcHost }
    var pcInfo by mutableStateOf(if (prefs.pcHost.isBlank()) "Bilgisayar bulunmadı" else "Kayıtlı: ${prefs.pcHost}")
    var localStatus by mutableStateOf("")
    var localProgress by mutableStateOf(-1f)
    private var dlJob: Job? = null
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
    var nanoStatus by mutableStateOf("Kontrol edilmedi")

    private var lines: List<LyricLine> = emptyList()
    private var analysis: AudioTools.Analysis? = null
    private var bible = ""
    private var job: Job? = null
    private val songFile get() = File(work, "song.mp3")
    private val style get() = STYLES[styleIdx].desc
    private fun cloud(): GeminiCloud? = prefs.apiKey.takeIf { it.isNotBlank() }?.let { GeminiCloud(it, http) }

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

    fun checkNano() = viewModelScope.launch {
        nanoStatus = "Kontrol ediliyor…"
        nanoStatus = if (NanoEngine.prepare { nanoStatus = it }) "Hazır (cihazda, ücretsiz)" else "Bu cihazda kullanılamıyor"
    }

    // ---------- sahneleri oluştur ----------
    fun buildScenes() {
        val an = analysis ?: run { error = "Önce MP3 seç"; return }
        job?.cancel()
        job = viewModelScope.launch {
            busy = true; error = null; progress = 0f; screen = Screen.SCENES; scenes = emptyList()
            try {
                val cl = cloud()
                val parsed = Lyrics.parse(lyricsText)
                // 1) zamanlama
                lines = when {
                    parsed.isEmpty() -> emptyList()
                    parsed.first().startMs >= 0 -> parsed.also { engineInfo = "Zamanlama: LRC" }
                    cl != null -> {
                        stage = "Gemini şarkıyı dinleyip sözleri zamanlıyor…"
                        try {
                            val bytes = withContext(Dispatchers.IO) { songFile.readBytes() }
                            Planner.alignWithCloud(cl, prefs.textModel, bytes, parsed, an.durationMs).also { engineInfo = "Zamanlama: Gemini (ses)" }
                        } catch (e: Exception) {
                            engineInfo = "Zamanlama: tahmini (${e.message?.take(60)})"
                            Lyrics.distribute(parsed, an.durationMs)
                        }
                    }
                    else -> Lyrics.distribute(parsed, an.durationMs).also { engineInfo = "Zamanlama: tahmini (LRC ya da API anahtarı ile kesinleşir)" }
                }
                // 2) ritme oturan sahneler
                stage = "Sahneler ritme göre bölünüyor…"
                var sc = Planner.segment(lines, an.durationMs, an.beatsMs)
                scenes = sc
                // bilgisayar varsa tüm ağır iş orada: istem (Qwen), görsel (FLUX), video (Wan), kurgu (ffmpeg/NVENC)
                if (prefs.usePc && pc.host.isNotBlank() && pc.hello() != null) {
                    stage = "İş bilgisayara gönderiliyor…"
                    val j = org.json.JSONObject().put("title", songTitle).put("style", style).put("composition", aspect.composition)
                        .put("w", aspect.w).put("h", aspect.h).put("karaoke", karaoke).put("video", prefs.pcVideo).put("llm_model", prefs.llmModel).put("duration_ms", an.durationMs)
                        .put("lines", org.json.JSONArray(lines.map { org.json.JSONObject().put("t", it.text).put("s", it.startMs).put("e", it.endMs) }))
                        .put("scenes", org.json.JSONArray(sc.map {
                            org.json.JSONObject().put("id", it.id).put("s", it.startMs).put("e", it.endMs).put("lyrics", it.lyrics)
                                .put("motion", it.motion.name).put("fallback", Planner.fallbackPrompt(it, style, extraPrompt))
                        }))
                        .put("plan_prompt", Planner.planPrompt(songTitle, style, extraPrompt, aspect, lines, sc))
                        .put("mp3_b64", withContext(Dispatchers.IO) { android.util.Base64.encodeToString(songFile.readBytes(), android.util.Base64.NO_WRAP) })
                    pc.submitJob(j)
                    com.virtus.sozklip.pc.JobService.start(ctx)
                    screen = Screen.JOBS
                    return@launch
                }
                // 3) yönetmen promptları
                stage = "Sözlerin anlamı ve duygusu sahnelere çevriliyor…"
                val pcLlm = prefs.usePc && pc.host.isNotBlank() && pc.llmReady()
                val useNano = !pcLlm && prefs.preferNano && NanoEngine.prepare { stage = it }
                val plan = when {
                    pcLlm -> try {
                        Planner.writeWithLlm({ pc.chat(it, prefs.llmModel) }, songTitle, style, extraPrompt, aspect, lines, sc).also { engineInfo += " · Metin: Bilgisayar (LM Studio)" }
                    } catch (e: Exception) {
                        engineInfo += " · Metin: yedek"; Planner.Plan("", sc.map { it.copy(prompt = Planner.fallbackPrompt(it, style, extraPrompt)) })
                    }
                    useNano -> Planner.writeWithNano(songTitle, style, extraPrompt, lines, sc) { i -> progress = i / sc.size.toFloat() }
                        .also { engineInfo += " · Metin: Gemini Nano" }
                    cl != null || prefs.groqKey.isNotBlank() -> {
                        val groq = prefs.groqKey.takeIf { it.isNotBlank() }?.let { GroqClient(it, http) }
                        try {
                            Planner.writeWithCloud(cl!!, prefs.textModel, songTitle, style, extraPrompt, aspect, lines, sc).also { engineInfo += " · Metin: Gemini API" }
                        } catch (e: Exception) {
                            try {
                                Planner.writeWithLlm({ groq!!.chat(it) }, songTitle, style, extraPrompt, aspect, lines, sc).also { engineInfo += " · Metin: Groq" }
                            } catch (e2: Exception) {
                                engineInfo += " · Metin: yedek"; Planner.Plan("", sc.map { it.copy(prompt = Planner.fallbackPrompt(it, style, extraPrompt)) })
                            }
                        }
                    }
                    else -> Planner.Plan("", sc.map { it.copy(prompt = Planner.fallbackPrompt(it, style, extraPrompt)) }).also { engineInfo += " · Metin: yedek" }
                }
                bible = plan.bible; sc = plan.scenes; scenes = sc
                // 4) görseller
                generateImages(sc.map { it.id })
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) { error = e.message } finally { busy = false; stage = "" }
        }
    }

    private suspend fun generateImages(ids: List<Int>): Unit = coroutineScope {
        val cl = cloud(); val sem = Semaphore(1); var done = 0
        images.pc = if (prefs.usePc && pc.host.isNotBlank() && pc.comfyReady()) pc else null; images.useLocal = prefs.localImages; images.cfAccount = prefs.cfAccount; images.cfToken = prefs.cfToken; images.pollKey = prefs.pollKey
        images.reset()
        var down: String? = null
        ids.map { id ->
            launch {
                sem.withPermit {
                    if (down != null) { update(id) { it.copy(status = SceneStatus.FAILED, error = "atlandı") }; return@withPermit }
                    stage = "Sahne ${done + 1}/${ids.size} görseli üretiliyor…"
                    val s = scenes.firstOrNull { it.id == id } ?: return@withPermit
                    if (s.userPhoto) return@withPermit
                    update(id) { it.copy(status = SceneStatus.WORKING, error = null) }
                    try {
                        val f = File(work, "scene_${id}_${System.currentTimeMillis()}.jpg")
                        val src = images.generate(Planner.finalPrompt(s, bible, style, aspect), aspect.w, aspect.h,
                            seed = 1000 + id, out = f, cloud = cl, imageModel = prefs.imageModel)
                        update(id) { it.copy(imagePath = f.path, status = SceneStatus.DONE, source = src) }
                        if (prefs.pcVideo && images.pc != null) try {
                            stage = "Sahne ${done + 1}/${ids.size} videosu bilgisayarda üretiliyor (Wan)…"
                            val frames = pc.wanVideo(Planner.finalPrompt(s, bible, style, aspect), aspect != Aspect.PORTRAIT, 1000 + id)
                            val dir = File(work, "frames_${id}_${System.currentTimeMillis()}").apply { mkdirs() }
                            frames.forEachIndexed { k, b -> File(dir, "%04d.png".format(k)).writeBytes(b) }
                            update(id) { it.copy(framesDir = dir.path, source = "Bilgisayar (Wan video)") }
                        } catch (e: Exception) { update(id) { it.copy(error = "video: ${e.message?.take(60)}") } }
                    } catch (e: ProviderDown) {
                        down = e.message; update(id) { it.copy(status = SceneStatus.FAILED, error = "servis yok") }
                    } catch (e: Exception) {
                        update(id) { it.copy(status = SceneStatus.FAILED, error = e.message) }
                    }
                    done++; progress = done / ids.size.toFloat()
                }
            }
        }.joinAll()
        // başarısız olanları bir tur daha, yine sırayla dene
        images.localErr?.let { error = "Bir üretim kaynağı çalışmadı: $it\nDiğer kaynaklarla devam edildi."; images.localErr = null }
        down?.let { error = "$it\n\nAyarlar'dan ücretsiz bir görsel servisi anahtarı ekleyip \"Başarısız sahneleri yeniden dene\"ye bas."; return@coroutineScope }
        val failed = scenes.filter { it.id in ids && it.status == SceneStatus.FAILED }.map { it.id }
        if (failed.isNotEmpty() && ids.size > 1) { stage = "Başarısız sahneler yeniden deneniyor…"; generateImages(failed) }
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
            val socialJob = async { runCatching { Planner.socialText(cloud(), prefs.textModel, songTitle, lines) }.getOrNull() }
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
            social = socialJob.await()
        }
    }

    private fun saveToGallery(f: File): Uri {
        val name = "SozKlip_${songTitle.take(30).replace(Regex("[^\\p{L}\\p{N}]+"), "_")}_${aspect.label.replace(':', 'x')}_${System.currentTimeMillis() / 1000}.mp4"
        val cv = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= 29) { put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/SozKlip"); put(MediaStore.Video.Media.IS_PENDING, 1) }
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

    fun localStatusText(): String = when {
        localProgress >= 0f -> localStatus
        localGen.ready -> "Hazır (%.1f GB)".format(localGen.sizeOnDisk() / 1e9)
        else -> "Yüklü değil (~2,5 GB indirilecek)"
    }
    fun downloadModel() {
        if (dlJob?.isActive == true) { dlJob?.cancel(); localProgress = -1f; return }
        dlJob = viewModelScope.launch {
            localProgress = 0f; localStatus = "Başlıyor…"
            try { localGen.download { s, p -> localStatus = "$s %${(p * 100).toInt()}"; localProgress = p }; localProgress = -1f }
            catch (e: Exception) { localProgress = -1f; error = "Model indirilemedi: ${e.message}" }
        }
    }
    fun deleteModel() { localGen.delete(); prefs.localImages = false; localStatus = "" }

    var pcList by mutableStateOf<List<Pair<String, String>>>(emptyList())
    fun findPc() = viewModelScope.launch {
        pcInfo = "Ağda aranıyor…"
        val l = pc.discover(ctx)
        pcList = l
        if (l.isEmpty()) { pcInfo = "Bulunamadı. Bilgisayarda SözKlip Sunucu açık ve aynı Wi-Fi'da mı?"; return@launch }
        val (h, name) = l.firstOrNull { it.first == prefs.pcHost } ?: l.first()
        pc.host = h; prefs.pcHost = h
        pcInfo = "Bağlı: $name ($h)" + if (l.size > 1) " · ${l.size} bilgisayar bulundu, aşağıdan seçebilirsin" else ""
    }
    fun setPcHost(h: String) { pc.host = h.trim(); prefs.pcHost = h.trim() }

    fun cancel() { job?.cancel(); busy = false; stage = "" }
}
