package com.voxera.ai

import android.Manifest
import android.media.MediaPlayer
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.*
import java.io.File

private val names = listOf("Gürültü Engelleme", "Ses Netliği", "Ses İyileştirme", "Arka Plan Gürültüsü",
    "Klavye Sesi Azaltma", "Fare Tıklaması Azaltma", "Fan Sesi Azaltma", "Ses Kazancı", "Bas", "Orta", "Tiz",
    "Sıkıştırma", "De-esser")
private val defaults = floatArrayOf(.5f, .4f, .4f, .4f, .6f, .6f, .5f, .5f, .5f, .5f, .5f, .35f, .3f)

class MainActivity : ComponentActivity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val sp = getSharedPreferences("s", MODE_PRIVATE)
        Rec.params = FloatArray(13) { sp.getFloat("p$it", defaults[it]) }
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xFFE8E8E8), onPrimary = Color.Black,
                background = Color(0xFF0C0C0D), surface = Color(0xFF17171A), secondaryContainer = Color(0xFF2A2A2E))) {
                var tab by remember { mutableStateOf(0) }
                Scaffold(bottomBar = {
                    NavigationBar {
                        listOf("Kayıt" to "●", "Kayıtlar" to "≡", "Ses Ayarları" to "◐").forEachIndexed { i, t ->
                            NavigationBarItem(tab == i, { tab = i }, { Text(t.second, fontSize = 20.sp) }, label = { Text(t.first) })
                        }
                    }
                }) { pad ->
                    Crossfade(tab, Modifier.padding(pad).fillMaxSize(), label = "tab") {
                        when (it) { 0 -> Record(); 1 -> Library(); else -> Settings() }
                    }
                }
            }
        }
    }
}

@Composable
private fun Record() {
    val c = LocalContext.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (it[Manifest.permission.RECORD_AUDIO] == true) RecorderService.start(c)
        else Toast.makeText(c, "Mikrofon izni gerekli", Toast.LENGTH_LONG).show()
    }
    val pulse by rememberInfiniteTransition(label = "p").animateFloat(1f, 1.12f,
        infiniteRepeatable(tween(800), RepeatMode.Reverse), label = "s")
    val live = Rec.active && !Rec.pausedUi
    Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceEvenly) {
        Text("VOXERA AI", fontSize = 22.sp, letterSpacing = 6.sp, color = Color.White)
        Text(if (!Rec.active) "Hazır" else if (Rec.pausedUi) "Duraklatıldı" else "Kaydediliyor", color = Color.Gray)
        val s = Rec.samples / 48000
        Text("%02d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60), fontSize = 48.sp, color = Color.White)
        val levels = Rec.levels
        Canvas(Modifier.fillMaxWidth().height(120.dp)) {
            val step = size.width / levels.size
            levels.forEachIndexed { i, v ->
                val h = 4f + v * size.height * .9f
                drawLine(Color.White.copy(alpha = .3f + .7f * i / levels.size), Offset(i * step, center.y - h / 2),
                    Offset(i * step, center.y + h / 2), step * .5f, StrokeCap.Round)
            }
        }
        LinearProgressIndicator(progress = { levels.last() }, modifier = Modifier.fillMaxWidth())
        if (Rec.clipped) Text("Ses çok yüksek: mikrofonu biraz uzaklaştırın", color = Color.LightGray)
        Rec.error?.let { Text(it, color = Color.LightGray) }
        Box(Modifier.size(132.dp).scale(if (live) pulse else 1f).border(2.dp, Color.Gray, CircleShape)
            .padding(12.dp).clip(if (Rec.active) RoundedCornerShape(24.dp) else CircleShape).background(Color.White)
            .clickable {
                if (Rec.active) RecorderService.stop(c) else {
                    val p = mutableListOf(Manifest.permission.RECORD_AUDIO)
                    if (Build.VERSION.SDK_INT >= 33) p += Manifest.permission.POST_NOTIFICATIONS
                    ask.launch(p.toTypedArray())
                }
            }, contentAlignment = Alignment.Center) {
            Text(if (Rec.active) "BİTİR" else "KAYIT", color = Color.Black, fontSize = 18.sp)
        }
        OutlinedButton({ Rec.pause(!Rec.pausedUi) }, enabled = Rec.active) { Text(if (Rec.pausedUi) "Devam Et" else "Duraklat") }
    }
}

