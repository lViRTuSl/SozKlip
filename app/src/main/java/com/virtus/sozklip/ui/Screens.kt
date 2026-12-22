package com.virtus.sozklip.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import com.virtus.sozklip.AppViewModel
import com.virtus.sozklip.Screen
import com.virtus.sozklip.data.*

@Composable
fun App(vm: AppViewModel) {
    var settings by remember { mutableStateOf(false) }
    var leave by remember { mutableStateOf<Screen?>(null) }
    // uzun iş sürerken ekran kapanmasın
    val view = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(vm.busy) { view.keepScreenOn = vm.busy; onDispose { view.keepScreenOn = false } }
    vm.goBack = { target -> if (vm.running) leave = target else vm.screen = target }
    Box(Modifier.fillMaxSize().background(BgGradient).systemBarsPadding()) {
        // koyu arka planda yazılar siyah kalmasın
        androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
            when (vm.screen) {
                Screen.HOME -> HomeScreen(vm) { settings = true }
                Screen.SCENES -> ScenesScreen(vm)
                Screen.EXPORT -> ExportScreen(vm)
            }
        }
    }
    BackHandler(vm.screen != Screen.HOME) { vm.goBack(if (vm.screen == Screen.EXPORT) Screen.SCENES else Screen.HOME) }
    leave?.let { target ->
        AlertDialog(onDismissRequest = { leave = null },
            title = { Text("İş sürüyor") },
            text = { Text("Durdurursan şu an üretilen sahne ya da video yarıda kalır. Hazır olan sahneler korunur.") },
            confirmButton = { TextButton({ vm.cancel(); vm.screen = target; leave = null }) { Text("Durdur ve çık") } },
            dismissButton = { TextButton({ leave = null }) { Text("Devam et") } })
    }
    if (settings) SettingsDialog(vm) { settings = false }
    vm.error?.let { msg ->
        AlertDialog(onDismissRequest = { vm.error = null }, confirmButton = { TextButton({ vm.error = null }) { Text("Tamam") } },
            title = { Text("Bir sorun var") }, text = { Text(msg) })
    }
}

@Composable
private fun Section(title: String, icon: androidx.compose.ui.graphics.vector.ImageVector, content: @Composable ColumnScope.() -> Unit) {
    Card(shape = RoundedCornerShape(24.dp), colors = CardDefaults.cardColors(containerColor = Card), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, null, tint = Accent); Spacer(Modifier.width(8.dp))
                Text(title, fontWeight = FontWeight.Bold, fontSize = 17.sp)
            }
            content()
        }
    }
}

