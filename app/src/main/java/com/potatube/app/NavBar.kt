package com.potatube.app

import android.os.Build
import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.SmartDisplay
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlin.math.abs

/**
 * Nav bar "liquid glass": memburamkan konten di belakangnya (Android 12+), pil membesar saat ditahan,
 * melar dan bergetar saat digeser, lalu memantul saat dilepas.
 */
@Composable
fun LiquidNav(selected: Int, backdrop: GraphicsLayer, onSelect: (Int) -> Unit) {
    val tabs = listOf(Icons.Rounded.Home to "Beranda", Icons.Rounded.SmartDisplay to "Shorts", Icons.Rounded.Person to "Pengguna")
    val position = remember { Animatable(selected.toFloat()) }
    var held by remember { mutableStateOf(false) }
    val current by rememberUpdatedState(selected)
    val lifted by remember { derivedStateOf { held || abs(position.value - current) > 0.05f } }
    val lens = rememberGraphicsLayer()
    // Melar liquid glass: arah/kecepatan tarikan jari dan goyangan jeli saat ditekan
    var pull by remember { mutableFloatStateOf(0f) }
    val stretch by animateFloatAsState(pull, spring(0.75f, 420f), label = "stretch")
    val jellyX by animateFloatAsState(if (held) 1.04f else 1f, spring(0.65f, 350f), label = "jellyX")
    val jellyY by animateFloatAsState(if (held) 1.02f else 1f, spring(0.65f, 800f), label = "jellyY")
    val grow by animateFloatAsState(if (lifted) 1.34f else 1.07f, spring(0.65f, 1800f), label = "grow")
    val big by animateFloatAsState(if (held) 1.05f else 1f, spring(0.55f, 700f), label = "big")
    val radius by animateFloatAsState(if (held) 20f else 10f, label = "radius")
    val blurred = rememberGraphicsLayer()
    var origin by remember { mutableStateOf(Offset.Zero) }
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    val pick by rememberUpdatedState(onSelect)
    val blur = Build.VERSION.SDK_INT >= 31
    val fill = MaterialTheme.colorScheme.surface.copy(alpha = if (!blur) 0.92f else if (held) 0.55f else 0.42f)

    // Membesar dulu, baru berpindah
    LaunchedEffect(selected) {
        // Saat disentuh, gerakan sudah diurus gestur; animasi ganda membuat kapsul tersendat
        if (held) return@LaunchedEffect
        if (abs(position.value - selected) > 0.05f) delay(70)
        position.animateTo(selected.toFloat(), spring(0.7f, 420f))
    }

    Box(
        Modifier.padding(horizontal = 22.dp).fillMaxWidth().height(62.dp)
            .onGloballyPositioned { origin = it.positionInRoot() }
            .graphicsLayer {
                scaleX = big
                scaleY = big
            }
            .pointerInput(Unit) {
                val tabWidth = size.width / 3f
                fun slot(x: Float) = (x / tabWidth).toInt().coerceIn(0, 2)
                var move: Job? = null
                var release: Job? = null
                var settle: Job? = null
                fun follow(x: Float, stiffness: Float, wait: Long = 0) {
                    move?.cancel()
                    move = scope.launch { delay(wait); position.animateTo((x / tabWidth - 0.5f).coerceIn(0f, 2f), spring(0.77f, stiffness)) }
                }
                awaitEachGesture {
                    val down = awaitFirstDown()
                    release?.cancel()
                    held = true
                    var target = slot(down.position.x)
                    follow(down.position.x, 420f, 70)
                    horizontalDrag(down.id) {
                        move?.cancel()
                        val x = (it.position.x / tabWidth - 0.5f).coerceIn(0f, 2f)
                        move = scope.launch { position.snapTo(x) }
                        if (slot(it.position.x) != target) {
                            target = slot(it.position.x)
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        }
                        val dt = (it.uptimeMillis - it.previousUptimeMillis).coerceAtLeast(1L)
                        pull = ((it.position.x - it.previousPosition.x) / dt / density / 2f).coerceIn(-0.4f, 0.4f)
                        settle?.cancel()
                        settle = scope.launch { delay(60); pull = 0f }
                        it.consume()
                    }
                    settle?.cancel()
                    pull = 0f
                    pick(target)
                    release = scope.launch { delay(160); held = false }
                    move?.cancel()
                    val wait = if (android.os.SystemClock.uptimeMillis() - down.uptimeMillis < 70) 70L else 0L
                    move = scope.launch { delay(wait); position.animateTo(target.toFloat(), spring(0.7f, 420f)) }
                }
            },
    ) {
        // Latar kapsul besar dipotong sendiri, supaya kapsul mini bisa keluar dari batasnya
        Box(
            Modifier.matchParentSize()
            .glassShadow(100.dp)
            .clip(CircleShape)
            .drawBehind {
                if (blur) {
                    blurred.renderEffect = BlurEffect(radius, radius, TileMode.Clamp)
                    blurred.record { translate(-origin.x, -origin.y) { drawLayer(backdrop) } }
                    drawLayer(blurred)
                }
                drawRect(fill)
            }
            .glassSheen(100.dp, 0.04f)
        )
        Box(
            Modifier.fillMaxWidth(1f / 3f).fillMaxHeight()
                .graphicsLayer {
                    // Melar memanjang searah geseran (ekor tertinggal), lalu memantul
                    val s = ((abs(stretch) + abs(position.velocity) * 0.012f) * 0.4f).coerceAtMost(0.1f)
                    translationX = position.value * size.width
                    transformOrigin = TransformOrigin(0.5f + stretch.coerceIn(-0.35f, 0.35f), 0.5f)
                    scaleX = grow * jellyX * (1f + s)
                    scaleY = grow * jellyY * (1f - s * 0.38f)
                }
                .padding(6.dp)
                .glassShadow(100.dp)
                .clip(CircleShape)
                .drawBehind {
                    // Tepi membiaskan isi di belakang (Android 13+); bagian tengah hanya saat diangkat
                    if (blur || lifted) {
                        val pad = 6.dp.toPx()
                        lens.record {
                            scale(if (lifted) 1.25f else 1f) { translate(-(origin.x + position.value * (size.width + pad * 2) + pad), -(origin.y + pad)) { drawLayer(backdrop) } }
                        }
                        // Diam: buram saja tanpa distorsi; diangkat: pembiasan tetesan air
                        lens.renderEffect = if (!blur) null else if (!lifted) BlurEffect(radius * 2, radius * 2, TileMode.Clamp)
                            else if (Build.VERSION.SDK_INT >= 33) Droplet.effect(size, 14.dp.toPx(), 1f) else null
                        drawLayer(lens)
                    }
                }
                .glassSheen(100.dp, if (lifted) 0.05f else 0.28f)
                .dropletRim(),
        )
        Row(Modifier.fillMaxSize()) {
            tabs.forEachIndexed { index, (icon, label) ->
                val color = if (index == current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                Column(
                    Modifier.weight(1f).fillMaxHeight().graphicsLayer {
                        val z = 1f + (grow - 1.07f).coerceAtLeast(0f) * 0.7f * (1f - abs(index - position.value)).coerceAtLeast(0f)
                        scaleX = z
                        scaleY = z
                    }.semantics(mergeDescendants = true) {
                        role = Role.Tab
                        this.selected = index == current
                        onClick { pick(index); true }
                    },
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(icon, null, tint = color)
                    Text(label, color = color, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
