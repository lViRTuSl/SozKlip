package com.virtus.sozklip.ui

import android.content.ContentValues
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.virtus.sozklip.AppViewModel
import com.virtus.sozklip.Screen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

@Composable
fun PcScreen(vm: AppViewModel) {
    var tab by remember { mutableIntStateOf(0) }
    val tabs = listOf("Durum", "Komut", "Dosyalar", "İşlemler", "Ekran")
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ vm.screen = Screen.HOME }) { Icon(Icons.Filled.ArrowBack, "Geri") }
            Column {
                Text("Bilgisayar", fontWeight = FontWeight.Bold, fontSize = 20.sp)
                Text(vm.pcInfo, fontSize = 12.sp, color = Accent)
            }
        }
        ScrollableTabRow(selectedTabIndex = tab, edgePadding = 8.dp) {
            tabs.forEachIndexed { i, t -> Tab(tab == i, { tab = i }, text = { Text(t) }) }
        }
        Box(Modifier.weight(1f).padding(14.dp)) {
            when (tab) {
                0 -> PcStatus(vm); 1 -> PcCommand(vm); 2 -> PcFiles(vm); 3 -> PcProcs(vm); else -> PcScreenShot(vm)
            }
        }
    }
}

@Composable
private fun runPc(vm: AppViewModel): (suspend () -> Unit) -> Unit {
    val scope = rememberCoroutineScope()
    return { block -> scope.launch { try { block() } catch (e: Exception) { vm.error = e.message ?: "Bağlantı hatası" } } }
}

