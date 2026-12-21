package com.virtus.sozklip.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/** Groq ücretsiz katman (OpenAI uyumlu): Gemini çalışmazsa sahne istemleri için yedek. */
class GroqClient(private val key: String, private val http: OkHttpClient) {
    suspend fun chat(prompt: String, model: String = "openai/gpt-oss-120b"): String = withContext(Dispatchers.IO) {
        val body = JSONObject().put("model", model).put("temperature", 0.8)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", prompt)))
        val req = Request.Builder().url("https://api.groq.com/openai/v1/chat/completions")
            .header("Authorization", "Bearer ${key.trim()}")
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()
        http.newCall(req).execute().use { r ->
            val t = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw Exception("Groq HTTP ${r.code}: ${t.take(160)}")
            JSONObject(t).getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
        }
    }
}
