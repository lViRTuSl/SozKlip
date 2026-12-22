package com.virtus.sozklip.data

import org.json.JSONArray
import org.json.JSONObject

/** Son projenin telefonda saklanan hâli: uygulama kapansa da sahneler, istemler ve zamanlamalar kaybolmaz. */
data class Snapshot(
    val songName: String, val songTitle: String, val durationMs: Long, val lyricsText: String, val extraPrompt: String,
    val styleIdx: Int, val aspect: Aspect, val karaoke: Boolean, val bible: String, val engineInfo: String,
    val lines: List<LyricLine>, val scenes: List<Scene>,
)

object ProjectJson {
    fun write(s: Snapshot): String = JSONObject()
        .put("v", 1).put("songName", s.songName).put("songTitle", s.songTitle).put("durationMs", s.durationMs)
        .put("lyrics", s.lyricsText).put("extra", s.extraPrompt).put("style", s.styleIdx).put("aspect", s.aspect.name)
        .put("karaoke", s.karaoke).put("bible", s.bible).put("engine", s.engineInfo)
        .put("lines", JSONArray().apply {
            s.lines.forEach { l ->
                put(JSONObject().put("t", l.text).put("s", l.startMs).put("e", l.endMs)
                    .put("w", JSONArray().apply { l.words.forEach { w -> put(JSONArray().put(w[0]).put(w[1])) } }))
            }
        })
        .put("scenes", JSONArray().apply {
            s.scenes.forEach { c ->
                put(JSONObject().put("id", c.id).put("s", c.startMs).put("e", c.endMs).put("lyrics", c.lyrics).put("prompt", c.prompt)
                    .put("motion", c.motion.name).put("img", c.imagePath ?: "").put("frames", c.framesDir ?: "").put("photo", c.userPhoto)
                    .put("status", c.status.name).put("source", c.source).put("err", c.error ?: ""))
            }
        }).toString()

    /** Yarıda kalan (üretilirken kapanan) sahneler "başarısız" olarak döner ki yeniden denenebilsin. */
    fun read(json: String): Snapshot {
        val o = JSONObject(json)
        val la = o.optJSONArray("lines") ?: JSONArray()
        val lines = (0 until la.length()).map { i ->
            val l = la.getJSONObject(i); val w = l.optJSONArray("w") ?: JSONArray()
            LyricLine(l.getString("t"), l.optLong("s", -1), l.optLong("e", -1),
                (0 until w.length()).map { k -> w.getJSONArray(k).let { longArrayOf(it.getLong(0), it.getLong(1)) } })
        }
        val sa = o.optJSONArray("scenes") ?: JSONArray()
        val scenes = (0 until sa.length()).map { i ->
            val c = sa.getJSONObject(i)
            val img = c.optString("img").ifBlank { null }
            var st = runCatching { SceneStatus.valueOf(c.optString("status")) }.getOrDefault(SceneStatus.FAILED)
            var err = c.optString("err").ifBlank { null }
            if (st == SceneStatus.WORKING || st == SceneStatus.PENDING || (st == SceneStatus.DONE && img == null)) { st = SceneStatus.FAILED; err = "yarıda kaldı" }
            Scene(c.getInt("id"), c.getLong("s"), c.getLong("e"), c.optString("lyrics"), c.optString("prompt"), Motion.parse(c.optString("motion")),
                img, c.optString("frames").ifBlank { null }, c.optBoolean("photo"), st, c.optString("source"), err)
        }
        return Snapshot(o.optString("songName"), o.optString("songTitle"), o.optLong("durationMs"), o.optString("lyrics"), o.optString("extra"),
            o.optInt("style"), runCatching { Aspect.valueOf(o.optString("aspect")) }.getOrDefault(Aspect.LANDSCAPE), o.optBoolean("karaoke", true),
            o.optString("bible"), o.optString("engine"), lines, scenes)
    }
}
