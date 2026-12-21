package com.virtus.sozklip.ai

import android.graphics.BitmapFactory
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URLEncoder

class ProviderDown(msg: String) : Exception(msg)

/**
 * Görsel kaynakları sırasıyla: Cloudflare Workers AI (FLUX) → Pollinations (yeni) → Pollinations (eski) → Gemini Nano Banana.
 * Ağ hatası (DNS vb.) olan kaynak o oturumda atlanır; hepsi düşerse hızlıca net hata verir, beklemez.
 */
class ImageGen(private val http: OkHttpClient, private val localGen: LocalDiffusion) {
    var pc: com.virtus.sozklip.pc.PcClient? = null
    var useLocal = false
    var cfAccount = ""; var cfToken = ""; var pollKey = ""
    private val off = HashSet<String>()
    var localErr: String? = null
    private val gate = Mutex()
    private var lastCall = 0L

    fun reset() = off.clear()

    suspend fun generate(prompt: String, w: Int, h: Int, seed: Int, out: File, cloud: GeminiCloud?, imageModel: String): String = gate.withLock {
        pc?.let { c ->
            if ("PC" !in off) try { out.writeBytes(c.fluxImage(prompt, w, h, seed)); return@withLock "Bilgisayar (FLUX)" }
            catch (t: Exception) { off += "PC"; localErr = "Bilgisayar: " + (t.message ?: "hata") }
        }
        if (useLocal && localGen.ready && "Telefon" !in off) {
            try { localGen.save(localGen.generate(prompt.take(400), seed), out); return@withLock "Bu telefon" }
            catch (t: Throwable) { off += "Telefon"; localErr = t.message ?: t.javaClass.simpleName }
        }
        val providers = buildList<Pair<String, suspend () -> ByteArray>> {
            // sıra: Cloudflare FLUX (günlük ücretsiz kota) → Pollinations (anahtarsız) → Nano Banana (ücretsiz kotası yok, en son)
            if (cfAccount.isNotBlank() && cfToken.isNotBlank()) add("Cloudflare FLUX" to { cloudflare(prompt, seed) })
            add("Pollinations" to { pollinations("https://gen.pollinations.ai/image/", prompt, w, h, seed, pollKey) })
            add("Pollinations (eski)" to { pollinations("https://image.pollinations.ai/prompt/", prompt, w, h, seed, "") })
            if (cloud != null) add("Nano Banana" to { cloud.image(imageModel, "Generate an image: $prompt") })
        }
        val errors = mutableListOf<String>()
        for ((name, call) in providers) {
            if (name in off) continue
            for (attempt in 0 until 3) {
                // Pollinations anahtarsız kullanımda istekler arası ~15 sn ister
                val gap = if (name.startsWith("Pollinations") && pollKey.isBlank()) 16000 else 3000
                val wait = lastCall + gap - System.currentTimeMillis(); if (wait > 0) delay(wait)
                lastCall = System.currentTimeMillis()
                try {
                    val b = call()
                    if (isImage(b)) { out.writeBytes(b); return@withLock name }
                    errors += "$name: geçersiz görsel"; break
                } catch (e: GeminiException) {
                    errors += "$name: ${e.code}"
                    if (e.code in 400..499 && e.code != 429) { off += name; break } // kota/anahtar yok
                    delay(8000L shl attempt)
                } catch (e: HttpCode) {
                    errors += "$name: HTTP ${e.code}${if (e.body.isNotBlank()) " (${e.body})" else ""}"
                    if (e.code == 401 || e.code == 403 || e.code == 404 || e.code == 402) { off += name; break }
                    if (e.code == 429 && name.startsWith("Cloudflare")) { off += name; break } // günlük kota bitti: sıradakine geç
                    delay(8000L shl attempt) // 429 / 5xx: artan bekleme
                } catch (e: IOException) { // DNS, bağlantı, zaman aşımı: tekrar dene
                    errors += "$name: ${e.javaClass.simpleName}"
                    if (attempt == 2) off += name else delay(3000)
                }
            }
        }
        if (providers.all { it.first in off }) throw ProviderDown("Görsel servislerine ulaşılamıyor (${errors.distinct().joinToString(", ")})")
        throw Exception(errors.lastOrNull() ?: "görsel üretilemedi")
    }

    private class HttpCode(val code: Int, val body: String = "") : Exception("HTTP $code")

    private fun errBody(s: String?): String {
        if (s.isNullOrBlank()) return ""
        return runCatching {
            val o = JSONObject(s)
            o.optJSONArray("errors")?.optJSONObject(0)?.optString("message")?.takeIf { it.isNotBlank() }
                ?: o.optString("error").ifBlank { o.optString("message") }
        }.getOrNull()?.takeIf { it.isNotBlank() }?.take(140) ?: s.take(140)
    }

    private suspend fun cloudflare(prompt: String, seed: Int): ByteArray = withContext(Dispatchers.IO) {
        val body = JSONObject().put("prompt", prompt.take(2000)).put("steps", 4).put("seed", seed)
        val req = Request.Builder()
            .url("https://api.cloudflare.com/client/v4/accounts/${cfAccount.trim()}/ai/run/@cf/black-forest-labs/flux-1-schnell")
            .header("Authorization", "Bearer ${cfToken.trim()}")
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()
        http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw HttpCode(r.code, errBody(r.body?.string()))
            val img = JSONObject(r.body!!.string()).optJSONObject("result")?.optString("image").orEmpty()
            Base64.decode(img, Base64.DEFAULT)
        }
    }

    private suspend fun pollinations(base: String, prompt: String, w: Int, h: Int, seed: Int, key: String): ByteArray = withContext(Dispatchers.IO) {
        val k = minOf(1.0, 1440.0 / maxOf(w, h))
        val q = URLEncoder.encode(prompt.take(1500), "UTF-8").replace("+", "%20")
        val url = "$base$q?width=${(w * k).toInt()}&height=${(h * k).toInt()}&seed=$seed&nologo=true&model=flux&referrer=sozklip"
        val rb = Request.Builder().url(url)
        if (key.isNotBlank()) rb.header("Authorization", "Bearer ${key.trim()}")
        http.newCall(rb.build()).execute().use { r ->
            if (!r.isSuccessful) throw HttpCode(r.code, errBody(r.body?.string()))
            r.body!!.bytes()
        }
    }

    private fun isImage(b: ByteArray): Boolean {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(b, 0, b.size, o)
        return o.outWidth > 0
    }
}
