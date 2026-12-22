package com.virtus.sozklip.ai

import com.virtus.sozklip.data.Aspect
import com.virtus.sozklip.data.LyricLine
import com.virtus.sozklip.data.Lyrics
import com.virtus.sozklip.data.Motion
import com.virtus.sozklip.data.Scene
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.ceil

/** Söz zamanlaması, sahne bölme ve sahne promptları. */
object Planner {

    /** Yapay zekâya giden talimatların merkezi: sözü çizme, anlamını ve duygusunu yorumla. */
    const val DIRECTOR_RULES = """
You are an award-winning music video director. These images are frames of a music video whose only purpose is to make the viewer FEEL the soul of the music: its mood, longing, energy and story. Turn lyrics into emotionally powerful cinematic images.
FRAMING RULE: every image is landscape- and character-focused: the place and atmosphere fill the frame, and the character is shown in medium-wide or wide shots, standing in the landscape, with the whole head and shoulders (usually the whole body) inside the central safe area and generous empty space above the head. Never crop the head or face at the frame edge; avoid extreme close-ups of faces. Detail shots of hands or objects are fine.
CORE RULE: never illustrate lyrics literally or with symbols. Interpret what the singer MEANS and FEELS and show it as a human moment.
Example: "my heart is broken" -> NOT a drawing of a broken heart, BUT a lonely, heartbroken woman standing in a vast silent landscape at dusk, wind in her hair, distant gaze.
- Amplify the emotion of each line through people, body language, light, weather, place, color and camera angle.
- Tell one coherent story across the whole song with the SAME main character(s), wardrobe, setting and color palette.
- Vary shots (wide establishing, medium-wide, medium, detail of hands/objects, silhouette) like a real edited music video.
- Instrumental parts: atmospheric shots that carry the mood (landscape, city, sky, small symbolic details).
- Chorus moments: the most striking, emotional, high-energy images.
- One single frame per prompt. No borders or split panels.
- ABSOLUTELY NO WRITTEN WORDS IN THE IMAGE: never quote, copy or translate lyric lines into the prompt, never use quotation marks,
  never mention signs, posters, books, screens, captions, subtitles, letters, banners or anything that could contain writing.
- Each prompt must be rich and specific (like a cinematographer's shot note): who is in frame and what exactly they are doing,
  facial expression and body language that carry the feeling, the environment and props, time of day and weather,
  light source/direction/quality, color palette, lens and camera angle, depth of field, atmosphere (haze, rain, dust, glow),
  and one subtle symbolic visual detail that deepens the emotion.
"""

    private val shots = listOf("wide establishing shot", "medium-wide shot", "medium shot with full head in frame", "detail shot of hands", "silhouette shot", "low-angle wide shot")

    // ---------- zamanlama ----------
    suspend fun alignWithCloud(cloud: GeminiCloud, model: String, audio: ByteArray, lines: List<LyricLine>, durationMs: Long): List<LyricLine> {
        val numbered = lines.mapIndexed { i, l -> "$i: ${l.text}" }.joinToString("\n")
        val prompt = """
Listen to this song (length ${durationMs / 1000.0} s) and find when each lyric line below is sung.
Return ONLY a JSON array: [{"i":0,"s":12.3,"e":15.8}, ...] with start/end in seconds.
Every line index must appear exactly once, in order, without overlap. Repeated lines (chorus) are separate entries.
Lines:
$numbered
""".trimIndent()
        val arr = JSONArray(GeminiCloud.cleanJson(cloud.text(model, prompt, json = true, audio = audio)))
        val map = HashMap<Int, Pair<Long, Long>>()
        for (k in 0 until arr.length()) {
            val o = arr.getJSONObject(k)
            map[o.getInt("i")] = (o.getDouble("s") * 1000).toLong() to (o.getDouble("e") * 1000).toLong()
        }
        require(map.size >= lines.size * 0.8) { "eksik zamanlama" }
        val fallback = Lyrics.distribute(lines, durationMs)
        var last = 0L
        return lines.mapIndexed { i, l ->
            val (s0, e0) = map[i] ?: (fallback[i].startMs to fallback[i].endMs)
            val s = s0.coerceIn(last, durationMs)
            val e = e0.coerceIn(s + 300, durationMs)
            last = s
            l.copy(startMs = s, endMs = e)
        }
    }

