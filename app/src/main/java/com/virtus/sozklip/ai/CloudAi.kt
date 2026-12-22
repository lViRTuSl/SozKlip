package com.virtus.sozklip.ai

import android.util.Base64
import com.virtus.sozklip.data.Prefs
import com.virtus.sozklip.data.Provider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

class HttpError(val code: Int, val body: String, val raw: String = body, val retryAfter: String? = null) : Exception("HTTP $code${if (body.isNotBlank()) ": $body" else ""}")

/** Tüm bulut sağlayıcılarına tek kapıdan erişim (metin, görsel, video). */
class CloudAi(private val http: OkHttpClient, private val prefs: Prefs) {
    private val json = "application/json".toMediaType()

    private fun errText(s: String?): String = runCatching {
        val o = JSONObject(s ?: "")
        o.optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }
            ?: o.optJSONArray("errors")?.optJSONObject(0)?.optString("message")?.takeIf { it.isNotBlank() }
            ?: o.optString("detail").ifBlank { o.optString("message") }.ifBlank { o.optString("error") }
    }.getOrNull()?.takeIf { it.isNotBlank() }?.take(160) ?: (s ?: "").take(160)

    private suspend fun exec(r: Request): ByteArray = withContext(Dispatchers.IO) {
        http.newCall(r).execute().use { res ->
            val b = res.body?.bytes() ?: ByteArray(0)
            if (!res.isSuccessful) String(b).let { throw HttpError(res.code, errText(it), it.take(4000), res.header("Retry-After")) }
            b
        }
    }
    private fun post(url: String, body: JSONObject, vararg h: Pair<String, String>) =
        Request.Builder().url(url).post(body.toString().toRequestBody(json)).apply { h.forEach { header(it.first, it.second) } }.build()
    private fun get(url: String, vararg h: Pair<String, String>) =
        Request.Builder().url(url).apply { h.forEach { header(it.first, it.second) } }.build()
    private suspend fun jpost(url: String, body: JSONObject, vararg h: Pair<String, String>) = JSONObject(String(exec(post(url, body, *h))))
    private suspend fun jget(url: String, vararg h: Pair<String, String>) = JSONObject(String(exec(get(url, *h))))
    private suspend fun download(url: String) = exec(get(url))

    // ================= METİN =================
    private val openAiBase = mapOf(
        "groq" to "https://api.groq.com/openai/v1", "openrouter" to "https://openrouter.ai/api/v1",
        "mistral" to "https://api.mistral.ai/v1", "openai" to "https://api.openai.com/v1", "deepseek" to "https://api.deepseek.com/v1",
    )

    /** Her çağrıyı sayar; kota/bakiye hatasında sağlayıcıyı günün sonuna kadar "bitti" işaretler. */
    private suspend fun <T> track(pr: Provider, block: suspend () -> T): T = try {
        block().also { prefs.countUse(pr) }
    } catch (e: Exception) {
        val code = (e as? HttpError)?.code ?: (e as? GeminiException)?.code ?: 0
        val full = (e as? HttpError)?.raw ?: (e as? GeminiException)?.raw ?: (e.message ?: "")
        val hit = Limits.classify(code, full)
        when (hit) {
            Limits.Hit.DAY -> prefs.markExhausted(pr)
            Limits.Hit.SHORT -> prefs.markCooldown(pr, Limits.cooldownMs((e as? HttpError)?.retryAfter, full))
            Limits.Hit.NONE -> {}
        }
        prefs.setError(pr, when (hit) { Limits.Hit.DAY -> "Kota/bakiye bitti: "; Limits.Hit.SHORT -> "Kısa süreli sınır: "; else -> "" } + (e.message ?: e.javaClass.simpleName))
        throw e
    }

    suspend fun text(pr: Provider, prompt: String, json: Boolean = true): String = track(pr) { textRaw(pr, prompt, json) }
    suspend fun image(pr: Provider, prompt: String, w: Int, h: Int, seed: Int): ByteArray = track(pr) { imageRaw(pr, prompt, w, h, seed) }
    suspend fun video(pr: Provider, image: ByteArray, prompt: String, aspect: String, onWait: (String) -> Unit): ByteArray =
        track(pr) { videoRaw(pr, image, prompt, aspect, onWait) }

    private suspend fun textRaw(pr: Provider, prompt: String, json: Boolean): String {
        val key = prefs.key(pr); val model = prefs.model(pr)
        return when (pr.id) {
            "gemini" -> GeminiCloud(key, http).text(model, prompt, json = json)
            "anthropic" -> jpost("https://api.anthropic.com/v1/messages",
                JSONObject().put("model", model).put("max_tokens", 8000)
                    .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", prompt))),
                "x-api-key" to key, "anthropic-version" to "2023-06-01")
                .getJSONArray("content").let { c -> (0 until c.length()).joinToString("") { c.getJSONObject(it).optString("text") } }
            else -> jpost(openAiBase.getValue(pr.id) + "/chat/completions",
                JSONObject().put("model", model).put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", prompt))),
                "Authorization" to "Bearer $key")
                .getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
        }
    }

    // ================= SES → KELİME ZAMANLARI (Groq Whisper) =================
    suspend fun transcribeWords(pr: Provider, mp3: ByteArray, lang: String?): List<WordAlign.W> = track(pr) { transcribeRaw(pr, mp3, lang) }
    private suspend fun transcribeRaw(pr: Provider, mp3: ByteArray, lang: String?): List<WordAlign.W> {
        val b = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("file", "song.mp3", mp3.toRequestBody("audio/mpeg".toMediaType()))
            .addFormDataPart("model", "whisper-large-v3-turbo")
            .addFormDataPart("response_format", "verbose_json")
            .addFormDataPart("timestamp_granularities[]", "word")
            .addFormDataPart("temperature", "0")
        if (lang != null) b.addFormDataPart("language", lang)
        val o = JSONObject(String(exec(Request.Builder().url("https://api.groq.com/openai/v1/audio/transcriptions").post(b.build())
            .header("Authorization", "Bearer ${prefs.key(pr)}").build())))
        val arr = o.optJSONArray("words") ?: return emptyList()
        return (0 until arr.length()).map { arr.getJSONObject(it) }.map {
            WordAlign.W(it.optString("word"), (it.optDouble("start") * 1000).toLong(), (it.optDouble("end") * 1000).toLong())
        }
    }

    // ================= GÖRSEL =================
    private suspend fun imageRaw(pr: Provider, prompt: String, w: Int, h: Int, seed: Int): ByteArray {
        val key = prefs.key(pr); val model = prefs.model(pr)
        val land = w > h; val square = w == h
        val ratio = if (square) "1:1" else if (land) "16:9" else "9:16"
        return when (pr.id) {
            "cloudflare" -> jpost("https://api.cloudflare.com/client/v4/accounts/${prefs.extra(pr)}/ai/run/$model",
                JSONObject().put("prompt", prompt.take(2000)).put("steps", 4), "Authorization" to "Bearer $key") // şema "seed" kabul etmiyor
                .optJSONObject("result")?.optString("image").orEmpty().let { Base64.decode(it, Base64.DEFAULT) }
            "pollinations" -> {
                val k = minOf(1.0, 1440.0 / maxOf(w, h))
                val q = URLEncoder.encode(prompt.take(1500), "UTF-8").replace("+", "%20")
                val url = "https://gen.pollinations.ai/image/$q?width=${(w * k).toInt()}&height=${(h * k).toInt()}&seed=$seed&nologo=true&model=$model&referrer=sozklip"
                exec(if (key.isNotBlank()) get(url, "Authorization" to "Bearer $key") else get(url))
            }
            "together" -> {
                val (iw, ih) = if (square) 1024 to 1024 else if (land) 1344 to 768 else 768 to 1344
                jpost("https://api.together.xyz/v1/images/generations",
                    JSONObject().put("model", model).put("prompt", prompt).put("width", iw).put("height", ih).put("steps", 4).put("n", 1)
                        .put("seed", seed).put("response_format", "base64"), "Authorization" to "Bearer $key")
                    .getJSONArray("data").getJSONObject(0).let { d ->
                        d.optString("b64_json").takeIf { it.isNotBlank() }?.let { Base64.decode(it, Base64.DEFAULT) } ?: download(d.getString("url"))
                    }
            }
            "fal" -> jpost("https://fal.run/$model",
                JSONObject().put("prompt", prompt).put("seed", seed)
                    .put("image_size", if (square) "square_hd" else if (land) "landscape_16_9" else "portrait_16_9"),
                "Authorization" to "Key $key")
                .getJSONArray("images").getJSONObject(0).getString("url").let { download(it) }
            "replicate" -> {
                val o = jpost("https://api.replicate.com/v1/models/$model/predictions",
                    JSONObject().put("input", JSONObject().put("prompt", prompt).put("aspect_ratio", ratio).put("seed", seed).put("output_format", "jpg")),
                    "Authorization" to "Bearer $key", "Prefer" to "wait")
                download(replicateOut(o, key))
            }
            "openai_img" -> jpost("https://api.openai.com/v1/images/generations",
                JSONObject().put("model", model).put("prompt", prompt.take(30000)).put("n", 1)
                    .put("size", if (square) "1024x1024" else if (land) "1536x1024" else "1024x1536"),
                "Authorization" to "Bearer $key")
                .getJSONArray("data").getJSONObject(0).let { d ->
                    d.optString("b64_json").takeIf { it.isNotBlank() }?.let { Base64.decode(it, Base64.DEFAULT) } ?: download(d.getString("url"))
                }
            "stability" -> {
                val body = MultipartBody.Builder().setType(MultipartBody.FORM)
                    .addFormDataPart("prompt", prompt.take(10000)).addFormDataPart("negative_prompt", Planner.NEGATIVE).addFormDataPart("aspect_ratio", ratio)
                    .addFormDataPart("output_format", "jpeg").addFormDataPart("seed", seed.toString()).build()
                exec(Request.Builder().url("https://api.stability.ai/v2beta/stable-image/generate/$model").post(body)
                    .header("Authorization", "Bearer $key").header("Accept", "image/*").build())
            }
            "gemini_img" -> GeminiCloud(key, http).image(model, "Generate an image: $prompt")
            else -> throw Exception("bilinmeyen sağlayıcı ${pr.id}")
        }
    }

    /** Replicate: "Prefer: wait" yetmezse tahmin bitene kadar bekler, çıktı adresini döndürür. */
    private suspend fun replicateOut(start: JSONObject, key: String): String {
        var o = start
        repeat(120) {
            when (o.optString("status")) {
                "succeeded" -> return o.opt("output").let { if (it is JSONArray) it.getString(0) else it.toString() }
                "failed", "canceled" -> throw Exception("Replicate: ${o.optString("error").take(160)}")
            }
            delay(2000)
            o = jget(o.getJSONObject("urls").getString("get"), "Authorization" to "Bearer $key")
        }
        throw Exception("Replicate zaman aşımı")
    }

    // ================= VİDEO =================
    /** Sahne görselini kısa bir videoya çevirir; mp4 baytlarını döndürür. */
    private suspend fun videoRaw(pr: Provider, image: ByteArray, prompt: String, aspect: String, onWait: (String) -> Unit): ByteArray {
        val key = prefs.key(pr); val model = prefs.model(pr)
        return when (pr.id) {
            "fal_video" -> {
                val dataUri = "data:image/jpeg;base64," + Base64.encodeToString(image, Base64.NO_WRAP)
                val auth = "Authorization" to "Key $key"
                val sub = jpost("https://queue.fal.run/$model",
                    JSONObject().put("prompt", prompt.take(1500)).put("image_url", dataUri).put("aspect_ratio", aspect), auth)
                val status = sub.getString("status_url"); val resp = sub.getString("response_url")
                val t0 = System.currentTimeMillis()
                while (true) {
                    delay(5000)
                    val st = jget(status, auth)
                    when (st.optString("status")) {
                        "COMPLETED" -> {
                            st.optString("error").takeIf { it.isNotBlank() && it != "null" }?.let { throw Exception("fal: $it") }
                            val r = jget(resp, auth)
                            val url = r.optJSONObject("video")?.optString("url")
                                ?: r.optJSONArray("videos")?.optJSONObject(0)?.optString("url")
                                ?: throw Exception("fal: video adresi yok")
                            return download(url)
                        }
                        "IN_QUEUE" -> onWait("sırada (${st.optInt("queue_position")})")
                        else -> onWait("üretiliyor")
                    }
                    if (System.currentTimeMillis() - t0 > 15 * 60_000) throw Exception("fal: 15 dakikada bitmedi")
                }
                @Suppress("UNREACHABLE_CODE") ByteArray(0)
            }
            else -> throw Exception("bilinmeyen video sağlayıcısı ${pr.id}")
        }
    }

    // ================= KOTA / ANAHTAR SORGUSU =================
    /** Sağlayıcının sunduğu resmi uç noktadan kalan hakkı ya da anahtarın geçerliliğini sorar. */
    suspend fun check(pr: Provider): String {
        val key = prefs.key(pr); val b = "Authorization" to "Bearer $key"
        return try {
            when (pr.id) {
                "openrouter" -> jget("https://openrouter.ai/api/v1/key", b).getJSONObject("data").let { d ->
                    val f = d.optJSONObject("free_model_daily_requests")
                    listOfNotNull(f?.let { "ücretsiz model hakkı bugün ${it.optInt("remaining")}/${it.optInt("limit")}" },
                        d.opt("limit_remaining")?.takeIf { it != JSONObject.NULL }?.let { "anahtar limiti kalan $it kredi" })
                        .joinToString(" · ").ifBlank { "anahtar geçerli" }
                }
                "deepseek" -> jget("https://api.deepseek.com/user/balance", b).optJSONArray("balance_infos")?.optJSONObject(0)
                    ?.let { "bakiye ${it.optString("total_balance")} ${it.optString("currency")}" } ?: "anahtar geçerli"
                "stability" -> "bakiye ${jget("https://api.stability.ai/v1/user/balance", b).optDouble("credits")} kredi"
                "gemini", "gemini_img" -> { jget("https://generativelanguage.googleapis.com/v1beta/models?key=$key"); "anahtar geçerli" }
                "cloudflare" -> {
                    val ok = runCatching { jget("https://api.cloudflare.com/client/v4/user/tokens/verify", b) }.getOrNull()
                        ?: jget("https://api.cloudflare.com/client/v4/accounts/${prefs.extra(pr)}/tokens/verify", b)
                    if (ok.optJSONObject("result")?.optString("status") == "active") "anahtar geçerli" else "anahtar etkin değil"
                }
                "anthropic" -> { jget("https://api.anthropic.com/v1/models", "x-api-key" to key, "anthropic-version" to "2023-06-01"); "anahtar geçerli" }
                "replicate" -> { jget("https://api.replicate.com/v1/account", b); "anahtar geçerli" }
                "together" -> { exec(get("https://api.together.xyz/v1/models", b)); "anahtar geçerli" }
                "openai_img" -> { exec(get("https://api.openai.com/v1/models", b)); "anahtar geçerli" }
                in openAiBase -> { exec(get(openAiBase.getValue(pr.id) + "/models", b)); "anahtar geçerli" }
                "pollinations" -> "anahtarsız: 15 sn'de bir görsel"
                else -> "servis kalan hakkı göstermiyor"
            }.also { prefs.setRemote(pr, it) }
        } catch (e: Exception) {
            ("sorgu hatası: " + (e.message ?: "")).take(120).also { prefs.setRemote(pr, it) }
        }
    }
}