@Composable
private fun PcStatus(vm: AppViewModel) {
    val run = runPc(vm)
    var st by remember { mutableStateOf<JSONObject?>(null) }
    var host by remember { mutableStateOf(vm.prefs.pcHost) }
    var usePc by remember { mutableStateOf(vm.prefs.usePc) }
    var video by remember { mutableStateOf(vm.prefs.pcVideo) }
    var confirm by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(vm.pc.host) {
        while (vm.pc.host.isNotBlank()) {
            st = runCatching { vm.pc.status() }.getOrNull()
            delay(if (st?.optBoolean("busy") == true) 2000 else 8000)
        }
    }
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Button({ vm.findPc() }) { Icon(Icons.Filled.Search, null); Spacer(Modifier.width(6.dp)); Text("Bilgisayarı bul") }
            Spacer(Modifier.width(8.dp))
            OutlinedTextField(host, { host = it }, label = { Text("IP") }, singleLine = true, modifier = Modifier.weight(1f))
            IconButton({ vm.setPcHost(host) }) { Icon(Icons.Filled.Check, "Kaydet") }
        }
        if (vm.pcList.size > 1) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            vm.pcList.forEach { (ip, name) ->
                FilterChip(vm.pc.host == ip, { vm.setPcHost(ip); host = ip; vm.pcInfo = "Bağlı: $name ($ip)" }, { Text("$name · $ip") })
            }
        }
        val s = st
        if (s != null) {
            val c = s.optJSONObject("comfy"); val l = s.optJSONObject("lmstudio")
            Text("ComfyUI: " + (if (c?.optBoolean("running") == true) "çalışıyor" else "kapalı") + (c?.optString("dir")?.let { if (it != "null") "  ($it)" else "" } ?: ""), fontSize = 13.sp)
            Text("LM Studio: " + (if (l?.optBoolean("running") == true) "çalışıyor" else "kapalı") +
                (l?.optString("app")?.takeIf { it.isNotBlank() && it != "null" }?.let { "" } ?: if (l?.optBoolean("cli") == true) "" else if (l?.has("cli") == true) " (bulunamadı)" else ""), fontSize = 13.sp)
            val g = s.optJSONArray("gpu"); val dev = s.optJSONObject("device")
            val gname = dev?.optString("name")?.takeIf { it.isNotBlank() } ?: (if ((g?.length() ?: 0) > 0) g!!.getString(0) else "bilinmiyor")
            val vram = dev?.optLong("vram") ?: 0L
            Text("Ekran kartı: $gname" + (if (vram > 0) " (${vram / 1_000_000_000} GB)" else "") +
                (dev?.optString("engine")?.takeIf { it.isNotBlank() && it != "null" }?.let { " · Motor: $it" } ?: ""), fontSize = 13.sp)
            s.optString("tip").takeIf { it.isNotBlank() && it != "null" }?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            Text("Görsel modu: " + (if (s.optString("profile") == "flux") "FLUX (güçlü kart)" else "SDXL Turbo (hafif; sahne videosu kapalı)") +
                " · Kodlayıcı: " + s.optString("encoder", "-"), fontSize = 13.sp)
            val mi = s.optJSONArray("missing_image"); val mv = s.optJSONArray("missing_video")
            Text("Görsel modelleri: " + if ((mi?.length() ?: 0) == 0) "tamam" else "${mi!!.length()} eksik", fontSize = 13.sp)
            if (s.optJSONObject("device")?.optBoolean("video", true) == false) Text("Sahne videoları: bu kartta çok yavaş olduğu için kapalı", fontSize = 13.sp)
            else Text("Video modelleri: " + if ((mv?.length() ?: 0) == 0) "tamam" else "${mv!!.length()} eksik", fontSize = 13.sp)
            if (s.optString("step").isNotBlank()) Text(s.optString("step"), color = Accent, fontSize = 13.sp)
            s.optJSONObject("downloads")?.let { d ->
                d.keys().forEach { k ->
                    val o = d.getJSONObject(k); val tot = o.optLong("total"); val done = o.optLong("done")
                    if (o.optString("status") != "tamam") {
                        Text("$k: ${o.optString("status")}", fontSize = 11.sp)
                        if (tot > 0) LinearProgressIndicator(progress = { done / tot.toFloat() }, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
            s.optJSONArray("errors")?.let { e -> for (i in 0 until e.length()) Text(e.getString(i), color = Accent2, fontSize = 12.sp) }
            if (s.has("error")) Text(s.optString("error"), color = Accent2, fontSize = 12.sp)
        } else if (vm.pc.host.isNotBlank()) Text("Bilgisayardan cevap yok.", color = Accent2)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ run { vm.pc.setup(false) } }) { Text("Eksikleri kur") }
            OutlinedButton({ run { vm.pc.setup(true) } }) { Text("+ Video modelleri") }
        }
        OutlinedButton({ run { vm.pc.startServices() } }) { Text("ComfyUI ve LM Studio'yu başlat") }
        var upMsg by remember { mutableStateOf("") }
        Row(verticalAlignment = Alignment.CenterVertically) {
            val u = st?.optJSONObject("update")
            Text("Sunucu " + (st?.optString("version")?.takeIf { it.isNotBlank() } ?: "?") +
                (u?.optString("latest")?.takeIf { it.isNotBlank() && it != "null" }?.let { " · son sürüm $it" } ?: ""), fontSize = 13.sp, modifier = Modifier.weight(1f))
            OutlinedButton({ upMsg = "Denetleniyor…"; run { upMsg = vm.pc.updateServer() } }) { Text("Sunucuyu güncelle") }
        }
        if (upMsg.isNotBlank()) Text(upMsg, fontSize = 12.sp, color = Accent)
        LlmPicker(vm)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Klip üretiminde bilgisayarı kullan", Modifier.weight(1f)); Switch(usePc, { usePc = it; vm.prefs.usePc = it })
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Sahne videoları (Wan 2.1)")
                Text("Her sahneye ~2 sn hareketli klip; sahne başı 1-3 dk sürer.", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(video, { video = it; vm.prefs.pcVideo = it })
        }
        Text("Güç", fontWeight = FontWeight.Bold)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("lock" to "Kilitle", "sleep" to "Uyku", "restart" to "Yeniden başlat", "shutdown" to "Kapat", "cancel" to "İptal").forEach { (a, l) ->
                AssistChip({ if (a == "restart" || a == "shutdown") confirm = a else run { vm.pc.power(a) } }, { Text(l) })
            }
        }
    }
    confirm?.let { a ->
        AlertDialog(onDismissRequest = { confirm = null }, title = { Text(if (a == "restart") "Bilgisayar yeniden başlatılsın mı?" else "Bilgisayar kapatılsın mı?") },
            text = { Text("5 saniye içinde uygulanır. Açık işler kaydedilmemişse kaybolur.") },
            confirmButton = { TextButton({ run { vm.pc.power(a) }; confirm = null }) { Text("Evet") } },
            dismissButton = { TextButton({ confirm = null }) { Text("Vazgeç") } })
    }
}

