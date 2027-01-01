package com.potatube.app

import android.content.Context
import android.net.Uri
import android.view.LayoutInflater
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil3.compose.AsyncImage
import java.io.File
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sign
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// Tampilan: warna latar clean, latar foto/video, dan slider buramnya

const val MAX_BLUR = 40f

/** Nama, warna mode terang, warna mode gelap (teks tetap terbaca di keduanya). Indeks 0 = bawaan. */
val CleanColors = listOf(
    Triple("Bawaan", Color(0xFFF8FAFD), Color(0xFF131314)),
    Triple("Polos", Color(0xFFFFFFFF), Color(0xFF000000)),
    Triple("Abu", Color(0xFFEFF1F3), Color(0xFF1A1B1D)),
    Triple("Biru", Color(0xFFEAF2FF), Color(0xFF0C1422)),
    Triple("Mint", Color(0xFFE9F7F0), Color(0xFF0B1712)),
    Triple("Rose", Color(0xFFFDEEF2), Color(0xFF1C0F13)),
    Triple("Lavender", Color(0xFFF2EEFD), Color(0xFF141022)),
    Triple("Krem", Color(0xFFFAF6EC), Color(0xFF17140E)),
)

/** Tema dengan warna latar pilihan pengguna. */
@Composable
fun CleanTheme(content: @Composable () -> Unit) {
    val (_, light, night) = CleanColors[Prefs.bgColor.coerceIn(0, CleanColors.lastIndex)]
    val colors = MaterialTheme.colorScheme.copy(background = if (isSystemInDarkTheme()) night else light)
    MaterialTheme(colorScheme = colors, content = content)
}

/** Salin pilihan ke penyimpanan app, agar tetap ada walau file aslinya dihapus. */
suspend fun useWallpaper(ctx: Context, uri: Uri) {
    val video = ctx.contentResolver.getType(uri)?.startsWith("video") == true
    val file = File(ctx.noBackupFilesDir, "latar_${System.currentTimeMillis()}")
    withContext(Dispatchers.IO) {
        runCatching {
            ctx.contentResolver.openInputStream(uri)!!.use { input -> file.outputStream().use { input.copyTo(it) } }
        }.onFailure { file.delete() }.getOrThrow()
    }
    val old = Prefs.bgMedia
    Prefs.bgVideo = video
    Prefs.bgMedia = file.path
    Prefs.save()
    old?.let { File(it).delete() }
}

fun removeWallpaper() {
    Prefs.bgMedia?.let { File(it).delete() }
    Prefs.bgMedia = null
    Prefs.save()
}

/** Latar foto/video di belakang tab; buramnya mengikuti pengaturan (Android 12+). */
@Composable
fun Wallpaper(play: Boolean, modifier: Modifier = Modifier) {
    val file = Prefs.bgMedia?.let { File(it) }?.takeIf { it.exists() } ?: return
    Box(modifier) {
        Box(Modifier.fillMaxSize().blur(Prefs.bgBlur.dp)) {
            if (Prefs.bgVideo) WallpaperVideo(file, play)
            else AsyncImage(Uri.fromFile(file), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
        // Lapisan tipis warna latar agar teks tetap terbaca
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background.copy(alpha = 0.35f)))
    }
}

@Composable
private fun WallpaperVideo(file: File, play: Boolean) {
    val ctx = LocalContext.current
    val exo = remember {
        ExoPlayer.Builder(ctx).build().apply {
            repeatMode = Player.REPEAT_MODE_ALL
            // Latar selalu senyap: trek audio tidak dipakai
            trackSelectionParameters = trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true).build()
        }
    }
    DisposableEffect(Unit) { onDispose { exo.release() } }
    LaunchedEffect(file) {
        exo.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
        exo.prepare()
    }
    LaunchedEffect(play) { exo.playWhenReady = play }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { exo.pause() }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { exo.playWhenReady = play }
    AndroidView(
        factory = {
            val view = LayoutInflater.from(it).inflate(R.layout.shorts_player, null) as PlayerView
            view.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_ZOOM)
            view
        },
        modifier = Modifier.fillMaxSize(),
        onRelease = { it.player = null },
        update = { it.player = exo },
    )
}

/** PillSlider ditambah efek karet ala DynaLock saat ditarik melewati ujung. */
@Composable
fun RubberSlider(value: Float, onChange: (Float) -> Unit, onDone: () -> Unit) {
    var over by remember { mutableFloatStateOf(0f) }
    val spill by animateFloatAsState(over, spring(0.45f, 500f), label = "spill")
    Box(
        Modifier
            .pointerInput(Unit) {
                val limit = 10.dp.toPx()
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val change = awaitPointerEvent(PointerEventPass.Initial).changes.first()
                        val past = change.position.x - change.position.x.coerceIn(0f, size.width.toFloat())
                        over = sign(past) * limit * (1f - exp(-abs(past) / (limit * 2)))
                    } while (change.pressed)
                    over = 0f
                }
            }
            .graphicsLayer {
                transformOrigin = TransformOrigin(if (spill < 0f) 1f else 0f, 0.5f)
                scaleX = 1f + abs(spill) / size.width.coerceAtLeast(1f)
                scaleY = 1f - abs(spill) / 40.dp.toPx()
            },
    ) { PillSlider(value, onChange, onDone) }
}
