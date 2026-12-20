package com.virtus.sozklip.pc

import android.content.Context
import android.net.ConnectivityManager
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.*
import java.util.concurrent.TimeUnit

/** Bilgisayardaki "SözKlip Sunucu" ile konuşur (yerel ağ, port 8765). */
class PcClient(base: OkHttpClient) {
    private val http = base.newBuilder().connectTimeout(4, TimeUnit.SECONDS).readTimeout(15, TimeUnit.MINUTES).build()
    private val quick = base.newBuilder().connectTimeout(400, TimeUnit.MILLISECONDS).readTimeout(1500, TimeUnit.MILLISECONDS).build()
    var host: String = ""
    private val url get() = "http://$host:8765"
    private val JSON = "application/json".toMediaType()

    // ---------- bulma ----------
    /** Ağdaki tüm SözKlip bilgisayarları: (ip, ad). */
    suspend fun discover(ctx: Context): List<Pair<String, String>> = withContext(Dispatchers.IO) {
        udpDiscover().ifEmpty { scan(ctx)?.let { h -> listOf(h to (hello(h, quick)?.optString("name") ?: h)) } ?: emptyList() }
    }

    private fun udpDiscover(): List<Pair<String, String>> {
        val out = LinkedHashMap<String, String>()
        try {
            DatagramSocket().use { s ->
                s.broadcast = true; s.soTimeout = 400
                val msg = "SOZKLIP?".toByteArray()
                repeat(2) { s.send(DatagramPacket(msg, msg.size, InetAddress.getByName("255.255.255.255"), 8766)) }
                val end = System.currentTimeMillis() + 1800
                while (System.currentTimeMillis() < end) {
                    val buf = ByteArray(1024); val p = DatagramPacket(buf, buf.size)
                    try { s.receive(p) } catch (_: java.net.SocketTimeoutException) { continue }
                    val t = String(buf, 0, p.length)
                    if (t.startsWith("SOZKLIP!")) {
                        val ip = p.address.hostAddress ?: continue
                        out[ip] = runCatching { JSONObject(t.substring(8)).optString("name") }.getOrNull()?.ifBlank { null } ?: ip
                    }
                }
            }
        } catch (_: Exception) {}
        return out.toList()
    }

    private suspend fun scan(ctx: Context): String? = coroutineScope {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val la = cm.getLinkProperties(cm.activeNetwork)?.linkAddresses?.firstOrNull { it.address is Inet4Address && !it.address.isLoopbackAddress }
            ?: return@coroutineScope null
        val ip = la.address.address
        val prefix = "${ip[0].toInt() and 255}.${ip[1].toInt() and 255}.${ip[2].toInt() and 255}."
        val sem = Semaphore(48)
        val found = CompletableDeferred<String?>()
        val jobs = (1..254).map { n ->
            launch {
                sem.withPermit {
                    if (found.isCompleted) return@withPermit
                    val h = prefix + n
                    if (hello(h, quick) != null) found.complete(h)
                }
            }
        }
        launch { jobs.joinAll(); found.complete(null) }
        found.await().also { jobs.forEach { it.cancel() } }
    }

    private fun hello(h: String, c: OkHttpClient): JSONObject? = try {
        c.newCall(Request.Builder().url("http://$h:8765/hello").build()).execute().use { r ->
            if (r.isSuccessful) JSONObject(r.body!!.string()).takeIf { it.optString("app") == "SozKlip" } else null
        }
    } catch (_: Exception) { null }

    suspend fun hello(): JSONObject? = withContext(Dispatchers.IO) { if (host.isBlank()) null else hello(host, quick) }

    // ---------- genel ----------
    suspend fun get(path: String): String = withContext(Dispatchers.IO) {
        http.newCall(Request.Builder().url(url + path).build()).execute().use { r ->
            val s = r.body?.string().orEmpty(); if (!r.isSuccessful) throw Exception(err(s, r.code)); s
        }
    }
    suspend fun bytes(path: String): ByteArray = withContext(Dispatchers.IO) {
        http.newCall(Request.Builder().url(url + path).build()).execute().use { r ->
            if (!r.isSuccessful) throw Exception(err(r.body?.string(), r.code)); r.body!!.bytes()
        }
    }
    suspend fun post(path: String, body: JSONObject = JSONObject()): String = withContext(Dispatchers.IO) {
        http.newCall(Request.Builder().url(url + path).post(body.toString().toRequestBody(JSON)).build()).execute().use { r ->
            val s = r.body?.string().orEmpty(); if (!r.isSuccessful) throw Exception(err(s, r.code)); s
        }
    }
    suspend fun put(path: String, data: ByteArray) = withContext(Dispatchers.IO) {
        http.newCall(Request.Builder().url(url + path).post(data.toRequestBody("application/octet-stream".toMediaType())).build()).execute().use { r ->
            if (!r.isSuccessful) throw Exception(err(r.body?.string(), r.code))
        }
    }
    suspend fun downloadTo(path: String, f: java.io.File) = withContext(Dispatchers.IO) {
        http.newCall(Request.Builder().url(url + path).build()).execute().use { r ->
            if (!r.isSuccessful) throw Exception(err(r.body?.string(), r.code))
            f.outputStream().use { o -> r.body!!.byteStream().copyTo(o) }
        }
    }
    suspend fun submitJob(j: JSONObject): String = JSONObject(post("/jobs", j)).getString("id")
    suspend fun jobs() = JSONArray(get("/jobs"))
    suspend fun job(id: String) = JSONObject(get("/jobs/$id"))
    suspend fun jobAction(id: String, a: String) = post("/jobs/$id/$a")

