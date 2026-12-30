package com.potatube.app

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

var tapAt = Offset.Zero
var previewOn by mutableStateOf(true)
var miniW by mutableFloatStateOf(200f)

/** Membesar dari titik yang disentuh sampai layar penuh. */
@Composable
fun Modifier.growFrom(at: Offset): Modifier {
    val from = remember { at }
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) { progress.animateTo(1f, tween(480, easing = FastOutSlowInEasing)) }
    return graphicsLayer {
        val p = progress.value
        if (p < 1f) {
            scaleX = 0.12f + 0.88f * p
            scaleY = scaleX
            transformOrigin = TransformOrigin((from.x / size.width).coerceIn(0f, 1f), (from.y / size.height).coerceIn(0f, 1f))
            shape = RoundedCornerShape(64.dp.toPx() * (1f - p))
            clip = true
            alpha = (p * 4f).coerceAtMost(1f)
        }
    }
}

/** Pratinjau bisu untuk thumbnail yang berada di tengah layar. */
@Composable
fun BoxScope.Preview(url: String) {
    val state by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    if (!state.isAtLeast(Lifecycle.State.RESUMED)) return
    val ctx = LocalContext.current
    var ready by remember(url) { mutableStateOf(false) }
    val player = remember(url) {
        ExoPlayer.Builder(ctx).build().apply {
            volume = 0f
            repeatMode = Player.REPEAT_MODE_ONE
        }
    }
    DisposableEffect(player) {
        player.addListener(object : Player.Listener {
            override fun onRenderedFirstFrame() { ready = true }
        })
        onDispose { player.release() }
    }
    LaunchedEffect(player) {
        delay(350) // jangan memuat saat hanya terlewat ketika scroll cepat
        try {
            val info = Yt.info(url)
            play(ctx.applicationContext, player, url, info, info.qualities().pick(360), 0)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }
    Box(Modifier.matchParentSize().clip(SubShape).graphicsLayer { alpha = if (ready) 1f else 0f }) { VideoSurface(player) }
}