@Composable
private fun GradientButton(text: String, enabled: Boolean = true, icon: androidx.compose.ui.graphics.vector.ImageVector? = null, onClick: () -> Unit) {
    Box(
        Modifier.fillMaxWidth().height(58.dp).clip(RoundedCornerShape(29.dp))
            .background(if (enabled) BrandGradient else androidx.compose.ui.graphics.SolidColor(Color(0xFF3A3144)))
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            icon?.let { Icon(it, null, tint = Color.White); Spacer(Modifier.width(8.dp)) }
            Text(text, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(vm: AppViewModel, openSettings: () -> Unit) {
    val pickSong = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { it?.let(vm::pickSong) }
    val pickLyrics = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::loadLyricsFile) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("SözMüZiK KliP AI", fontSize = 28.sp, fontWeight = FontWeight.Black, color = Accent)
                Text("Şarkından yapay zekâ ile klip", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(openSettings) { Icon(Icons.Outlined.Settings, "Ayarlar") }
        }
        if (vm.canResume && !vm.busy) {
            OutlinedButton({ vm.resume() }, Modifier.fillMaxWidth()) {
                Icon(Icons.Filled.History, null); Spacer(Modifier.width(8.dp))
                Text("Son projeye dön: ${vm.songTitle.ifBlank { "klip" }} (${vm.scenes.size} sahne)", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        AiStatusSection(vm, openSettings)
        Section("Şarkı", Icons.Filled.MusicNote) {
            if (vm.songName.isNotEmpty()) {
                Text(vm.songName, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (vm.songDurationMs > 0) Text("Süre ${Lyrics.fmt(vm.songDurationMs)}", color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(vm.songTitle, { vm.songTitle = it }, label = { Text("Klipte görünecek başlık") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            }
            if (vm.busy && vm.stage.isNotEmpty()) LinearProgressIndicator(Modifier.fillMaxWidth())
            OutlinedButton({ pickSong.launch("audio/*") }, Modifier.fillMaxWidth()) {
                Icon(Icons.Filled.LibraryMusic, null); Spacer(Modifier.width(8.dp)); Text(if (vm.songName.isEmpty()) "MP3 seç" else "Değiştir")
            }
        }
        Section("Şarkı sözleri", Icons.Filled.Lyrics) {
            OutlinedTextField(vm.lyricsText, { vm.lyricsText = it }, modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp),
                placeholder = { Text("Sözleri yapıştır. [Nakarat] gibi etiketler otomatik ayıklanır.") })
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton({ pickLyrics.launch(arrayOf("*/*")) }) { Icon(Icons.Outlined.FileOpen, null); Spacer(Modifier.width(6.dp)); Text(".lrc / .txt aç") }
                Spacer(Modifier.weight(1f))
                if (Lyrics.isLrc(vm.lyricsText)) AssistChip({}, { Text("Zamanlı LRC") }, leadingIcon = { Icon(Icons.Filled.Check, null) })
            }
        }
        Section("Görsel stil", Icons.Filled.Palette) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(STYLES) { i, s -> FilterChip(vm.styleIdx == i, { vm.styleIdx = i }, { Text(s.label) }) }
            }
            OutlinedTextField(vm.extraPrompt, { vm.extraPrompt = it }, modifier = Modifier.fillMaxWidth(),
                label = { Text("Ekstra isteğin (isteğe bağlı)") }, placeholder = { Text("Örn. yaylada horon oynayan insanlar, kırmızı elbiseli kadın") })
        }
        Section("Format", Icons.Filled.AspectRatio) {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                Aspect.entries.forEachIndexed { i, a ->
                    SegmentedButton(vm.aspect == a, { vm.aspect = a }, SegmentedButtonDefaults.itemShape(i, Aspect.entries.size)) {
                        Text(when (a) { Aspect.PORTRAIT -> "9:16 Reels"; Aspect.LANDSCAPE -> "16:9 YouTube"; Aspect.SQUARE -> "1:1" })
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Karaoke altyazı", Modifier.weight(1f)); Switch(vm.karaoke, { vm.karaoke = it })
            }
        }
        GradientButton("Klibi hazırla", enabled = vm.songDurationMs > 0 && !vm.busy, icon = Icons.Filled.AutoAwesome) { vm.buildScenes() }
        val est = remember(vm.songDurationMs, vm.quotaTick, vm.busy) { vm.estimate() }
        est?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        if (vm.canResume) Text("Yeni klip hazırlamak son projenin sahnelerini siler (Download klasöründekiler kalır).",
            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(20.dp))
    }
}

@Composable
fun ScenesScreen(vm: AppViewModel) {
    var photoFor by remember { mutableStateOf<Int?>(null) }
    var editing by remember { mutableStateOf<Scene?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
        val id = photoFor; if (uri != null && id != null) vm.setPhoto(id, uri); photoFor = null
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ vm.goBack(Screen.HOME) }) { Icon(Icons.Filled.ArrowBack, "Geri") }
            Column(Modifier.weight(1f)) {
                Text("Sahneler (${vm.scenes.size})", fontWeight = FontWeight.Bold, fontSize = 20.sp)
                if (vm.engineInfo.isNotEmpty()) Text(vm.engineInfo, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
                vm.notice?.let { Text("ℹ $it", fontSize = 12.sp, color = MaterialTheme.colorScheme.tertiary, maxLines = 3) }
            }
            if (vm.busy) TextButton({ vm.goBack(Screen.SCENES) }) { Text("Durdur") }
        }
        if (!vm.busy && vm.scenes.any { it.status == SceneStatus.FAILED }) {
            OutlinedButton({ vm.retryFailed() }, Modifier.fillMaxWidth().padding(horizontal = 18.dp)) {
                Icon(Icons.Filled.Refresh, null); Spacer(Modifier.width(8.dp)); Text("Başarısız sahneleri yeniden dene")
            }
        }
        AnimatedVisibility(vm.busy) {
            Column(Modifier.padding(horizontal = 18.dp)) {
                Text(vm.stage, fontSize = 13.sp, color = Accent)
                LinearProgressIndicator(progress = { vm.progress }, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp))
            }
        }
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(vm.scenes, key = { it.id }) { s ->
                SceneCard(vm.aspect, s,
                    onRegen = { vm.regenerate(s.id) },
                    onPhoto = { photoFor = s.id; picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                    onEdit = { editing = s },
                    onDelete = { vm.deleteScene(s.id) })
            }
        }
        Box(Modifier.padding(16.dp)) {
            val ready = vm.scenes.isNotEmpty() && vm.scenes.all { it.imagePath != null }
            GradientButton(if (ready) "Videoyu oluştur" else "Görseller hazırlanıyor…", enabled = ready && !vm.busy, icon = Icons.Filled.Movie) { vm.render() }
        }
    }
    editing?.let { s ->
        var text by remember(s.id) { mutableStateOf(s.prompt) }
        AlertDialog(onDismissRequest = { editing = null },
            title = { Text("Sahne ${s.id + 1} istemi") },
            text = { OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth().heightIn(min = 160.dp)) },
            confirmButton = { TextButton({ vm.editPrompt(s.id, text); editing = null }) { Text("Yeniden üret") } },
            dismissButton = { TextButton({ editing = null }) { Text("Vazgeç") } })
    }
}

@Composable
private fun SceneCard(aspect: Aspect, s: Scene, onRegen: () -> Unit, onPhoto: () -> Unit, onEdit: () -> Unit, onDelete: () -> Unit) {
    Card(shape = RoundedCornerShape(20.dp), colors = CardDefaults.cardColors(containerColor = Card)) {
        Row(Modifier.padding(10.dp)) {
            val ratio = aspect.w / aspect.h.toFloat()
            Box(Modifier.width(if (ratio < 1) 96.dp else 150.dp).aspectRatio(ratio).clip(RoundedCornerShape(14.dp)).background(Color(0xFF241B30)),
                contentAlignment = Alignment.Center) {
                if (s.imagePath != null) AsyncImage(s.imagePath, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                when (s.status) {
                    SceneStatus.WORKING, SceneStatus.PENDING -> CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp)
                    SceneStatus.FAILED -> Icon(Icons.Filled.ErrorOutline, null, tint = Accent2)
                    else -> {}
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("${s.id + 1}  ·  ${Lyrics.fmt(s.startMs)}–${Lyrics.fmt(s.endMs)}" + if (s.source.isNotEmpty()) "  ·  ${s.source}" else "",
                    fontSize = 12.sp, color = Accent)
                Text(s.lyrics.ifEmpty { if (s.id == 0) "♪ giriş" else "♪ müzik arası" }, fontStyle = FontStyle.Italic, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(s.prompt, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.clickable(onClick = onEdit))
                s.error?.let { Text(it, fontSize = 11.sp, color = Accent2, maxLines = 1) }
                Row {
                    IconButton(onRegen) { Icon(Icons.Filled.Refresh, "Yeniden üret") }
                    IconButton(onPhoto) { Icon(Icons.Outlined.AddPhotoAlternate, "Fotoğraf koy") }
                    IconButton(onEdit) { Icon(Icons.Outlined.Edit, "İstemi düzenle") }
                    IconButton(onDelete) { Icon(Icons.Outlined.Delete, "Sahneyi sil") }
                }
            }
        }
    }
}

@Composable
fun ExportScreen(vm: AppViewModel) {
    val ctx = LocalContext.current
    val clip = LocalClipboardManager.current
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ vm.goBack(Screen.SCENES) }) { Icon(Icons.Filled.ArrowBack, "Geri") }
            Text("Klip", fontWeight = FontWeight.Bold, fontSize = 20.sp)
        }
        val uri = vm.outputUri
        if (uri == null) {
            Spacer(Modifier.height(60.dp))
            Box(contentAlignment = Alignment.Center) {
                CircularProgressIndicator(progress = { vm.progress }, modifier = Modifier.size(160.dp), strokeWidth = 10.dp)
                Text("%${(vm.progress * 100).toInt()}", fontSize = 30.sp, fontWeight = FontWeight.Black)
            }
            Text(vm.stage)
            Text("Video telefonunun donanım kodlayıcısıyla hazırlanıyor.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            val player = remember(uri) { ExoPlayer.Builder(ctx).build().apply { setMediaItem(MediaItem.fromUri(uri)); prepare() } }
            DisposableEffect(player) { onDispose { player.release() } }
            AndroidView({ PlayerView(it).apply { this.player = player } },
                Modifier.fillMaxWidth().aspectRatio(vm.aspect.w / vm.aspect.h.toFloat()).clip(RoundedCornerShape(20.dp)))
            Text("Galeride Movies/SozMuzikKlipAI klasörüne kaydedildi.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            GradientButton("Paylaş", icon = Icons.Filled.Share) { vm.shareIntent()?.let(ctx::startActivity) }
            vm.social?.let { s ->
                Section("Paylaşım metni", Icons.Filled.Tag) {
                    Text(s, fontSize = 14.sp)
                    TextButton({ clip.setText(AnnotatedString(s)) }) { Icon(Icons.Outlined.ContentCopy, null); Spacer(Modifier.width(6.dp)); Text("Kopyala") }
                }
            }
        }
    }
}

@Composable
fun SettingsDialog(vm: AppViewModel, onClose: () -> Unit) {
    AlertDialog(onDismissRequest = onClose, title = { Text("Yapay zekâ servisleri") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Etkin olanlar yukarıdan aşağı sırayla denenir; biri çalışmazsa sıradakine geçilir. Ücretsiz olanlar varsayılan olarak açık.",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                com.virtus.sozklip.data.Kind.values().forEach { kind ->
                    Text(kind.title, fontWeight = FontWeight.Bold, fontSize = 16.sp, color = Accent)
                    com.virtus.sozklip.data.Providers.all.filter { it.kind == kind }.forEach { ProviderCard(vm, it) }
                }
            }
        },
        confirmButton = { TextButton(onClose) { Text("Tamam") } })
}