@Composable
private fun Library() {
    val c = LocalContext.current
    var version by remember { mutableStateOf(0) }
    val files = remember(version, Rec.saved, Rec.active) {
        if (Rec.active) emptyList() else dir(c).listFiles { f -> f.extension == "wav" }?.sortedByDescending { it.lastModified() }.orEmpty()
    }
    var playing by remember { mutableStateOf<File?>(null) }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    fun stop() { player?.release(); player = null; playing = null }
    DisposableEffect(Unit) { onDispose { player?.release() } }
    var rename by remember { mutableStateOf<File?>(null) }
    var delete by remember { mutableStateOf<File?>(null) }
    var export by remember { mutableStateOf<File?>(null) }
    var pending by remember { mutableStateOf<Pair<String, Int>?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("audio/mpeg")) { uri ->
        val job = pending
        if (uri != null && job != null) {
            val app = c.applicationContext
            Thread {
                val tmp = File(app.cacheDir, "export.mp3")
                val ok = runCatching {
                    check(Native.mp3(job.first, tmp.path, job.second))
                    app.contentResolver.openOutputStream(uri)!!.use { o -> tmp.inputStream().use { it.copyTo(o) } }
                }.isSuccess
                tmp.delete()
                android.os.Handler(app.mainLooper).post {
                    Toast.makeText(app, if (ok) "MP3 kaydedildi" else "MP3 kaydedilemedi", Toast.LENGTH_LONG).show()
                }
            }.start()
        }
    }
    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (files.isEmpty()) item { Text(if (Rec.active) "Kayıt sürüyor" else "Henüz kayıt yok", color = Color.Gray) }
        items(files, key = { it.path }) { f ->
            var menu by remember { mutableStateOf(false) }
            Card(shape = RoundedCornerShape(18.dp)) {
                Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton({
                        if (playing == f) stop() else {
                            stop()
                            runCatching {
                                player = MediaPlayer().apply { setDataSource(f.path); prepare(); setOnCompletionListener { stop() }; start() }
                                playing = f
                            }
                        }
                    }) { Text(if (playing == f) "■" else "▶", fontSize = 22.sp) }
                    Column(Modifier.weight(1f)) {
                        Text(f.nameWithoutExtension)
                        val s = (f.length() - 44) / 96000
                        Text("%s  •  %02d:%02d".format(java.text.DateFormat.getDateInstance().format(f.lastModified()), s / 60, s % 60),
                            color = Color.Gray, fontSize = 12.sp)
                    }
                    Box {
                        TextButton({ menu = true }) { Text("⋮", fontSize = 22.sp) }
                        DropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem({ Text("Yeniden adlandır") }, { menu = false; stop(); rename = f })
                            DropdownMenuItem({ Text("MP3 olarak kaydet") }, { menu = false; export = f })
                            DropdownMenuItem({ Text("Sil") }, { menu = false; delete = f })
                        }
                    }
                }
            }
        }
    }
    rename?.let { f ->
        var name by remember(f) { mutableStateOf(f.nameWithoutExtension) }
        AlertDialog({ rename = null }, title = { Text("Yeniden adlandır") },
            text = { OutlinedTextField(name, { name = it }, singleLine = true) },
            confirmButton = { TextButton({
                val t = File(f.parentFile, name.replace('/', '_').trim() + ".wav")
                if (name.isNotBlank() && !t.exists() && f.renameTo(t)) { version++; rename = null }
                else Toast.makeText(c, "Bu ad kullanılamıyor", Toast.LENGTH_SHORT).show()
            }) { Text("Kaydet") } })
    }
    delete?.let { f ->
        AlertDialog({ delete = null }, title = { Text("Kayıt silinsin mi?") }, text = { Text(f.nameWithoutExtension) },
            confirmButton = { TextButton({ stop(); f.delete(); version++; delete = null }) { Text("Sil") } },
            dismissButton = { TextButton({ delete = null }) { Text("Vazgeç") } })
    }
    export?.let { f ->
        AlertDialog({ export = null }, title = { Text("MP3 kalitesi") }, text = {
            Column { listOf(128, 192, 256, 320).forEach { k ->
                TextButton({ pending = f.path to k; export = null; save.launch(f.nameWithoutExtension + ".mp3") }) { Text("$k kbps") }
            } }
        }, confirmButton = {})
    }
}

@Composable
private fun Settings() {
    val sp = LocalContext.current.getSharedPreferences("s", 0)
    var values by remember { mutableStateOf(Rec.params.copyOf()) }
    fun set(a: FloatArray) {
        values = a; Rec.params = a
        sp.edit().apply { a.forEachIndexed { i, v -> putFloat("p$i", v) } }.apply()
    }
    LazyColumn(Modifier.fillMaxSize().padding(20.dp)) {
        items(13) { i ->
            val v = values[i]
            val label = if (i in 7..10) "%+d".format(((v - .5f) * 100).toInt()) else "%${(v * 100).toInt()}"
            Row(Modifier.fillMaxWidth()) { Text(names[i], Modifier.weight(1f)); Text(label, color = Color.Gray) }
            Slider(v, { n -> set(values.copyOf().also { it[i] = n }) })
        }
        item { TextButton({ set(defaults.copyOf()) }) { Text("Varsayılana dön") } }
    }
}
