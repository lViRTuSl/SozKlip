package com.virtus.sozklip.ai

import ai.onnxruntime.*
import android.content.Context
import android.graphics.Bitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.FloatBuffer
import java.nio.IntBuffer
import java.nio.LongBuffer
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext
import kotlin.math.sqrt

/**
 * Telefonda internetsiz görsel üretimi: SD-Turbo (ONNX, fp16 ağırlık), ONNX Runtime CPU.
 * Tek adımda 512x512 görsel. Model ~2,5 GB, bir kez indirilir ve SHA-256 ile doğrulanır.
 */
class LocalDiffusion(ctx: Context, private val http: OkHttpClient) {
    private val dir = File(ctx.filesDir, "sdturbo").apply { mkdirs() }
    private val base = "https://huggingface.co/v6t2b9/local-image-generator-models/resolve/main/sd-turbo/"
    private val files = listOf("tokenizer/vocab.json", "tokenizer/merges.txt", "vae_decoder/model.onnx", "text_encoder/model.onnx", "unet/model.onnx")
    private fun local(f: String) = File(dir, f.replace('/', '_'))
    private val okMark = File(dir, "verified")

    val ready get() = okMark.exists() && files.all { local(it).exists() }
    fun sizeOnDisk(): Long = dir.listFiles()?.sumOf { it.length() } ?: 0L
    fun delete() { close(); dir.listFiles()?.forEach { it.delete() } }

