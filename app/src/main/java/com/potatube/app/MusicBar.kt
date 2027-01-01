package com.potatube.app

import android.os.Build
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.exoplayer.ExoPlayer
import coil3.compose.AsyncImage
import kotlin.math.abs
import kotlinx.coroutines.delay
import org.schabi.newpipe.extractor.stream.StreamInfoItem

private val skipped = mutableSetOf<String>()

/**
 * Tarik ke bawah untuk mematikan pemutar. Dibaca di pass Initial supaya mendahului klik;
 * geser ke atas/samping atau sesudah tahan lama tetap milik gestur yang sudah ada.
 */
@Composable
fun Modifier.pullDownToStop(player: ExoPlayer): Modifier {
    var pull by remember { mutableFloatStateOf(0f) }
    val shift by animateFloatAsState(pull, label = "pull")
    return graphicsLayer {
        translationY = shift
        alpha = 1f - (shift / (size.height * 1.5f)).coerceIn(0f, 1f)
    }.pointerInput(player) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            var moved = Offset.Zero
            var pulling: Boolean? = null // null = arah belum ditentukan
            while (true) {
                val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
                if (!change.pressed) {
                    // Gestur yang dibatalkan sistem datang dalam keadaan consumed: jangan dimatikan
                    if (!change.isConsumed && pull > 48.dp.toPx()) Playback.stop(player)
                    break
                }
                moved += change.positionChange()
                if (pulling == null && moved.getDistance() > viewConfiguration.touchSlop) {
                    pulling = moved.y > abs(moved.x) &&
                        change.uptimeMillis - down.uptimeMillis < viewConfiguration.longPressTimeoutMillis
                }
                if (pulling == true) {
                    pull = moved.y.coerceAtLeast(0f)
                    change.consume()
                }
            }
            pull = 0f
        }
    }
}

/** Mode audio: pratinjau menjadi bar musik kaca. Tahan atau tarik ke bawah untuk menutup. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MusicBar(player: ExoPlayer, content: GraphicsLayer, onExpand: () -> Unit) {
    val ctx = LocalContext.current
    val url = Playback.url ?: return
    val info = Playback.info
    var playing by remember { mutableStateOf(player.playWhenReady) }
    var progress by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        while (true) {
            playing = player.playWhenReady
            progress = if (player.duration > 0) (player.currentPosition.toFloat() / player.duration).coerceIn(0f, 1f) else 0f
            delay(300)
        }
    }
    val angle = remember { Animatable(0f) }
    LaunchedEffect(playing) { while (playing) angle.animateTo(angle.value + 360f, tween(8000, easing = LinearEasing)) }
    val source = remember(content) { Backdrop(content) }
    val video = Video(
        url, info?.name.orEmpty(), info?.uploaderName.orEmpty(), info?.uploaderUrl.orEmpty(),
        info?.thumbnails?.best(), info?.duration ?: 0L, info?.uploaderAvatars?.best(),
    )
    val liked = Cloud.has("likes", url)
    val ink = MaterialTheme.colorScheme.onSurface
    val tint = MaterialTheme.colorScheme.surface.copy(alpha = if (Build.VERSION.SDK_INT >= 31) 0.42f else 0.92f)

    CompositionLocalProvider(LocalBackdrop provides source) {
        Row(
            Modifier.padding(horizontal = 22.dp).pullDownToStop(player).fillMaxWidth().height(68.dp).glass(fill = 0.16f).background(tint).dropletRim()
                .drawWithContent {
                    drawContent()
                    val h = size.height
                    // Garis progres mengikuti lengkung tepi atas
                    val edge = Path().apply {
                        arcTo(Rect(0f, 0f, h, h), 180f, 90f, true)
                        arcTo(Rect(size.width - h, 0f, size.width, h), 270f, 90f, false)
                    }
                    val done = Path()
                    PathMeasure().apply { setPath(edge, false); getSegment(0f, length * progress, done, true) }
                    drawPath(done, ink, style = Stroke(3.dp.toPx()))
                }
                .combinedClickable(onLongClick = { Playback.stop(player) }, onClick = onExpand)
                .padding(horizontal = 11.dp),
            Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
        ) {
            Box(Modifier.size(48.dp).graphicsLayer { rotationZ = angle.value }.clip(CircleShape), contentAlignment = Alignment.Center) {
                AsyncImage(video.thumb, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
                Box(Modifier.size(11.dp).background(Color.Black, CircleShape).border(2.dp, Color.White.copy(alpha = 0.5f), CircleShape))
            }
            Column(Modifier.weight(1f)) {
                Text(video.title.ifEmpty { "Memuat…" }, color = ink, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(video.channel, color = ink.copy(alpha = 0.7f), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            IconButton({ if (Cloud.me == null) toast(ctx, "Masuk dulu di tab Pengguna") else Cloud.toggle("likes", video) }) {
                Icon(if (liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, "Suka", tint = ink)
            }
            Box(
                Modifier.size(46.dp).clip(CircleShape).background(Color(0xFF8CC4FF)).clickable {
                    if (player.playWhenReady) player.pause() else player.play()
                    playing = player.playWhenReady
                },
                contentAlignment = Alignment.Center,
            ) { Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, "Putar atau jeda", tint = Color(0xFF0B2E5C)) }
            IconButton({
                if (Playback.loop == 1) {
                    Playback.next(ctx.applicationContext, player)
                } else {
                    skipped += url
                    info?.relatedItems?.filterIsInstance<StreamInfoItem>()
                        ?.firstOrNull { it.url !in skipped && it.duration > 62 }
                        ?.let { Playback.open(ctx.applicationContext, player, it.url) }
                }
            }) { Icon(Icons.Rounded.FastForward, "Berikutnya", tint = ink) }
        }
    }
}
