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
    Box(Modifier.fillMaxSize().background(BgGradient).systemBarsPadding()) {
        // koyu arka planda yazılar siyah kalmasın
        androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
            when (vm.screen) {
                Screen.HOME -> HomeScreen(vm) { settings = true }
                Screen.SCENES -> ScenesScreen(vm)
                Screen.EXPORT -> ExportScreen(vm)
                Screen.PC -> PcScreen(vm)
                Screen.JOBS -> JobsScreen(vm)
            }
        }
    }
    BackHandler(vm.screen != Screen.HOME) {
        if (vm.busy) vm.cancel()
        vm.screen = if (vm.screen == Screen.EXPORT) Screen.SCENES else Screen.HOME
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
                Text("SözKlip", fontSize = 34.sp, fontWeight = FontWeight.Black, color = Accent)
                Text("Şarkından yapay zekâ ile klip", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton({ vm.screen = Screen.JOBS }) { Icon(Icons.Outlined.List, "İşler") }
            IconButton({ vm.screen = Screen.PC }) { Icon(Icons.Outlined.Computer, "Bilgisayar") }
            IconButton(openSettings) { Icon(Icons.Outlined.Settings, "Ayarlar") }
        }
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
        Text("Gemini Nano cihazda, Gemini API anahtarın varsa bulutta çalışır. Görseller ücretsizdir.",
            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
            IconButton({ vm.cancel(); vm.screen = Screen.HOME }) { Icon(Icons.Filled.ArrowBack, "Geri") }
            Column(Modifier.weight(1f)) {
                Text("Sahneler (${vm.scenes.size})", fontWeight = FontWeight.Bold, fontSize = 20.sp)
                if (vm.engineInfo.isNotEmpty()) Text(vm.engineInfo, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
            }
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
            IconButton({ vm.cancel(); vm.screen = Screen.SCENES }) { Icon(Icons.Filled.ArrowBack, "Geri") }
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
            Text("Galeride Movies/SozKlip klasörüne kaydedildi.", color = MaterialTheme.colorScheme.onSurfaceVariant)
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
    var key by remember { mutableStateOf(vm.prefs.apiKey) }
    var tm by remember { mutableStateOf(vm.prefs.textModel) }
    var im by remember { mutableStateOf(vm.prefs.imageModel) }
    var nano by remember { mutableStateOf(vm.prefs.preferNano) }
    var cfA by remember { mutableStateOf(vm.prefs.cfAccount) }
    var cfT by remember { mutableStateOf(vm.prefs.cfToken) }
    var pk by remember { mutableStateOf(vm.prefs.pollKey) }
    var gk by remember { mutableStateOf(vm.prefs.groqKey) }
    var loc by remember { mutableStateOf(vm.prefs.localImages) }
    AlertDialog(onDismissRequest = onClose, title = { Text("Ayarlar") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(key, { key = it }, label = { Text("Gemini API anahtarı (isteğe bağlı)") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                KeyHelp("https://aistudio.google.com/apikey", "Gemini anahtarı al",
                    "1. Google hesabınla aç.\n2. \"Create API key\"e bas.\n3. Anahtarı kopyalayıp yukarıdaki alana yapıştır.\nÜcretsizdir; sözleri şarkıya zamanlar ve sahneleri yazar.")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Önce cihazdaki Gemini Nano")
                        Text(vm.nanoStatus, fontSize = 12.sp, color = Accent)
                    }
                    Switch(nano, { nano = it })
                }
                TextButton({ vm.checkNano() }) { Text("Nano'yu kontrol et / indir") }
                OutlinedTextField(tm, { tm = it }, label = { Text("Metin modeli") }, singleLine = true)
                OutlinedTextField(gk, { gk = it }, label = { Text("Groq API anahtarı (yedek, isteğe bağlı)") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation())
                KeyHelp("https://console.groq.com/keys", "Groq anahtarı al",
                    "1. Ücretsiz Groq hesabı aç ya da giriş yap.\n2. \"Create API Key\"e bas, bir ad ver.\n3. Anahtar bir kez gösterilir: kopyalayıp yukarıya yapıştır.\nGemini çalışmazsa sahneleri Groq yazar.")
                OutlinedTextField(im, { im = it }, label = { Text("Görsel modeli (Nano Banana)") }, singleLine = true)
                Text("Bu telefonda üret (internetsiz)", fontWeight = FontWeight.Bold)
                Text("SD-Turbo modeli telefona bir kez indirilir; görseller tamamen cihazda üretilir (512 px, sahne başı ~20-60 sn).",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(vm.localStatusText(), fontSize = 12.sp, color = Accent)
                if (vm.localProgress >= 0f) LinearProgressIndicator(progress = { vm.localProgress }, modifier = Modifier.fillMaxWidth())
                Row {
                    TextButton({ vm.downloadModel() }) { Text(if (vm.localProgress >= 0f) "Durdur" else if (vm.localGen.ready) "Yeniden indir" else "Modeli indir") }
                    if (vm.localGen.ready && vm.localProgress < 0f) TextButton({ vm.deleteModel(); loc = false }) { Text("Sil") }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Görselleri bu telefonda üret", Modifier.weight(1f))
                    Switch(loc, { loc = it }, enabled = vm.localGen.ready)
                }
                Text("Ücretsiz görsel servisleri (sırayla denenir)", fontWeight = FontWeight.Bold)
                Text("Cloudflare (önerilen): günde yaklaşık 170 ücretsiz görsel, kart gerekmez.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(cfA, { cfA = it }, label = { Text("Cloudflare Account ID") }, singleLine = true)
                OutlinedTextField(cfT, { cfT = it }, label = { Text("Cloudflare API Token") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation())
                KeyHelp("https://dash.cloudflare.com/sign-up/workers-and-pages", "Cloudflare hesabı ve anahtar",
                    "1. Ücretsiz Cloudflare hesabı aç ya da giriş yap.\n2. Sol menüde AI > Workers AI'yi aç.\n3. \"Use REST API\"ye bas.\n4. \"Account ID\" değerini kopyalayıp Account ID alanına yapıştır.\n5. \"Create a Workers AI API Token\" > \"Create API Token\" > \"Copy API Token\"; bunu Token alanına yapıştır.")
                KeyHelp("https://enter.pollinations.ai", "Pollinations anahtarı al",
                    "İsteğe bağlı: anahtarsız da çalışır (15 sn'de bir görsel). Anahtar için sayfada giriş yapıp anahtar oluştur ve aşağıya yapıştır; görseller daha hızlı gelir.")
                OutlinedTextField(pk, { pk = it }, label = { Text("Pollinations anahtarı") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation())
            }
        },
        confirmButton = { TextButton({ vm.prefs.apiKey = key; vm.prefs.textModel = tm; vm.prefs.imageModel = im; vm.prefs.preferNano = nano; vm.prefs.cfAccount = cfA; vm.prefs.cfToken = cfT; vm.prefs.pollKey = pk; vm.prefs.groqKey = gk; vm.prefs.localImages = loc && vm.localGen.ready; onClose() }) { Text("Kaydet") } },
        dismissButton = { TextButton(onClose) { Text("Kapat") } })
}

@Composable
fun KeyHelp(url: String, label: String, steps: String) {
    val uri = androidx.compose.ui.platform.LocalUriHandler.current
    Column {
        OutlinedButton({ runCatching { uri.openUri(url) } }) { Text(label) }
        Text(steps, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
