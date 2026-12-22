package com.virtus.sozklip.ai

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

class GeminiException(val code: Int, msg: String, val raw: String = msg) : Exception("Gemini $code: $msg")

class GeminiCloud(private val key: String, private val http: OkHttpClient) {

    suspend fun call(model: String, parts: JSONArray, json: Boolean = false, image: Boolean = false): JSONObject =
        withContext(Dispatchers.IO) {
            val cfg = JSONObject().put("temperature", 0.9).put("maxOutputTokens", 32768)
            if (json) cfg.put("responseMimeType", "application/json")
            if (image) cfg.put("responseModalities", JSONArray().put("TEXT").put("IMAGE"))
            val body = JSONObject()
                .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
                .put("generationConfig", cfg)
            val req = Request.Builder()
                .url("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
                .header("x-goog-api-key", key)
                .post(body.toString().toRequestBody("application/json".toMediaType()))
                .build()
            http.newCall(req).execute().use { r ->
                val s = r.body?.string().orEmpty()
                if (!r.isSuccessful) throw GeminiException(r.code, s.take(400), s.take(4000))
                JSONObject(s)
            }
        }

    suspend fun text(model: String, prompt: String, json: Boolean = false, audio: ByteArray? = null, audioMime: String = "audio/mpeg"): String {
        val parts = JSONArray()
        if (audio != null) parts.put(
            JSONObject().put("inlineData", JSONObject().put("mimeType", audioMime)
                .put("data", Base64.encodeToString(audio, Base64.NO_WRAP)))
        )
        parts.put(JSONObject().put("text", prompt))
        val resp = try { call(model, parts, json) } catch (e: GeminiException) {
            // eski model adı kaldırıldıysa güncel Flash takma adıyla bir kez daha dene
            if (e.code == 404 && model != "gemini-flash-latest") call("gemini-flash-latest", parts, json) else throw e
        }
        return partsOf(resp).let { p -> (0 until p.length()).mapNotNull { p.getJSONObject(it).optString("text").ifEmpty { null } }.joinToString("") }
    }

    suspend fun image(model: String, prompt: String): ByteArray {
        val resp = call(model, JSONArray().put(JSONObject().put("text", prompt)), image = true)
        val p = partsOf(resp)
        for (i in 0 until p.length()) {
            val o = p.getJSONObject(i)
            val d = o.optJSONObject("inlineData") ?: o.optJSONObject("inline_data") ?: continue
            return Base64.decode(d.getString("data"), Base64.DEFAULT)
        }
        throw GeminiException(0, "görsel dönmedi")
    }

    private fun partsOf(resp: JSONObject): JSONArray =
        resp.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
            ?: throw GeminiException(0, "boş yanıt: ${resp.toString().take(200)}")

    companion object {
        /** Modelin JSON'u ```json bloğuna sarması ihtimaline karşı temizler. */
        fun cleanJson(s: String): String {
            val t = s.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
            val a = t.indexOfFirst { it == '{' || it == '[' }
            return if (a > 0) t.substring(a) else t
        }
    }
}