    // ---------- sahne bölme (ritme oturtulmuş) ----------
    fun segment(lines: List<LyricLine>, durationMs: Long, beats: LongArray): List<Scene> {
        val b = sortedSetOf(0L, durationMs)
        lines.forEach { if (it.startMs in 1 until durationMs) b += it.startMs }
        lines.zipWithNext().forEach { (a, n) -> if (n.startMs - a.endMs > 2500) b += a.endMs }
        lines.lastOrNull()?.let { if (durationMs - it.endMs > 2500) b += it.endMs }
        // çok kısa sahneleri birleştir
        val merged = mutableListOf(0L)
        b.drop(1).forEach { t -> if (t - merged.last() >= 5500 || t == durationMs) merged += t }
        if (merged.size > 2 && merged.last() - merged[merged.size - 2] < 1500) merged.removeAt(merged.size - 2)
        // uzun sahneleri böl
        val split = mutableListOf<Long>()
        merged.zipWithNext().forEach { (s, e) ->
            split += s
            val n = ceil((e - s) / 6000.0).toInt()
            if (e - s > 9000) for (k in 1 until n) split += s + (e - s) * k / n
        }
        split += durationMs
        // kesmeleri vuruşa oturt
        val snapped = split.mapIndexed { i, t ->
            if (i == 0 || i == split.lastIndex || beats.isEmpty()) t
            else beats.minByOrNull { abs(it - t) }!!.let { if (abs(it - t) <= 260) it else t }
        }.distinct().sorted()
        return snapped.zipWithNext().mapIndexed { i, (s, e) ->
            val inside = lines.filter { it.startMs in s until e }
            val carry = lines.firstOrNull { it.startMs < s && it.endMs > s + 500 }
            val text = when {
                inside.isNotEmpty() -> inside.joinToString(" / ") { it.text }
                carry != null -> carry.text
                else -> ""
            }
            Scene(id = i, startMs = s, endMs = e, lyrics = text, motion = Motion.entries[i % Motion.entries.size])
        }
    }

    // ---------- promptlar ----------
    data class Plan(val bible: String, val scenes: List<Scene>)

    private fun timedLyrics(lines: List<LyricLine>) =
        lines.joinToString("\n") { "[${Lyrics.fmt(it.startMs)}] ${it.text}" }

    suspend fun writeWithCloud(cloud: GeminiCloud, model: String, title: String, style: String, extra: String,
                               aspect: Aspect, lines: List<LyricLine>, scenes: List<Scene>): Plan =
        writeWithLlm({ cloud.text(model, it, json = true) }, title, style, extra, aspect, lines, scenes)

    /** Uzun şarkılarda çıktı kesilmesin diye sahneleri 10'arlı parçalar halinde yazdırır; ilk parça hikâye kılavuzunu (bible) belirler. */
    suspend fun writeWithLlm(ask: suspend (String) -> String, title: String, style: String, extra: String,
                             aspect: Aspect, lines: List<LyricLine>, scenes: List<Scene>): Plan {
        var bible = ""
        val out = ArrayList<Scene>()
        var firstErr: Exception? = null
        for (chunk in scenes.chunked(10)) {
            val part = try {
                parsePlan(ask(planPrompt(title, style, extra, aspect, lines, chunk, bible)), chunk, style, extra)
            } catch (e: Exception) {
                if (firstErr == null) firstErr = e
                Plan(bible, chunk.map { it.copy(prompt = fallbackPrompt(it, style, extra)) })
            }
            if (bible.isBlank()) bible = part.bible
            out += part.scenes
        }
        if (out.all { it.prompt == fallbackPrompt(it, style, extra) }) throw firstErr ?: Exception("istem yazılamadı")
        return Plan(bible, out)
    }

    fun planPrompt(title: String, style: String, extra: String, aspect: Aspect, lines: List<LyricLine>, scenes: List<Scene>, bible: String = ""): String {
        val sceneList = scenes.joinToString("\n") {
            "#${it.id} ${it.startMs / 1000.0}-${it.endMs / 1000.0}s: ${it.lyrics.ifEmpty { "(instrumental)" }}"
        }
        val prompt = """
$DIRECTOR_RULES
Song title: "$title"
Visual style: $style
Frame: ${aspect.composition}
${if (extra.isNotBlank()) "User's extra request (MUST be respected): $extra" else ""}

Full lyrics with timing (may be Turkish or any language):
${timedLyrics(lines)}

Scenes to direct:
$sceneList

Tasks:
${if (bible.isNotBlank()) "The bible is already fixed; return it unchanged as \"bible\": $bible\n" else ""}1) "bible": one English paragraph (max 110 words; describe faces, age, hair, wardrobe precisely) fixing the main character(s) look and wardrobe, setting, era, color palette and lighting so all images stay consistent. Base it on the song's meaning.
2) For EVERY scene id above write one detailed English image prompt (80-120 words) following the CORE RULE and all rules above,
   continuing the story from the previous scene (same characters, wardrobe and palette from the bible), plus a camera move from: zoom_in, zoom_out, pan_left, pan_right, pan_up, pan_down (match the energy).
Return ONLY JSON: {"bible":"...","scenes":[{"i":0,"prompt":"...","motion":"zoom_in"}]}
""".trimIndent()
        return prompt
    }

