package com.virtus.sozklip.ai

import android.graphics.BitmapFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.URLEncoder

/** Önce Gemini "Nano Banana" (anahtar ve kota varsa), olmazsa ücretsiz Pollinations. */
class ImageGen(private val http: OkHttpClient) {
    @Volatile var bananaOff = false

    suspend fun generate(prompt: String, w: Int, h: Int, seed: Int, out: File, cloud: GeminiCloud?, imageModel: String): String {
        if (cloud != null && !bananaOff) {
            try {
                val bytes = cloud.image(imageModel, "Generate an image: $prompt")
                if (isImage(bytes)) { out.writeBytes(bytes); return "Nano Banana" }
            } catch (e: GeminiException) {
                if (e.code in 400..499) bananaOff = true // kota yok / model kapalı: bu oturumda bir daha deneme
            } catch (_: Exception) { }
        }
        return pollinations(prompt, w, h, seed, out)
    }

    private suspend fun pollinations(prompt: String, w: Int, h: Int, seed: Int, out: File): String = withContext(Dispatchers.IO) {
        // Pollinations en fazla ~1440 px üretir, oranı koruyarak küçült
        val k = minOf(1.0, 1440.0 / maxOf(w, h))
        val pw = (w * k).toInt(); val ph = (h * k).toInt()
        val q = URLEncoder.encode(prompt.take(1500), "UTF-8").replace("+", "%20")
        val url = "https://image.pollinations.ai/prompt/$q?width=$pw&height=$ph&seed=$seed&nologo=true&model=flux"
        var last: Exception? = null
        repeat(3) { attempt ->
            try {
                http.newCall(Request.Builder().url(url).build()).execute().use { r ->
                    val bytes = r.body?.bytes()
                    if (r.isSuccessful && bytes != null && isImage(bytes)) { out.writeBytes(bytes); return@withContext "Pollinations" }
                    last = Exception("HTTP ${r.code}")
                }
            } catch (e: Exception) { last = e }
            delay(2000L * (attempt + 1))
        }
        throw last ?: Exception("görsel üretilemedi")
    }

    private fun isImage(b: ByteArray): Boolean {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(b, 0, b.size, o)
        return o.outWidth > 0
    }
}