    private fun err(s: String?, code: Int) = runCatching { JSONObject(s ?: "").optString("error") }.getOrNull()?.ifBlank { null } ?: "HTTP $code"
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    suspend fun status() = JSONObject(get("/sozklip/status"))
    suspend fun setup(video: Boolean) = post("/sozklip/setup" + if (video) "?video=1" else "")
    suspend fun startServices() = post("/sozklip/start")
    suspend fun updateServer(): String = JSONObject(post("/update")).optString("msg")
    suspend fun cmd(c: String, asSystem: Boolean = false) =
        JSONObject(post("/cmd", JSONObject().put("cmd", c).put("timeout", 300).put("as", if (asSystem) "system" else "user")))
    suspend fun procs() = JSONArray(get("/proc"))
    suspend fun kill(pid: Int) = post("/proc/kill", JSONObject().put("pid", pid))
    suspend fun power(a: String) = post("/power", JSONObject().put("action", a))
    suspend fun launch(path: String) = post("/launch", JSONObject().put("path", path))
    suspend fun screen() = bytes("/screen")
    suspend fun list(path: String) = JSONObject(get("/fs/list?path=" + enc(path)))
    suspend fun download(path: String) = bytes("/fs/get?path=" + enc(path))
    suspend fun upload(path: String, data: ByteArray) = put("/fs/put?path=" + enc(path), data)
    suspend fun delete(path: String) = post("/fs/delete?path=" + enc(path))
    suspend fun mkdir(path: String) = post("/fs/mkdir?path=" + enc(path))
    suspend fun log() = get("/log")

    // ---------- LM Studio ----------
    suspend fun llmReady(): Boolean = runCatching { JSONObject(get("/llm/v1/models")).optJSONArray("data")?.length() ?: 0 > 0 }.getOrDefault(false)

    /** LM Studio sohbet modelleri (yüklü olan işaretli) ve otomatik seçim. */
    suspend fun llmModels(): Pair<List<Pair<String, Boolean>>, String> {
        val o = JSONObject(get("/llm_models"))
        val a = o.optJSONArray("models") ?: JSONArray()
        val list = (0 until a.length()).map { a.getJSONObject(it).let { m -> m.getString("id") to m.optBoolean("loaded") } }
        return list to o.optString("auto").let { if (it == "null") "" else it }
    }

    suspend fun chat(prompt: String, want: String = ""): String {
        val list = runCatching { llmModels() }.getOrNull()
        val id = list?.let { (ms, auto) -> want.takeIf { w -> w.isNotBlank() && ms.any { it.first == w } } ?: auto.ifBlank { null } }
            ?: JSONObject(get("/llm/v1/models")).getJSONArray("data").let { m ->
                (0 until m.length()).map { m.getJSONObject(it).getString("id") }.firstOrNull { !it.contains("embed", true) }
            } ?: throw Exception("LM Studio'da model yok")
        val body = JSONObject().put("model", id).put("temperature", 0.8)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", prompt)))
        val r = JSONObject(post("/llm/v1/chat/completions", body))
        return r.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
    }

    // ---------- ComfyUI ----------
    suspend fun comfyReady(): Boolean = runCatching { get("/comfy/system_stats"); true }.getOrDefault(false)