    /** JSON bozuk ya da kesik gelse bile tamamlanmış sahneleri kurtarır. */
    private fun parsePlan(raw: String, scenes: List<Scene>, style: String, extra: String): Plan {
        val byId = HashMap<Int, Pair<String, String>>()
        var bible = ""
        try {
            val o = JSONObject(GeminiCloud.cleanJson(raw))
            bible = o.optString("bible")
            val arr = o.optJSONArray("scenes") ?: JSONArray()
            for (k in 0 until arr.length()) arr.getJSONObject(k).let { byId[it.optInt("i", k)] = it.optString("prompt") to it.optString("motion") }
        } catch (e: Exception) {
            val str = "\"((?:\\\\.|[^\"\\\\])*)\""
            Regex("\"bible\"\\s*:\\s*$str").find(raw)?.let { bible = unesc(it.groupValues[1]) }
            Regex("\\{\\s*\"i\"\\s*:\\s*(\\d+)\\s*,\\s*\"prompt\"\\s*:\\s*$str(?:\\s*,\\s*\"motion\"\\s*:\\s*\"(\\w+)\")?").findAll(raw).forEach {
                byId[it.groupValues[1].toInt()] = unesc(it.groupValues[2]) to it.groupValues[3]
            }
            if (byId.isEmpty()) throw e
        }
        return Plan(bible, scenes.map { sc ->
            val j = byId[sc.id]
            if (j == null || j.first.isBlank()) sc.copy(prompt = fallbackPrompt(sc, style, extra))
            else sc.copy(prompt = j.first, motion = Motion.parse(j.second))
        })
    }

    private fun unesc(s: String) = runCatching { JSONObject("{\"v\":\"$s\"}").getString("v") }.getOrDefault(s)

    fun fallbackPrompt(sc: Scene, style: String, extra: String): String =
        "cinematic music video still, ${shots[sc.id % shots.size]}, a person in a deeply emotional moment, expressive face and body language, " +
            "atmospheric light and haze, rich color grading, evocative environment" + (if (extra.isNotBlank()) ", $extra" else "")

    const val MAX_PROMPT = 1500
    const val FRAMING = "medium-wide shot, full head and body of the character inside the central area of the frame with clear headroom, vast atmospheric landscape around, centered subject, nothing important near the top or bottom edges"
    const val NO_TEXT = "pure photographic image with no typography, no lettering, no captions, no subtitles, no watermark, no logo"

    /** Görsel modeline gidecek son prompt. En fazla [max] karakter; kesilirse yalnız hikâye kılavuzunun sonu kısalır,
     *  kadraj ve "yazı yok" talimatları her zaman içeride kalır. */
    fun finalPrompt(sc: Scene, bible: String, style: String, aspect: Aspect, max: Int = MAX_PROMPT): String {
        val scene = clean(sc.prompt).take(700)
        val tail = listOf(FRAMING, aspect.composition, "Style: " + style.take(160), NO_TEXT).filter { it.isNotBlank() }.joinToString(". ")
        val room = max - scene.length - tail.length - 4
        val b = clean(bible).let { if (it.length <= room) it else it.take(room.coerceAtLeast(0)).substringBeforeLast(' ') }
        return listOf(scene, b, tail).filter { it.isNotBlank() }.joinToString(". ").take(max)
    }

    /** Görsel modelinin resme yazı çizmesine yol açan tırnaklı söz parçalarını ve yazı çağrıştıran kelimeleri temizler. */
    fun clean(p: String): String = p
        .replace(Regex("[\"“”„«»][^\"“”„«»]{0,200}[\"“”„«»]"), "")
        .replace(Regex("(?i)\\b(text|caption|subtitle|lyrics?|words?|letters?|sign|poster|banner|quote)s?\\b"), "")
        .replace(Regex("\\s{2,}"), " ").trim()

    /** Negatif istemi destekleyen servisler için. */
    const val NEGATIVE = "text, letters, words, typography, caption, subtitle, watermark, logo, signature, blurry, deformed hands, extra fingers"

    suspend fun socialText(ask: suspend (String) -> String, title: String, lines: List<LyricLine>): String? {
        val p = """
Bir müzik klibi için YouTube, TikTok ve Instagram'da paylaşım metni yaz (Türkçe).
Şarkı: "$title". Sözler: ${lines.joinToString(" / ") { it.text }.take(1200)}
Biçim:
Başlık: (en fazla 70 karakter, merak uyandıran)
Açıklama: (2-3 cümle, duygusal)
Etiketler: (12 hashtag, Türkçe ve İngilizce karışık)
""".trimIndent()
        return runCatching { ask(p) }.getOrNull()
    }
}
