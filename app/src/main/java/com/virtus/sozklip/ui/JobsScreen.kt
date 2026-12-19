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
    sel?.let { j ->
        val id = j.getString("id"); val st = j.optString("status")
        var busy by remember(id) { mutableStateOf(false) }
        var saved by remember(id) { mutableStateOf<Uri?>(null) }
        fun act(a: String) = scope.launch { runCatching { vm.pc.jobAction(id, a) }.onFailure { vm.error = it.message }; sel = null }
        AlertDialog(onDismissRequest = { sel = null },
            title = { Text(j.optString("title").ifBlank { "Klip" }) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Durum: ${statusText(st)} · ${j.optString("step")}")
                    if (j.optString("engine").let { it.isNotBlank() && it != "null" }) Text("Metin: ${j.optString("engine")}", fontSize = 12.sp)
                    if (st == "done" && j.has("size")) Text("Boyut: %.1f MB".format(j.optLong("size") / 1e6), fontSize = 12.sp)
                    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    saved?.let { u ->
                        Row {
                            TextButton({ ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(u, "video/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }) { Text("Aç") }
                            TextButton({ ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("video/mp4").putExtra(Intent.EXTRA_STREAM, u).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Paylaş")) }) { Text("Paylaş") }
                        }
                    }
                    Row {
                        if (st in listOf("queued", "running")) TextButton({ act("cancel") }) { Text("İptal et") }
                        if (st in listOf("error", "cancelled")) TextButton({ act("retry") }) { Text("Yeniden dene") }
                        if (st !in listOf("running")) TextButton({ act("delete") }) { Text("Sil") }
                    }
                }
            },
            confirmButton = {
                if (st == "done" && saved == null) TextButton({
                    busy = true
                    scope.launch {
                        try {
                            val f = File(ctx.cacheDir, "pc_$id.mp4")
                            vm.pc.downloadTo("/jobs/$id/file?name=final.mp4", f)
                            saved = withContext(Dispatchers.IO) { Gallery.saveVideo(ctx, f, j.optString("title")).also { f.delete() } }
                        } catch (e: Exception) { vm.error = e.message } finally { busy = false }
                    }
                }, enabled = !busy) { Text("Telefona indir") }
            },
            dismissButton = { TextButton({ sel = null }) { Text("Kapat") } })
    }
}
