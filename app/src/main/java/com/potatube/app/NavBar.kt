package com.potatube.app

import kotlinx.coroutines.flow.collectLatest

import android.content.Context
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import android.os.Build
import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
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
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlin.math.abs

/**
 * Nav bar "liquid glass": memburamkan konten di belakangnya (Android 12+), pil membesar saat ditahan,
 * melar dan bergetar saat digeser, lalu memantul saat dilepas. Saat ditahan bar berpendar (glow).
 */
@Composable
fun LiquidNav(selected: Int, backdrop: GraphicsLayer, onSelect: (Int) -> Unit) {
    val tabs = listOf(Icons.Rounded.Home to "Beranda", Icons.Rounded.SmartDisplay to "Shorts", Icons.Rounded.LiveTv to "Funime", Icons.Rounded.Person to "Pengguna")
    val position = remember { Animatable(selected.toFloat()) }
    var held by remember { mutableStateOf(false) }
    val current by rememberUpdatedState(selected)
    val bulge = remember { Animatable(1f) }
    // Lensa baru "terangkat" saat kapsul memang sudah membesar, jadi tidak ada jeda
    val lifted by remember { derivedStateOf { bulge.value > 1.06f } }
    LaunchedEffect(Unit) {
        snapshotFlow { held || abs(position.value - current) > 0.05f }
            .collectLatest { bulge.animateTo(if (it) 1.38f else 1f, spring(0.65f, 1800f)) }
    }
    val icons = rememberGraphicsLayer()
    // Melar liquid glass: arah/kecepatan tarikan jari dan goyangan jeli saat ditekan
    var pull by remember { mutableFloatStateOf(0f) }
    val stretch by animateFloatAsState(pull, spring(0.75f, 420f), label = "stretch")
    // Kapsul besar ikut tertarik sedikit ke arah geseran
    var tug by remember { mutableFloatStateOf(0f) }
    val tugged by animateFloatAsState(tug, spring(0.7f, 300f), label = "tug")
    val glow by animateFloatAsState(if (held) 1f else 0f, label = "glow")
    val jellyX by animateFloatAsState(if (held) 1.04f else 1f, spring(0.65f, 350f), label = "jellyX")
    val jellyY by animateFloatAsState(if (held) 1.02f else 1f, spring(0.65f, 800f), label = "jellyY")
    val big by animateFloatAsState(if (held) 1.05f else 1f, spring(0.55f, 700f), label = "big")
    val radius by animateFloatAsState(if (held) 20f else 10f, label = "radius")
    val blurred = rememberGraphicsLayer()
    var origin by remember { mutableStateOf(Offset.Zero) }
    var barSize by remember { mutableStateOf(IntSize.Zero) }
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    // Jangan dinamai `density`: menutupi `density` milik pointerInput di bawah
    val screen = LocalDensity.current
    val pick by rememberUpdatedState(onSelect)
    val blur = Build.VERSION.SDK_INT >= 31
    val fill = MaterialTheme.colorScheme.surface.copy(alpha = if (blur) 0.42f else 0.92f)
    val ink = MaterialTheme.colorScheme.onSurface
    // Jarak kapsul mini diam ke tepi kapsul besar
    val gap = 4.dp
    // Lensa shader (Android 13+). Tanda "trial" tertinggal berarti app pernah mati saat shader aktif.
    // Nama kunci diganti tiap shader diubah, supaya HP yang tersangkut di mode sederhana mencoba lagi
    val prefs = remember { view.context.getSharedPreferences("lens", Context.MODE_PRIVATE) }
    val useShader = remember { Build.VERSION.SDK_INT >= 33 && !prefs.getBoolean("trial381", false) && Droplet.ready }

    // Warna kaca dan glow kapsul besar; digambar juga di kapsul mini agar keduanya sama
    fun DrawScope.barTint(area: Size) {
        drawRect(fill, size = area)
        // Glow saat ditahan: terang merata plus pendar di bawah kapsul mini
        if (glow > 0.01f) {
            val inset = gap.toPx()
            val center = Offset(inset + (position.value + 0.5f) * (area.width - inset * 2) / 4f, area.height / 2)
            drawRect(Color.White.copy(alpha = 0.06f * glow), size = area)
            drawRect(Brush.radialGradient(listOf(Color.White.copy(alpha = 0.18f * glow), Color.Transparent), center, area.height * 1.8f), size = area)
        }
    }

    // Cadangan tanpa shader (Android 12 ke bawah, atau shader pernah gagal): isi digambar berlapis dari bibir ke tengah
    fun DrawScope.refract(content: DrawScope.() -> Unit) {
        val band = size.height * 0.22f
        val hw = size.width / 2
        val hh = size.height / 2
        for (i in 0..14) {
            val t = band * i / 14
            val e = 1f - i / 14f
            // Tengah diperbesar sedikit; makin ke bibir isi makin melar (ditarik dari dalam), tidak menciut
            val d = band * 0.9f * e * e
            val ring = Path().apply { addRoundRect(RoundRect(t, t, size.width - t, size.height - t, CornerRadius(hh - t))) }
            clipPath(ring) { scale(1.06f * (hw + d) / hw, 1.06f * (hh + d) / hh) { content() } }
        }
    }

    // Skala kapsul mini: memanjang searah geseran (ekor tertinggal), lalu memantul
    fun capsuleScale(): Offset {
        val s = ((abs(stretch) + abs(position.velocity) * 0.012f) * 0.4f).coerceAtMost(0.1f)
        return Offset(bulge.value * jellyX * (1f + s), bulge.value * jellyY * (1f - s * 0.38f))
    }

    // Daerah kapsul mini di layar, sesudah skala kapsul, skala bar, dan tarikan bar
    fun lensArea(): Rect = with(screen) {
        val inset = gap.toPx()
        val w = (barSize.width - inset * 2) / 4f
        val h = barSize.height - inset * 2
        val k = capsuleScale()
        val px = (0.5f + stretch.coerceIn(-0.35f, 0.35f)) * w
        val cx = inset + position.value * w + px + (w / 2 - px) * k.x
        val x = barSize.width / 2f + (cx - barSize.width / 2f) * big + tugged * 3.dp.toPx()
        val mid = origin + Offset(x, barSize.height / 2f)
        val half = Offset(w * k.x, h * k.y) * (big / 2f)
        Rect(mid - half, mid + half)
    }

    // Shader dipasang di seluruh layar, jadi semua yang di bawah kapsul ikut membias tanpa digambar ulang
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT < 33) return@LaunchedEffect
        if (!useShader) {
            toast(view.context, "Lensa memakai mode sederhana")
            return@LaunchedEffect
        }
        snapshotFlow { lifted }.collectLatest { up ->
            if (!up) {
                // Tunggu render thread selesai sebelum dianggap aman
                delay(600)
                prefs.edit().putBoolean("trial381", false).apply()
                return@collectLatest
            }
            prefs.edit().putBoolean("trial381", true).commit()
            try {
                snapshotFlow { lensArea() }.collect { view.setRenderEffect(Droplet.lens(it)) }
            } finally {
                view.setRenderEffect(null)
            }
        }
    }

    // Membesar dulu, baru berpindah
    LaunchedEffect(selected) {
        // Saat disentuh, gerakan sudah diurus gestur; animasi ganda membuat kapsul tersendat
        if (held) return@LaunchedEffect
        position.animateTo(selected.toFloat(), spring(0.7f, 420f))
    }

    Box(
        Modifier.padding(horizontal = 22.dp).fillMaxWidth().height(62.dp)
            .onGloballyPositioned { origin = it.positionInRoot(); barSize = it.size }
            .graphicsLayer {
                scaleX = big
                scaleY = big
                translationX = tugged * 3.dp.toPx()
            }
            .pointerInput(Unit) {
                val inset = gap.toPx()
                val tabWidth = (size.width - inset * 2) / 4f
                fun slot(x: Float) = ((x - inset) / tabWidth).toInt().coerceIn(0, 3)
                fun at(x: Float) = ((x - inset) / tabWidth - 0.5f).coerceIn(0f, 3f)
                var move: Job? = null
                var release: Job? = null
                var settle: Job? = null
                fun follow(x: Float, stiffness: Float, wait: Long = 0) {
                    move?.cancel()
                    move = scope.launch { delay(wait); position.animateTo(at(x), spring(0.77f, stiffness)) }
                }
                awaitEachGesture {
                    val down = awaitFirstDown()
                    release?.cancel()
                    held = true
                    var target = slot(down.position.x)
                    follow(down.position.x, 420f)
                    horizontalDrag(down.id) {
                        move?.cancel()
                        val x = at(it.position.x)
                        move = scope.launch { position.snapTo(x) }
                        if (slot(it.position.x) != target) {
                            target = slot(it.position.x)
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        }
                        val dt = (it.uptimeMillis - it.previousUptimeMillis).coerceAtLeast(1L)
                        pull = ((it.position.x - it.previousPosition.x) / dt / density / 2f).coerceIn(-0.4f, 0.4f)
                        tug = (it.position.x / size.width * 2f - 1f).coerceIn(-1.4f, 1.4f)
                        settle?.cancel()
                        settle = scope.launch { delay(60); pull = 0f }
                        it.consume()
                    }
                    settle?.cancel()
                    pull = 0f
                    tug = 0f
                    pick(target)
                    release = scope.launch { delay(160); held = false }
                    move?.cancel()
                    val wait = if (android.os.SystemClock.uptimeMillis() - down.uptimeMillis < 70) 16L else 0L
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
                barTint(size)
            }
            .glassSheen(100.dp, 0.04f)
        )
        Box(Modifier.matchParentSize().padding(gap)) {
            Box(
                Modifier.fillMaxWidth(1f / 4f).fillMaxHeight()
                    .graphicsLayer {
                        translationX = position.value * size.width
                        transformOrigin = TransformOrigin(0.5f + stretch.coerceIn(-0.35f, 0.35f), 0.5f)
                        val k = capsuleScale()
                        scaleX = k.x
                        scaleY = k.y
                    }
                    .clip(CircleShape)
                    // Pelangi di bibir untuk mode cadangan; shader sudah punya sendiri
                    .then(if (lifted && !useShader) Modifier.dropletRim() else Modifier)
                    .drawBehind {
                        // Diangkat dengan shader: jangan gambar apa pun, supaya isian tidak ikut terbiaskan
                        if (lifted && useShader) return@drawBehind
                        if (lifted) {
                            val inset = gap.toPx()
                            val w = size.width
                            val full = Size(w * 4 + inset * 2, size.height + inset * 2)
                            val pill = Path().apply { addRoundRect(RoundRect(0f, 0f, full.width, full.height, CornerRadius(full.height / 2))) }
                            val k = capsuleScale()
                            val pivot = Offset((0.5f + stretch.coerceIn(-0.35f, 0.35f)) * w, size.height / 2)
                            refract {
                                // Skala kapsul dinetralkan: isi tetap seukuran aslinya
                                scale(1f / k.x, 1f / k.y, pivot) {
                                    translate(-(origin.x + inset + position.value * w), -(origin.y + inset)) { drawLayer(backdrop) }
                                    translate(-(inset + position.value * w), -inset) {
                                        clipPath(pill) { barTint(full) }
                                        // Garis tepi kapsul besar, supaya ikut melengkung di dalam lensa
                                        drawRoundRect(Color.White.copy(alpha = 0.3f), size = full, cornerRadius = CornerRadius(full.height / 2), style = Stroke(1.dp.toPx()))
                                    }
                                    translate(-(position.value * w), 0f) { drawLayer(icons) }
                                }
                            }
                        }
                        drawRect(ink.copy(alpha = 0.10f))
                    },
            )
            Row(Modifier.fillMaxSize().drawWithContent {
                icons.record { this@drawWithContent.drawContent() }
                if (!lifted || useShader) drawLayer(icons) else {
                    // Di area kapsul mini, ikon hanya tampil lewat lensa
                    val w = size.width / tabs.size
                    val k = capsuleScale()
                    val left = position.value * w
                    val px = left + (0.5f + stretch.coerceIn(-0.35f, 0.35f)) * w
                    val r = size.height / 2
                    val area = Rect(px + (left - px) * k.x, r - r * k.y, px + (left + w - px) * k.x, r + r * k.y)
                    val hole = Path().apply { addRoundRect(RoundRect(area, CornerRadius(r * k.x, r * k.y))) }
                    clipPath(hole, ClipOp.Difference) { drawLayer(icons) }
                }
            }) {
                tabs.forEachIndexed { index, (icon, label) ->
                    // Ditahan/digeser: ikon yang tersentuh kapsul mini langsung biru (satuan: lebar satu tab)
                    val touched by remember(index) { derivedStateOf { abs(position.value - index) < bulge.value / 2 + 0.15f } }
                    val blue = if (held) touched else index == current
                    val color = if (blue) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                    Box(
                        Modifier.weight(1f).fillMaxHeight().semantics(mergeDescendants = true) {
                            role = Role.Tab
                            this.selected = index == current
                            onClick { pick(index); true }
                        },
                        Alignment.Center,
                    ) {
                        // Tanpa teks; nama tab tetap dibaca pembaca layar
                        Icon(icon, label, tint = color)
                    }
                }
            }
        }
    }
}
