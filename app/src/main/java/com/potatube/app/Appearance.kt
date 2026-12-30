package com.potatube.app

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import coil3.compose.AsyncImage

/**
 * Pengaturan "Tampilan" di dalam tombol Pengaturan.
 *
 * Tiga fitur yang diminta:
 *  1. Ganti warna latar belakang bersih yang sudah disiapkan.
 *  2. Latar belakang foto / video dari galeri.
 *  3. Efek buram latar belakang, kekuatannya diubah dengan menggeser kanan/kiri
 *     (ala liquid glass iPhone, seperti gaya geser di DynaLock).
 */
object Look {
    /** Warna latar bersih siap pakai. */
    val cleanColors = listOf(
        "Putih" to Color(0xFFF8FAFD),
        "Krem" to Color(0xFFFFF6E9),
        "Biru" to Color(0xFFEAF2FF),
        "Sage" to Color(0xFFEAF4EC),
        "Pink" to Color(0xFFFDEDF3),
        "Ungu" to Color(0xFFF1ECFF),
        "Abu" to Color(0xFFF1F2F4),
    )

    var colorIndex by mutableIntStateOf(0)
    var mode by mutableIntStateOf(0) // 0 = warna bersih, 1 = foto/video sendiri
    var backdropUri by mutableStateOf<String?>(null)
    var backdropIsVideo by mutableStateOf(false)
    var blurOn by mutableStateOf(true)
    /** Kekuatan buram 0..100. */
    var blur by mutableIntStateOf(35)

    private const val FILE = "look"
    private var ctx: Context? = null

    fun init(c: Context) {
        ctx = c.applicationContext
        val s = c.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        colorIndex = s.getInt("color", 0).coerceIn(0, cleanColors.lastIndex)
        mode = s.getInt("mode", 0)
        backdropUri = s.getString("uri", null)
        backdropIsVideo = s.getBoolean("video", false)
        blurOn = s.getBoolean("blurOn", true)
        blur = s.getInt("blur", 35).coerceIn(0, 100)
    }

    fun save() {
        val c = ctx ?: return
        c.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putInt("color", colorIndex).putInt("mode", mode)
            .putString("uri", backdropUri).putBoolean("video", backdropIsVideo)
            .putBoolean("blurOn", blurOn).putInt("blur", blur).apply()
    }

    /** Warna latar yang sedang aktif. */
    val bgColor: Color get() = cleanColors[colorIndex.coerceIn(0, cleanColors.lastIndex)].second

    /** Radius blur dalam dp untuk latar belakang. */
    val blurDp: Float get() = if (blurOn) 0.25f + blur / 100f * 22f else 0f

    fun pick(uri: Uri?) {
        if (uri == null) return
        backdropUri = uri.toString()
        backdropIsVideo = isVideoUri(ctx, uri)
        mode = 1
        save()
    }

    fun clear() {
        backdropUri = null
        mode = 0
        save()
    }

    private fun isVideoUri(c: Context?, uri: Uri): Boolean {
        if (c == null) return false
        val type = runCatching { c.contentResolver.getType(uri) }.getOrNull()
        return type?.startsWith("video/") == true
    }
}

/** Panel "Tampilan" di dalam Pengaturan. */
@Composable
fun LookPanel() {
    val colors = MaterialTheme.colorScheme
    val picker = rememberLookPicker()
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("Tampilan", fontSize = 20.sp, fontWeight = FontWeight.Bold)

        // ---------- 1. Warna latar belakang bersih ----------
        Text("Warna latar belakang", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Look.cleanColors.forEachIndexed { i, (name, c) ->
                val on = Look.mode == 0 && Look.colorIndex == i
                Column(
                    Modifier.glass(radius = 16.dp, active = on).padding(8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Box(
                        Modifier.size(44.dp).clip(CircleShape)
                            .background(Brush.linearGradient(listOf(c, Color.White.copy(alpha = 0.9f))))
                            .border(2.dp, if (on) colors.primary else Color.Transparent, CircleShape),
                    )
                    Text(name, fontSize = 10.sp, color = colors.onSurfaceVariant, maxLines = 1)
                }
            }
        }

        // ---------- 2. Latar belakang foto / video ----------
        Text("Latar belakang foto atau video", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Glass({ picker() }, active = Look.mode == 1) {
                Text(if (Look.backdropUri == null) "Pilih foto/video" else "Ganti latar")
            }
            if (Look.backdropUri != null) Glass({ Look.clear() }) { Text("Hapus latar") }
        }

        // ---------- 3. Efek buram latar belakang ----------
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Efek buram latar belakang", Modifier.weight(1f), fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            Switch(Look.blurOn, { Look.blurOn = it; Look.save() })
        }
        if (Look.blurOn) BlurSwipeBar()
        Text(
            "Geser ke kanan agar latar makin buram, geser ke kiri agar makin jernih.",
            fontSize = 12.sp, color = colors.onSurfaceVariant,
        )
    }
}