    /** İndirir (kaldığı yerden devam eder) ve her dosyayı boyut + SHA-256 ile doğrular. */
    suspend fun download(onProgress: (String, Float) -> Unit) = withContext(Dispatchers.IO) {
        okMark.delete()
        val metas = files.map { f -> f to meta(f) }
        val total = metas.sumOf { it.second.first }.coerceAtLeast(1)
        var doneBytes = 0L
        for ((f, meta) in metas) {
            val (size, sha) = meta
            val out = local(f)
            if (!(out.exists() && out.length() == size)) {
                val part = File(out.path + ".part")
                var tries = 0
                while (true) try {
                var have = if (part.exists()) part.length() else 0L
                if (have > size) { part.delete(); have = 0 }
                val req = Request.Builder().url(base + f).apply { if (have > 0) header("Range", "bytes=$have-") }.build()
                http.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) throw Exception("İndirme hatası HTTP ${r.code} ($f)")
                    if (r.code != 206) have = 0
                    RandomAccessFile(part, "rw").use { raf ->
                        raf.setLength(have); raf.seek(have)
                        val inp = r.body!!.byteStream(); val buf = ByteArray(1 shl 16)
                        var last = 0L
                        while (true) {
                            if (!coroutineContext.isActive) throw Exception("İndirme durduruldu")
                            val n = inp.read(buf); if (n < 0) break
                            raf.write(buf, 0, n); have += n
                            if (have - last > 4_000_000) { last = have; onProgress("İndiriliyor: ${f.substringBefore('/')}", (doneBytes + have) / total.toFloat()) }
                        }
                    }
                }
                if (part.length() != size) throw java.io.IOException("eksik")
                break
                } catch (e: java.io.IOException) {
                    // bağlantı koptu: bekle, kaldığı yerden devam et
                    if (++tries >= 8) throw Exception("İndirme tamamlanamadı ($f): ${e.message}")
                    onProgress("Bağlantı koptu, devam ediliyor…", doneBytes / total.toFloat())
                    kotlinx.coroutines.delay(3000L * tries)
                }
                part.renameTo(out)
            }
            if (sha != null) {
                onProgress("Doğrulanıyor: ${f.substringBefore('/')}", (doneBytes + size) / total.toFloat())
                if (sha256(out) != sha) { out.delete(); throw Exception("Dosya bozuk ($f), tekrar indir") }
            }
            doneBytes += size
        }
        okMark.writeText("ok")
        onProgress("Hazır", 1f)
    }

    /** Boyut ve gerçek SHA-256 Hugging Face API'sinden (lfs.oid). ETag Xet özeti olabildiği için kullanılmaz. */
    private fun meta(f: String): Pair<Long, String?> {
        val folder = "sd-turbo/" + f.substringBeforeLast('/')
        val url = "https://huggingface.co/api/models/v6t2b9/local-image-generator-models/tree/main/$folder"
        http.newCall(Request.Builder().url(url).build()).execute().use { r ->
            if (!r.isSuccessful) throw Exception("Dosya bilgisi alınamadı (HTTP ${r.code})")
            val arr = org.json.JSONArray(r.body!!.string())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                if (o.optString("path") != "sd-turbo/$f") continue
                val lfs = o.optJSONObject("lfs")
                val size = lfs?.optLong("size", -1)?.takeIf { it > 0 } ?: o.getLong("size")
                return size to lfs?.optString("oid")?.takeIf { it.matches(Regex("[0-9a-f]{64}")) }
            }
            throw Exception("Dosya bulunamadı: $f")
        }
    }

    private fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { i -> val b = ByteArray(1 shl 20); while (true) { val n = i.read(b); if (n < 0) break; md.update(b, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    // ---------- üretim ----------
    private val env by lazy { OrtEnvironment.getEnvironment() }
    private var te: OrtSession? = null; private var unet: OrtSession? = null; private var vae: OrtSession? = null
    private var tok: ClipTokenizer? = null

    private fun open(f: String): OrtSession = env.createSession(local(f).path, OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(2, 8))
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
    })

    fun close() { te?.close(); unet?.close(); vae?.close(); te = null; unet = null; vae = null }

    suspend fun generate(prompt: String, seed: Int): Bitmap = withContext(Dispatchers.Default) {
        check(ready) { "Model indirilmemiş" }
        val tk = tok ?: ClipTokenizer(local("tokenizer/vocab.json"), local("tokenizer/merges.txt")).also { tok = it }
        val te = te ?: open("text_encoder/model.onnx").also { te = it }
        val unet = unet ?: open("unet/model.onnx").also { unet = it }
        val vae = vae ?: open("vae_decoder/model.onnx").also { vae = it }
        val ids = tk.encode(prompt)

        // 1) metin -> gizli durumlar
        val idName = te.inputNames.first()
        val idType = (te.inputInfo[idName]!!.info as TensorInfo).type
        val idTensor = if (idType == OnnxJavaType.INT64) OnnxTensor.createTensor(env, LongBuffer.wrap(LongArray(77) { ids[it].toLong() }), longArrayOf(1, 77))
                       else OnnxTensor.createTensor(env, IntBuffer.wrap(ids), longArrayOf(1, 77))
        val (hidden, hShape) = idTensor.use { t -> te.run(mapOf(idName to t)).use { r -> (r[0] as OnnxTensor).let { o -> floatsOf(o) to o.info.shape } } }

        // 2) tek adım Euler (SD-Turbo, t=999)
        val sigma = sigmaAt(999)
        val rnd = java.util.Random(seed.toLong())
        val n = 4 * 64 * 64
        val noise = FloatArray(n) { rnd.nextGaussian().toFloat() }
        val scale = (1.0 / sqrt(sigma * sigma + 1.0)).toFloat()
        val latentIn = FloatArray(n) { noise[it] * sigma.toFloat() * scale }
        val inputs = HashMap<String, OnnxTensor>()
        try {
            for ((name, ni) in unet.inputInfo) {
                val ti = ni.info as TensorInfo
                inputs[name] = when {
                    name.contains("time", true) -> {
                        val shape = if (ti.shape.isEmpty()) longArrayOf() else longArrayOf(1)
                        if (ti.type == OnnxJavaType.INT64) OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(999)), shape)
                        else OnnxTensor.createTensor(env, FloatBuffer.wrap(floatArrayOf(999f)), shape)
                    }
                    name.contains("encoder", true) || name.contains("hidden", true) -> OnnxTensor.createTensor(env, FloatBuffer.wrap(hidden), hShape)
                    else -> OnnxTensor.createTensor(env, FloatBuffer.wrap(latentIn), longArrayOf(1, 4, 64, 64))
                }
            }
            val eps = unet.run(inputs).use { r -> floatsOf(r[0] as OnnxTensor) }
            // x0 = x - sigma * eps, VAE ölçeği
            val lat = FloatArray(n) { (noise[it] * sigma.toFloat() - sigma.toFloat() * eps[it]) / 0.18215f }
            val vName = vae.inputNames.first()
            val img = OnnxTensor.createTensor(env, FloatBuffer.wrap(lat), longArrayOf(1, 4, 64, 64)).use { t ->
                vae.run(mapOf(vName to t)).use { r -> floatsOf(r[0] as OnnxTensor) }
            }
            val px = 512 * 512
            val pixels = IntArray(px) { i ->
                fun c(v: Float) = ((v / 2f + 0.5f).coerceIn(0f, 1f) * 255f).toInt()
                (0xFF shl 24) or (c(img[i]) shl 16) or (c(img[px + i]) shl 8) or c(img[2 * px + i])
            }
            Bitmap.createBitmap(pixels, 512, 512, Bitmap.Config.ARGB_8888)
        } finally { inputs.values.forEach { it.close() } }
    }

    private fun floatsOf(t: OnnxTensor): FloatArray {
        val fb = t.floatBuffer; val a = FloatArray(fb.remaining()); fb.get(a); return a
    }

    private fun sigmaAt(t: Int): Double {
        // scaled_linear beta çizelgesi (SD 2.x)
        val bs = sqrt(0.00085); val be = sqrt(0.012)
        var ac = 1.0
        for (i in 0..t) { val b = bs + (be - bs) * i / 999.0; ac *= 1 - b * b }
        return sqrt((1 - ac) / ac)
    }

    fun save(b: Bitmap, out: File) = FileOutputStream(out).use { b.compress(Bitmap.CompressFormat.JPEG, 93, it) }
}