@Composable
private fun ProviderCard(vm: AppViewModel, pr: com.virtus.sozklip.data.Provider) {
    val prefs = vm.prefs
    var on by remember { mutableStateOf(prefs.on(pr)) }
    var key by remember { mutableStateOf(prefs.key(pr)) }
    var extra by remember { mutableStateOf(prefs.extra(pr)) }
    var model by remember { mutableStateOf(prefs.model(pr)) }
    var open by remember { mutableStateOf(false) }
    val ready = on && (!pr.needsKey || key.isNotBlank()) && (pr.extraLabel == null || extra.isNotBlank())
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f))) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).clickable { open = !open }) {
                    Text(pr.name, fontWeight = FontWeight.SemiBold)
                    Text(pr.price + when { !on -> " · kapalı"; ready -> " · hazır"; else -> " · anahtar gerekli" }, fontSize = 12.sp,
                        color = if (ready) Accent else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(on, { on = it; prefs.setOn(pr, it); if (it) open = true })
            }
            if (open || (on && !ready)) {
                if (pr.keyFrom == null) {
                    SecretField(if (pr.needsKey) "API anahtarı" else "API anahtarı (isteğe bağlı)", prefs.key(pr), secret = true) { key = it; prefs.setKey(pr, it) }
                } else Text("Anahtarı ${com.virtus.sozklip.data.Providers.byId(pr.keyFrom).name} alanından kullanır.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                pr.extraLabel?.let { l -> SecretField(l, prefs.extra(pr), secret = false) { extra = it; prefs.setExtra(pr, it) } }
                OutlinedTextField(model, { model = it; prefs.setModel(pr, it.ifBlank { pr.defModel }) }, label = { Text("Model") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                KeyHelp(pr.url, "Anahtar sayfasını aç", pr.steps)
            }
        }
    }
}

/** Anahtar alanı: Yapıştır, Göster/Gizle ve Kaydet düğmeleri; kaydedilince "Kaydedildi" görünür. */
@Composable
private fun SecretField(label: String, saved: String, secret: Boolean, onSave: (String) -> Unit) {
    var text by remember { mutableStateOf(saved) }
    var stored by remember { mutableStateOf(saved) }
    var show by remember { mutableStateOf(!secret) }
    val clip = LocalClipboardManager.current
    val dirty = text.trim() != stored
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedTextField(text, { text = it }, label = { Text(label) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
            supportingText = {
                Text(when { dirty -> "Kaydedilmedi"; stored.isNotBlank() -> "Kaydedildi ✓"; else -> "Boş" },
                    color = if (dirty) Accent2 else MaterialTheme.colorScheme.onSurfaceVariant)
            })
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton({ clip.getText()?.text?.trim()?.let { text = it } }, contentPadding = PaddingValues(horizontal = 10.dp)) {
                Icon(Icons.Outlined.ContentPaste, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("Yapıştır")
            }
            if (secret) OutlinedButton({ show = !show }, contentPadding = PaddingValues(horizontal = 10.dp)) {
                Icon(if (show) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility, null, Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp)); Text(if (show) "Gizle" else "Göster")
            }
            Button({ val v = text.trim(); onSave(v); stored = v; text = v }, enabled = dirty, contentPadding = PaddingValues(horizontal = 14.dp)) {
                Icon(Icons.Filled.Save, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("Kaydet")
            }
        }
    }
}

@Composable
fun KeyHelp(url: String, label: String, steps: String) {
    val uri = androidx.compose.ui.platform.LocalUriHandler.current
    Column {
        OutlinedButton({ runCatching { uri.openUri(url) } }) { Text(label) }
        Text(steps, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Ana ekran: anahtarı girilmiş servisler, kalan hak / bugünkü kullanım ve aç/kapa. */
@Composable
private fun AiStatusSection(vm: AppViewModel, openSettings: () -> Unit) {
    val prefs = vm.prefs
    val tick = vm.quotaTick
    LaunchedEffect(Unit) { vm.checkQuotas() }
    val list = remember(tick) { com.virtus.sozklip.data.Providers.all.filter { !it.needsKey || prefs.key(it).isNotBlank() } }
    Section("Yapay zekâ servisleri", Icons.Filled.AutoAwesome) {
        if (list.isEmpty()) Text("Anahtar girilmiş servis yok. Ayarlar'dan ekle.", fontSize = 13.sp)
        list.forEach { pr ->
            key(pr.id, tick) {
                var on by remember { mutableStateOf(prefs.on(pr)) }
                val used = prefs.usedToday(pr)
                val parts = mutableListOf<String>()
                if (prefs.exhausted(pr)) parts += "kota bitti, " + java.text.SimpleDateFormat("HH:mm", java.util.Locale("tr")).format(java.util.Date(prefs.exhaustedUntil(pr))) + "'de yenilenir; sıradaki kullanılıyor"
                prefs.remote(pr).takeIf { it.isNotBlank() }?.let { parts += it }
                parts += when (pr.id) {
                    "cloudflare" -> "bugün $used görsel · tahmini kalan ~${(170 - used).coerceAtLeast(0)}"
                    else -> "bugün $used istek (uygulama sayacı)"
                }
                prefs.lastError(pr).takeIf { it.isNotBlank() && !prefs.exhausted(pr) }?.let { parts += "son hata: $it" }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("${pr.name} · ${pr.kind.title.substringBefore(' ')}", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                        Text(parts.joinToString(" · "), fontSize = 12.sp,
                            color = if (prefs.exhausted(pr)) Accent2 else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(on, { on = it; vm.toggle(pr, it) })
                }
            }
        }
        Row {
            TextButton({ vm.checkQuotas() }) { Text("Kotaları yenile") }
            TextButton(openSettings) { Text("Servisleri düzenle") }
        }
    }
}