/** Bilah geser kanan/kiri untuk kekuatan buram (ala liquid glass). */
@Composable
private fun BlurSwipeBar() {
    val colors = MaterialTheme.colorScheme
    val haptic = LocalView.current
    var dragging by remember { mutableStateOf(false) }
    val frac = (Look.blur / 100f).coerceIn(0f, 1f)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Jernih", fontSize = 11.sp, color = colors.onSurfaceVariant)
            Box(
                Modifier.weight(1f).height(34.dp).glass(radius = 17.dp, active = dragging)
                    .pointerInput(Unit) {
                        detectHorizontalDragGestures(
                            onDragStart = {
                                dragging = true
                                haptic.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                            },
                            onDragEnd = { dragging = false; Look.save() },
                        ) { change, amount ->
                            change.consume()
                            // Geser kanan = makin buram, geser kiri = makin jernih
                            Look.blur = (Look.blur + (amount / 3.2f).toInt()).coerceIn(0, 100)
                        }
                    },
                contentAlignment = Alignment.CenterStart,
            ) {
                Box(
                    Modifier.fillMaxWidth(frac.coerceAtLeast(0.05f)).height(6.dp)
                        .clip(CircleShape)
                        .background(Brush.linearGradient(listOf(colors.primary.copy(alpha = 0.45f), colors.primary))),
                )
            }
            Text("Buram", fontSize = 11.sp, color = colors.onSurfaceVariant)
        }
        Text("${Look.blur}%", fontSize = 12.sp, color = colors.onSurfaceVariant)
    }
}

/** Latar foto/video + efek buram yang tampil di belakang isi aplikasi. */
@Composable
fun LookBackdrop(modifier: Modifier = Modifier) {
    val uri = Look.backdropUri?.takeIf { Look.mode == 1 }
    if (uri == null) {
        Box(modifier.background(Look.bgColor))
        return
    }
    val blurDp = Look.blurDp.dp
    if (Look.backdropIsVideo) {
        Box(modifier.background(Look.bgColor).then(if (Look.blurDp > 0f) Modifier.blur(blurDp) else Modifier)) {
            LookBackdropVideo(uri)
        }
    } else {
        AsyncImage(
            model = uri, contentDescription = "Latar belakang",
            modifier = modifier.background(Look.bgColor).then(if (Look.blurDp > 0f) Modifier.blur(blurDp) else Modifier),
            contentScale = ContentScale.Crop,
        )
    }
}

/** Video latar diputar senyap dan berulang. */
@Composable
private fun LookBackdropVideo(uri: String) {
    val ctx = LocalContext.current
    val player = remember(uri) {
        ExoPlayer.Builder(ctx).build().apply {
            volume = 0f
            repeatMode = Player.REPEAT_MODE_ONE
        }
    }
    DisposableEffect(player) {
        player.setMediaItem(MediaItem.fromUri(uri))
        player.prepare()
        player.play()
        onDispose { player.release() }
    }
    VideoSurface(player)
}

/** Membuka pemilih galeri untuk latar foto/video. */
@Composable
fun rememberLookPicker(): () -> Unit {
    val launcher = rememberLauncherForActivityResult(PickVisualMedia()) { Look.pick(it) }
    return { launcher.launch(PickVisualMediaRequest(PickVisualMedia.ImageAndVideo)) }
}
