package com.virtus.sozklip.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.virtus.sozklip.AppViewModel
import com.virtus.sozklip.Screen
import com.virtus.sozklip.data.Gallery
import com.virtus.sozklip.pc.JobService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

private fun statusText(s: String) = when (s) {
    "queued" -> "Sırada"; "running" -> "Çalışıyor"; "done" -> "Hazır"; "error" -> "Hata"; "cancelled" -> "İptal"; else -> s
}

@Composable
fun JobsScreen(vm: AppViewModel) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var jobs by remember { mutableStateOf(listOf<JSONObject>()) }
    var sel by remember { mutableStateOf<JSONObject?>(null) }
    var note by remember { mutableStateOf("") }
    LaunchedEffect(vm.pc.host) {
        while (true) {
            try {
                val a = vm.pc.jobs(); jobs = (0 until a.length()).map { a.getJSONObject(it) }; note = ""
                if (jobs.any { it.optString("status") in listOf("queued", "running") }) JobService.start(ctx)
            } catch (e: Exception) { note = "Bilgisayara ulaşılamıyor: ${e.message}" }
            delay(3000)
        }
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ vm.screen = Screen.HOME }) { Icon(Icons.Filled.ArrowBack, "Geri") }
            Column {
                Text("İşler", fontWeight = FontWeight.Bold, fontSize = 20.sp)
                Text("Bilgisayarda çalışır; uygulamayı kapatabilirsin, bitince bildirim gelir.", fontSize = 11.sp, color = Accent)
            }
        }
        if (note.isNotEmpty()) Text(note, color = Accent2, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp))
        if (jobs.isEmpty() && note.isEmpty()) Text("Henüz iş yok.", Modifier.padding(16.dp))
        LazyColumn(contentPadding = PaddingValues(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(jobs, key = { it.getString("id") }) { j ->
                Card(shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(containerColor = Card), modifier = Modifier.fillMaxWidth().clickable { sel = j }) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(j.optString("title").ifBlank { "Klip" }, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                            Text(statusText(j.optString("status")), color = when (j.optString("status")) { "done" -> Accent; "error" -> Accent2; else -> MaterialTheme.colorScheme.onSurfaceVariant }, fontSize = 12.sp)
                        }
                        Text(j.optString("step"), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (j.optString("status") in listOf("queued", "running"))
                            LinearProgressIndicator(progress = { j.optDouble("progress", 0.0).toFloat() }, modifier = Modifier.fillMaxWidth())
                        if (j.optString("error").let { it.isNotBlank() && it != "null" }) Text(j.optString("error"), fontSize = 11.sp, color = Accent2, maxLines = 3)
                    }
                }
            }
        }
    }
    sel?.let { j -> JobDetail(vm, j.getString("id")) { sel = null } }
}

@Composable
private fun JobDetail(vm: AppViewModel, id: String, close: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var j by remember { mutableStateOf<JSONObject?>(null) }
    var busy by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf<Uri?>(null) }
    androidx.activity.compose.BackHandler(onBack = close)
    LaunchedEffect(id) { while (true) { runCatching { j = vm.pc.job(id) }; delay(2000) } }
    fun act(a: String, back: Boolean = false) = scope.launch { runCatching { vm.pc.jobAction(id, a) }.onFailure { vm.error = it.message }; if (back) close() }
    androidx.compose.ui.window.Dialog(onDismissRequest = close, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            val o = j
            Column(Modifier.padding(18.dp).verticalScrollCompat(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(close) { Icon(Icons.Filled.ArrowBack, "Geri") }
                    Text(o?.optString("title")?.ifBlank { "Klip" } ?: "Klip", fontWeight = FontWeight.Bold, fontSize = 20.sp, modifier = Modifier.weight(1f))
                    if (o != null) Text(statusText(o.optString("status")), color = if (o.optString("status") == "error") Accent2 else Accent)
                }
                if (o == null) { LinearProgressIndicator(Modifier.fillMaxWidth()); return@Column }
                val st = o.optString("status"); val cur = o.optInt("cur", 0); val total = o.optInt("total", 0)
                Text(o.optString("step"), fontSize = 16.sp)
                if (st == "queued" || st == "running") LinearProgressIndicator(progress = { o.optDouble("progress", 0.0).toFloat() }, modifier = Modifier.fillMaxWidth())
                if (total > 0 && st != "done") Text("$cur / $total hazır · ${total - cur} kaldı", color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (o.has("last_image")) {
                    coil.compose.AsyncImage("http://${vm.pc.host}:8765/jobs/$id/file?name=scene_${o.optInt("last_image")}.png&thumb=1", "Son görsel",
                        modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp).clip(RoundedCornerShape(16.dp)))
                    Text("Son üretilen görsel (sahne ${o.optInt("last_image") + 1})", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                val err = o.optString("error").takeIf { it.isNotBlank() && it != "null" }
                if (err != null) Card(colors = CardDefaults.cardColors(containerColor = Card)) { Text(err, Modifier.padding(12.dp), color = Accent2) }
                if (o.optString("engine").let { it.isNotBlank() && it != "null" }) Text("İstemler: ${o.optString("engine")}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (o.optString("device").let { it.isNotBlank() && it != "null" }) Text("Ekran kartı: ${o.optString("device")} · ${if (o.optString("profile") == "flux") "FLUX" else "SDXL Turbo"}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (o.optString("note").let { it.isNotBlank() && it != "null" }) Text(o.optString("note"), fontSize = 12.sp, color = Accent)
                if (st == "done") {
                    if (saved == null) Button({
                        busy = true
                        scope.launch {
                            try {
                                val f = File(ctx.cacheDir, "pc_$id.mp4")
                                vm.pc.downloadTo("/jobs/$id/file?name=final.mp4", f)
                                saved = withContext(Dispatchers.IO) { Gallery.saveVideo(ctx, f, o.optString("title")).also { f.delete() } }
                            } catch (e: Exception) { vm.error = e.message } finally { busy = false }
                        }
                    }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text(if (busy) "İndiriliyor…" else "Telefona indir (%.0f MB)".format(o.optLong("size") / 1e6)) }
                    saved?.let { u ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button({ ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(u, "video/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }) { Text("Aç") }
                            OutlinedButton({ ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("video/mp4").putExtra(Intent.EXTRA_STREAM, u).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Paylaş")) }) { Text("Paylaş") }
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (st == "error" || st == "cancelled") Button({ act("retry") }) { Text("Yeniden dene") }
                    if (st == "queued" || st == "running") OutlinedButton({ act("cancel") }) { Text("İptal et") }
                    if (st != "running") OutlinedButton({ act("delete", back = true) }) { Text("Sil") }
                }
                if (st == "error") Text("Yeniden dene, hazır olan sahneleri baştan yapmaz; kaldığı yerden devam eder.", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun Modifier.verticalScrollCompat() = this.verticalScroll(androidx.compose.foundation.rememberScrollState())