@Composable
private fun PcCommand(vm: AppViewModel) {
    val run = runPc(vm)
    var cmd by remember { mutableStateOf("") }
    var out by remember { mutableStateOf("") }
    var sys by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(cmd, { cmd = it }, label = { Text("PowerShell komutu") }, modifier = Modifier.fillMaxWidth(),
            textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(sys, { sys = it }); Text("SYSTEM olarak", Modifier.weight(1f))
            Button({ busy = true; run { try { val r = vm.pc.cmd(cmd, sys); out = "> $cmd\n" + r.optString("out") + r.optString("err") + "\n[çıkış ${r.optInt("code")}]\n\n" + out } finally { busy = false } } },
                enabled = cmd.isNotBlank() && !busy) { Text(if (busy) "Çalışıyor…" else "Çalıştır") }
        }
        SelectionContainer {
            Text(out, fontFamily = FontFamily.Monospace, fontSize = 11.sp,
                modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState()))
        }
    }
}

@Composable
private fun PcFiles(vm: AppViewModel) {
    val run = runPc(vm)
    val ctx = LocalContext.current
    var path by remember { mutableStateOf("") }
    var items by remember { mutableStateOf(listOf<JSONObject>()) }
    var del by remember { mutableStateOf<String?>(null) }
    fun join(a: String, b: String) = if (a.isEmpty()) b else a.trimEnd('\\') + "\\" + b
    fun load(p: String) = run { val r = vm.pc.list(p); path = r.optString("path"); val a = r.getJSONArray("items"); items = (0 until a.length()).map { a.getJSONObject(it) } }
    LaunchedEffect(vm.pc.host) { if (vm.pc.host.isNotBlank()) load("") }
    val upload = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null && path.isNotEmpty()) run {
            val name = ctx.contentResolver.query(uri, null, null, null, null)?.use { c -> val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME); if (c.moveToFirst() && i >= 0) c.getString(i) else null } ?: "dosya"
            val data = withContext(Dispatchers.IO) { ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes() } }
            vm.pc.upload(join(path, name), data); load(path)
        }
    }
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton({ load(if (path.length <= 3) "" else path.trimEnd('\\').substringBeforeLast('\\').let { if (it.endsWith(":")) "$it\\" else it }) }) { Icon(Icons.Filled.ArrowUpward, "Üst klasör") }
            Text(path.ifEmpty { "Sürücüler" }, Modifier.weight(1f), fontSize = 12.sp, maxLines = 2)
            IconButton({ load(path) }) { Icon(Icons.Filled.Refresh, "Yenile") }
            if (path.isNotEmpty()) IconButton({ upload.launch("*/*") }) { Icon(Icons.Filled.Upload, "Yükle") }
        }
        LazyColumn {
            items(items) { o ->
                val name = o.getString("name"); val dir = o.getBoolean("dir")
                Row(Modifier.fillMaxWidth().clickable {
                    if (dir) load(join(path, name)) else run {
                        val data = vm.pc.download(join(path, name))
                        withContext(Dispatchers.IO) { saveDownload(ctx, name, data) }
                        vm.error = "$name telefona indirildi (İndirilenler/SozKlip)."
                    }
                }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (dir) Icons.Filled.Folder else Icons.Outlined.Description, null, tint = if (dir) Accent else MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(name, fontSize = 14.sp, maxLines = 1)
                        if (!dir) Text("%.1f MB".format(o.optLong("size") / 1e6), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (path.isNotEmpty()) IconButton({ del = join(path, name) }) { Icon(Icons.Outlined.Delete, "Sil") }
                }
            }
        }
    }
    del?.let { d ->
        AlertDialog(onDismissRequest = { del = null }, title = { Text("Silinsin mi?") }, text = { Text("$d kalıcı olarak silinecek.") },
            confirmButton = { TextButton({ run { vm.pc.delete(d); load(path) }; del = null }) { Text("Sil") } },
            dismissButton = { TextButton({ del = null }) { Text("Vazgeç") } })
    }
}

private fun saveDownload(ctx: android.content.Context, name: String, data: ByteArray) {
    if (Build.VERSION.SDK_INT >= 29) {
        val cv = ContentValues().apply { put(MediaStore.Downloads.DISPLAY_NAME, name); put(MediaStore.Downloads.RELATIVE_PATH, "Download/SozKlip") }
        val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)!!
        ctx.contentResolver.openOutputStream(uri)!!.use { it.write(data) }
    } else {
        val dir = java.io.File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS), "SozKlip").apply { mkdirs() }
        java.io.File(dir, name).writeBytes(data)
    }
}