/** CLIP BPE tokenizer (SD 2.x / OpenCLIP). */
class ClipTokenizer(vocabFile: File, mergesFile: File) {
    private val vocab = HashMap<String, Int>()
    private val ranks = HashMap<Pair<String, String>, Int>()
    private val byteEnc = HashMap<Int, Char>()
    private val cache = HashMap<String, List<String>>()
    private val pat = Regex("""<\|startoftext\|>|<\|endoftext\|>|'s|'t|'re|'ve|'m|'ll|'d|\p{L}+|\p{N}|[^\s\p{L}\p{N}]+""")

    init {
        JSONObject(vocabFile.readText()).let { j -> j.keys().forEach { k -> vocab[k] = j.getInt(k) } }
        mergesFile.readLines().drop(1).forEachIndexed { i, l ->
            val p = l.split(' '); if (p.size == 2) ranks[p[0] to p[1]] = i
        }
        val bs = (33..126) + (161..172) + (174..255)
        bs.forEach { byteEnc[it] = it.toChar() }
        var n = 0
        for (b in 0..255) if (b !in byteEnc) { byteEnc[b] = (256 + n).toChar(); n++ }
    }

    private fun bpe(token: String): List<String> = cache.getOrPut(token) {
        var word = token.map { it.toString() }.toMutableList()
        word[word.lastIndex] = word.last() + "</w>"
        while (word.size > 1) {
            var best: Pair<String, String>? = null; var bestRank = Int.MAX_VALUE
            for (i in 0 until word.size - 1) { val r = ranks[word[i] to word[i + 1]] ?: continue; if (r < bestRank) { bestRank = r; best = word[i] to word[i + 1] } }
            val b = best ?: break
            val nw = ArrayList<String>(); var i = 0
            while (i < word.size) {
                if (i < word.size - 1 && word[i] == b.first && word[i + 1] == b.second) { nw += b.first + b.second; i += 2 } else { nw += word[i]; i++ }
            }
            word = nw
        }
        word
    }

    fun encode(text: String): IntArray {
        val clean = text.lowercase().replace(Regex("\\s+"), " ").trim()
        val out = ArrayList<Int>(); out += vocab["<|startoftext|>"] ?: 49406
        for (m in pat.findAll(clean)) {
            val enc = m.value.toByteArray(Charsets.UTF_8).map { byteEnc[it.toInt() and 0xFF]!! }.joinToString("")
            bpe(enc).forEach { vocab[it]?.let(out::add) }
            if (out.size >= 76) break
        }
        val ids = out.take(76).toMutableList(); ids += vocab["<|endoftext|>"] ?: 49407
        while (ids.size < 77) ids += 0
        return ids.toIntArray()
    }
}