    private suspend fun runWorkflow(wf: JSONObject, saveNode: String): List<ByteArray> {
        val id = JSONObject(post("/comfy/prompt", JSONObject().put("prompt", wf).put("client_id", "sozklip"))).getString("prompt_id")
        val t0 = System.currentTimeMillis()
        while (System.currentTimeMillis() - t0 < 20 * 60_000) {
            delay(1500)
            val h = JSONObject(get("/comfy/history/$id"))
            val item = h.optJSONObject(id) ?: continue
            item.optJSONObject("status")?.let { st -> if (st.optString("status_str") == "error") throw Exception("ComfyUI hata: " + st.optJSONArray("messages")?.toString()?.take(200)) }
            val imgs = item.optJSONObject("outputs")?.optJSONObject(saveNode)?.optJSONArray("images") ?: continue
            return (0 until imgs.length()).map { i ->
                val o = imgs.getJSONObject(i)
                bytes("/comfy/view?filename=${enc(o.getString("filename"))}&subfolder=${enc(o.optString("subfolder"))}&type=${enc(o.optString("type", "output"))}")
            }
        }
        throw Exception("ComfyUI zaman aşımı")
    }

    private fun node(cls: String, inputs: JSONObject) = JSONObject().put("class_type", cls).put("inputs", inputs)
    private fun ref(n: String, i: Int = 0) = JSONArray().put(n).put(i)

    suspend fun fluxImage(prompt: String, w: Int, h: Int, seed: Int): ByteArray {
        val (iw, ih) = when { w > h -> 1280 to 720; h > w -> 720 to 1280; else -> 1024 to 1024 }
        val wf = JSONObject()
            .put("1", node("UnetLoaderGGUF", JSONObject().put("unet_name", "flux1-schnell-Q4_K_S.gguf")))
            .put("2", node("DualCLIPLoader", JSONObject().put("clip_name1", "t5xxl_fp8_e4m3fn.safetensors").put("clip_name2", "clip_l.safetensors").put("type", "flux")))
            .put("3", node("VAELoader", JSONObject().put("vae_name", "ae.safetensors")))
            .put("4", node("CLIPTextEncode", JSONObject().put("text", prompt).put("clip", ref("2"))))
            .put("5", node("CLIPTextEncode", JSONObject().put("text", "").put("clip", ref("2"))))
            .put("6", node("EmptySD3LatentImage", JSONObject().put("width", iw).put("height", ih).put("batch_size", 1)))
            .put("7", node("KSampler", JSONObject().put("model", ref("1")).put("seed", seed).put("steps", 4).put("cfg", 1.0)
                .put("sampler_name", "euler").put("scheduler", "simple").put("positive", ref("4")).put("negative", ref("5"))
                .put("latent_image", ref("6")).put("denoise", 1.0)))
            .put("8", node("VAEDecode", JSONObject().put("samples", ref("7")).put("vae", ref("3"))))
            .put("9", node("SaveImage", JSONObject().put("images", ref("8")).put("filename_prefix", "sozklip")))
        return runWorkflow(wf, "9").first()
    }

    /** Wan 2.1 1.3B: 33 kare (~2 sn, 16 fps) kısa klip; kareler PNG olarak döner. */
    suspend fun wanVideo(prompt: String, landscape: Boolean, seed: Int): List<ByteArray> {
        val (vw, vh) = if (landscape) 832 to 480 else 480 to 832
        val wf = JSONObject()
            .put("1", node("UNETLoader", JSONObject().put("unet_name", "wan2.1_t2v_1.3B_fp16.safetensors").put("weight_dtype", "default")))
            .put("2", node("CLIPLoader", JSONObject().put("clip_name", "umt5_xxl_fp8_e4m3fn_scaled.safetensors").put("type", "wan")))
            .put("3", node("VAELoader", JSONObject().put("vae_name", "wan_2.1_vae.safetensors")))
            .put("4", node("CLIPTextEncode", JSONObject().put("text", prompt).put("clip", ref("2"))))
            .put("5", node("CLIPTextEncode", JSONObject().put("text", "blurry, low quality, static, text, watermark, distorted, extra limbs").put("clip", ref("2"))))
            .put("6", node("EmptyHunyuanLatentVideo", JSONObject().put("width", vw).put("height", vh).put("length", 33).put("batch_size", 1)))
            .put("7", node("ModelSamplingSD3", JSONObject().put("model", ref("1")).put("shift", 8.0)))
            .put("8", node("KSampler", JSONObject().put("model", ref("7")).put("seed", seed).put("steps", 20).put("cfg", 6.0)
                .put("sampler_name", "uni_pc").put("scheduler", "simple").put("positive", ref("4")).put("negative", ref("5"))
                .put("latent_image", ref("6")).put("denoise", 1.0)))
            .put("9", node("VAEDecode", JSONObject().put("samples", ref("8")).put("vae", ref("3"))))
            .put("10", node("SaveImage", JSONObject().put("images", ref("9")).put("filename_prefix", "sozklip_wan")))
        return runWorkflow(wf, "10")
    }
}