@Composable
private fun PcProcs(vm: AppViewModel) {
    val run = runPc(vm)
    var list by remember { mutableStateOf(listOf<JSONObject>()) }
    var filter by remember { mutableStateOf("") }
    var launchPath by remember { mutableStateOf("") }
    fun load() = run { val a = vm.pc.procs(); list = (0 until a.length()).map { a.getJSONObject(it) } }
    LaunchedEffect(vm.pc.host) { if (vm.pc.host.isNotBlank()) load() }
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(launchPath, { launchPath = it }, label = { Text("Program aç (yol ya da ad)") }, singleLine = true, modifier = Modifier.weight(1f))
            IconButton({ run { vm.pc.launch(launchPath); delay(1500); load() } }) { Icon(Icons.Filled.PlayArrow, "Aç") }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(filter, { filter = it }, label = { Text("Ara") }, singleLine = true, modifier = Modifier.weight(1f))
            IconButton({ load() }) { Icon(Icons.Filled.Refresh, "Yenile") }
        }
        LazyColumn {
            items(list.filter { filter.isBlank() || it.getString("name").contains(filter, true) }) { o ->
                Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(o.getString("name"), fontSize = 13.sp)
                        Text("PID ${o.getInt("pid")} · ${o.optString("mem")}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton({ run { vm.pc.kill(o.getInt("pid")); load() } }) { Icon(Icons.Outlined.Close, "Kapat") }
                }
            }
        }
    }
}

@Composable
private fun PcScreenShot(vm: AppViewModel) {
    val run = runPc(vm)
    var img by remember { mutableStateOf<ImageBitmap?>(null) }
    fun load() = run { val b = vm.pc.screen(); img = withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(b, 0, b.size)?.asImageBitmap() } }
    LaunchedEffect(vm.pc.host) { if (vm.pc.host.isNotBlank()) load() }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Button({ load() }) { Icon(Icons.Filled.Refresh, null); Spacer(Modifier.width(6.dp)); Text("Ekranı yenile") }
        Spacer(Modifier.height(10.dp))
        img?.let { Image(it, "Ekran", Modifier.fillMaxWidth()) } ?: Text("Ekran görüntüsü için bilgisayarda bir kullanıcının oturum açmış olması gerekir.", fontSize = 12.sp)
    }
}

@Composable
private fun LlmPicker(vm: AppViewModel) {
    var sel by remember { mutableStateOf(vm.prefs.llmModel) }
    var models by remember { mutableStateOf<List<Pair<String, Boolean>>>(emptyList()) }
    var auto by remember { mutableStateOf("") }
    var open by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    fun load() = scope.launch {
        runCatching { withContext(Dispatchers.IO) { vm.pc.llmModels() } }
            .onSuccess { (m, a) -> models = m; auto = a; err = if (m.isEmpty()) "LM Studio'da model bulunamadı" else null }
            .onFailure { err = "LM Studio'ya ulaşılamadı" }
    }
    LaunchedEffect(vm.pc.host) { if (vm.pc.host.isNotBlank()) load() }
    Column {
        Text("İstem modeli (LM Studio)", fontWeight = FontWeight.Bold)
        Box {
            OutlinedButton({ load(); open = true }, Modifier.fillMaxWidth()) {
                Text(if (sel.isBlank()) "Otomatik" + (if (auto.isNotBlank()) " ($auto)" else "") else sel, Modifier.weight(1f), maxLines = 1)
                Icon(Icons.Filled.ArrowDropDown, null)
            }
            DropdownMenu(open, { open = false }) {
                DropdownMenuItem({ Text("Otomatik: yüklü model, yoksa ilk sohbet modeli") }, { sel = ""; vm.prefs.llmModel = ""; open = false })
                models.forEach { (id, loaded) ->
                    DropdownMenuItem({ Text(id + if (loaded) "  · yüklü" else "") }, { sel = id; vm.prefs.llmModel = id; open = false })
                }
            }
        }
        if (sel.isNotBlank() && models.isNotEmpty() && models.none { it.first == sel })
            Text("Seçili model bilgisayarda yok; otomatik seçilecek.", fontSize = 11.sp, color = MaterialTheme.colorScheme.error)
        err?.let { Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}
