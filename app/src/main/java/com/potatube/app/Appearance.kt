package com.potatube.app

import android.net.Uri
import android.os.Build
import android.view.LayoutInflater
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil3.compose.AsyncImage
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Warna latar bersih (nama, terang, gelap): teks tetap terbaca di kedua mode
private val wallColors = listOf(
    Triple("Bawaan", Color(0xFFF8FAFD), Color(0xFF131314)),
    Triple("Murni", Color.White, Color.Black),
    Triple("Krem", Color(0xFFFAF6EE), Color(0xFF1A1712)),
    Triple("Mint", Color(0xFFEEF8F2), Color(0xFF0F1914)),
    Triple("Langit", Color(0xFFEBF3FF), Color(0xFF0E1524)),
    Triple("Lavender", Color(0xFFF3EFFF), Color(0xFF171229)),
    Triple("Sakura", Color(0xFFFFF0F4), Color(0xFF1F1216)),
)

@Composable
fun wallColor(): Color {
    val (_, light, dark) = wallColors.getOrElse(Prefs.wallColor) { wallColors[0] }
    return if (isSystemInDarkTheme()) dark else light
}

/** Latar foto/video di belakang tab. Video hanya berjalan saat [active]. */
@Composable
fun Wallpaper(active: Boolean) {
    val name = Prefs.wallFile
    if (name.isEmpty()) return
    val file = File(LocalContext.current.filesDir, name)
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier.fillMaxSize().graphicsLayer {
                if (Build.VERSION.SDK_INT >= 31) {
                    val r = Prefs.wallBlur * 40.dp.toPx()
                    renderEffect = if (r >= 1f) BlurEffect(r, r, TileMode.Clamp) else null
                }
            },
        ) {
            if (Prefs.wallVideo) key(name) { WallVideo(file, active) }
            else AsyncImage(file, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
        // Tirai tipis agar teks tetap terbaca
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background.copy(alpha = 0.4f)))
    }
}

@Composable
private fun WallVideo(file: File, active: Boolean) {
    val ctx = LocalContext.current
    val exo = remember {
        ExoPlayer.Builder(ctx).build().apply {
            volume = 0f
            repeatMode = Player.REPEAT_MODE_ALL
            setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
            prepare()
        }
    }
    DisposableEffect(Unit) { onDispose { exo.release() } }
    LaunchedEffect(active) { exo.playWhenReady = active }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { exo.pause() }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { exo.playWhenReady = active }
    AndroidView(
        factory = {
            val view = LayoutInflater.from(it).inflate(R.layout.shorts_player, null) as PlayerView
            view.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_ZOOM)
            view.player = exo
            view
        },
        modifier = Modifier.fillMaxSize(),
        onRelease = { it.player = null },
    )
}

/** Isi grup "Tampilan" di Pengaturan. */
@Composable
fun AppearanceOptions() {
    val act = LocalContext.current as? MainActivity
    val pick = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
        if (uri != null && act != null) saveWallpaper(act, uri)
    }
    val isDark = isSystemInDarkTheme()
    Text("Warna latar")
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        wallColors.forEachIndexed { i, (name, light, dark) ->
            Glass({ Prefs.wallColor = i; Prefs.save() }, active = Prefs.wallColor == i) {
                Box(Modifier.size(16.dp).clip(CircleShape).background(if (isDark) dark else light).border(1.dp, Color.Gray, CircleShape))
                Text(name)
            }
        }
    }
    Text("Latar foto/video")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Glass({ pick.launch(PickVisualMediaRequest(PickVisualMedia.ImageAndVideo)) }) { Text("Pilih media") }
        if (act != null && Prefs.wallFile.isNotEmpty()) {
            Glass({ Prefs.wallFile = ""; Prefs.save(); dropWallpapers(act.filesDir, "") }) { Text("Hapus media") }
        }
    }
    Text("Efek buram latar: ${(Prefs.wallBlur * 100).toInt()}%")
    PillSlider(Prefs.wallBlur, { Prefs.wallBlur = it }) { Prefs.save() }
    if (Build.VERSION.SDK_INT < 31) Text("Efek buram butuh Android 12 ke atas.", fontSize = 12.sp)
    else if (Prefs.wallFile.isEmpty()) Text("Efek buram terlihat setelah media latar dipilih.", fontSize = 12.sp)
}

// Disalin ke penyimpanan app karena izin URI dari pemilih media hanya sementara
private fun saveWallpaper(act: MainActivity, uri: Uri) {
    act.lifecycleScope.launch {
        val video = act.contentResolver.getType(uri)?.startsWith("video") == true
        val name = "wall_${System.currentTimeMillis()}"
        val copy = File(act.filesDir, name)
        val ok = withContext(Dispatchers.IO) {
            runCatching {
                act.contentResolver.openInputStream(uri)!!.use { input -> copy.outputStream().use { input.copyTo(it) } }
            }.isSuccess
        }
        if (!ok) {
            copy.delete()
            toast(act, "Gagal memuat media")
            return@launch
        }
        Prefs.wallVideo = video
        Prefs.wallFile = name
        Prefs.save()
        dropWallpapers(act.filesDir, name)
    }
}

private fun dropWallpapers(dir: File, keep: String) {
    dir.listFiles()?.forEach { if (it.name.startsWith("wall_") && it.name != keep) it.delete() }
}
