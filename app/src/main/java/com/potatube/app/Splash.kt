package com.potatube.app

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp
import kotlin.math.hypot
import kotlin.math.min

/**
 * Animasi pembuka 3,4 detik di atas [content]: logo muncul, garis keluar dari ekor "y" menjadi
 * segitiga play, lalu meluncur sebagai kapsul yang menghapus logo, dan beranda muncul.
 */
@Composable
fun Splash(content: @Composable () -> Unit) {
    var done by rememberSaveable { mutableStateOf(false) }
    val time = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        if (!done) {
            time.animateTo(1f, tween(3400, easing = LinearEasing))
            done = true
        }
    }
    // Beranda naik 24dp bersamaan dengan memudarnya latar splash; layer dilepas setelah selesai
    val rise = if (done) Modifier else Modifier.graphicsLayer { translationY = (1f - SplashArt.homeReveal(time.value)) * 24.dp.toPx() }
    Box(Modifier.fillMaxSize().then(rise), propagateMinConstraints = true) { content() }
    if (!done) {
        Canvas(Modifier.fillMaxSize().clickable(interactionSource = null, indication = null) {}) {
            with(SplashArt) { frame(time.value) }
        }
    }
}

/**
 * Isi animasi, digambar di kanvas 992 satuan berpusat di (496, 278) lalu diskalakan ke sisi terpendek layar.
 * Semua nama dikurung di objek ini supaya tidak bentrok dengan file lain.
 */
private object SplashArt {
    private val Night = Color(0xFF0A0F1E) // sama dengan @color/splash
    private val Sky = Color(0xFF38BDF8)
    private val Deep = Color(0xFF0284C7)
    private val Light = Color(0xFF4FC3F7)

    private fun ramp(p: Float, from: Float, to: Float) = ((p - from) / (to - from)).coerceIn(0f, 1f)
    private fun mix(a: Float, b: Float, t: Float) = a + (b - a) * t
    private fun easeOut(t: Float) = 1f - (1f - t) * (1f - t)
    fun homeReveal(p: Float) = easeOut(ramp(p, 0.80f, 0.95f))
    private fun svg(d: String) = PathParser().parsePathString(d).toPath()

    // Gerak luncur: pusat kapsul dari x 266 ke 704 dengan easing kubik masuk-keluar
    private fun glide(p: Float): Float {
        val t = ramp(p, 0.355f, 0.79f)
        return if (t < 0.5f) 4f * t * t * t else 1f - (2f - 2f * t).let { it * it * it } / 2f
    }

    /** Huruf logo sebagai path SVG; [gone] = saat huruf terhapus kapsul yang lewat. */
    private class Letter(val gone: Float, val color: Color, d: String) {
        val path = svg(d).apply { fillType = PathFillType.EvenOdd }
    }

    /** Tarikan pena: path yang bisa digambar sebagian. */
    private class Pen(d: String) {
        private val measure = PathMeasure().apply { setPath(svg(d), false) }
        fun upTo(f: Float) = Path().also { measure.getSegment(0f, measure.length * f, it, true) }
        fun head(f: Float) = measure.getPosition(measure.length * f)
    }

    // Bentuk selama meluncur: gerak, lebar, tinggi, tinggi sisi kiri (0 = segitiga)
    private val Morph = arrayOf(
        floatArrayOf(0f, 85.2f, 90.4f, 0f),
        floatArrayOf(0.034f, 80f, 90.5f, 7f),
        floatArrayOf(0.127f, 71f, 93f, 16f),
        floatArrayOf(0.223f, 59f, 94f, 31f),
        floatArrayOf(0.357f, 44f, 93f, 50f),
        floatArrayOf(0.48f, 32f, 89f, 60f),
        floatArrayOf(0.60f, 27f, 82f, 60f),
        floatArrayOf(0.70f, 21f, 71f, 56f),
        floatArrayOf(0.79f, 13f, 58f, 46f),
        floatArrayOf(0.86f, 0f, 24f, 20f),
    )

    private const val CY = 279.2f

    // Segitiga menunjuk kiri yang bisa berubah menjadi kapsul (sisi kiri makin tinggi, lebar menyusut)
    private fun capsule(cx: Float, w: Float, h: Float, hl: Float): Path {
        val left = cx - w / 2
        val right = cx + w / 2
        val top = CY - h / 2
        val bottom = CY + h / 2
        val round = min(5.6f + hl * 0.25f, w * 0.45f)
        val corner = min(12.5f, w * 0.45f)
        val slant = (h - hl) / 2
        val length = hypot(w, slant)
        val dx = w / length
        val dy = slant / length
        return Path().apply {
            moveTo(left + dx * round, CY - hl / 2 - dy * round)
            cubicTo(left, CY - hl / 2, left, CY + hl / 2, left + dx * round, CY + hl / 2 + dy * round)
            lineTo(right - dx * corner, bottom - dy * corner)
            quadraticTo(right, bottom, right, bottom - corner)
            lineTo(right, top + corner)
            quadraticTo(right, top, right - dx * corner, top + dy * corner)
            close()
        }
    }

    private val letters = listOf(
        Letter(0.534f, Color.White, "M340 247H375.5V257H350.5V270.5H372.7V281H350.5V304H340Z"),
        Letter(0.546f, Color.White, "M408.8 263.3H419V304H409.5L409 299C406.5 302.8 402.8 305 397.6 305C388 305 381.4 298.6 381.4 288.6V263.4H391.7V286.6C391.7 292.2 394.8 295.4 399.8 295.4C405.3 295.4 408.8 291.5 408.8 284.8Z"),
        Letter(0.563f, Color.White, "M426.8 263.4H436.4L436.8 268.6C438.8 264.8 442.8 262.4 448 262.4C450 262.4 452 262.4 453.6 262.8V272.6C452.2 272.2 450.4 272 448.6 272C441.4 272 437 276.6 437 285V304H426.8Z"),
        Letter(0.564f, Color.White, "M458.7 263.3H469.2V304H458.7ZM470.65 252.4C470.65 256.13 467.63 259.15 463.9 259.15C460.17 259.15 457.15 256.13 457.15 252.4C457.15 248.67 460.17 245.65 463.9 245.65C467.63 245.65 470.65 248.67 470.65 252.4Z"),
        Letter(0.574f, Color.White, "M477.3 263.3H486.6L487.1 268.4C489.8 264.6 494.1 262.2 499.6 262.2C509 262.2 514.7 268.6 514.7 278.5V304H504.3V280.3C504.3 275 501.3 271.9 496.5 271.9C491 271.9 487.7 276 487.7 282.5V304H477.3Z"),
        Letter(0.593f, Sky, "M527.4 247H549C559.6 247 566.5 254.6 566.5 265C566.5 275.6 559.4 283.1 549 283.1H538V304H527.4ZM538 257V273H548C552.8 273 556 269.8 556 265C556 260.4 552.8 257 548 257Z"),
        Letter(0.613f, Sky, "M573.1 247H583.4V304H573.1Z"),
        Letter(0.630f, Sky, "M592.3 269.6C595.6 265 601.5 261.9 608.5 261.9C620 261.9 627.4 268.6 627.4 279.5V304H617.9L617.5 299.2C614.9 302.9 610.8 305 605.6 305C596.6 305 590.4 299.4 590.4 291.4C590.4 283.1 597 278 607 278C611 278 614.4 278.6 617.3 279.8V278.9C617.3 273.6 613.8 270.2 608.3 270.2C604.2 270.2 601 271.9 598.5 274.8ZM617.3 286.6C615 285.7 612.2 285.3 609.2 285.3C604 285.3 600.9 287.6 600.9 291.1C600.9 294.6 603.8 297 608.1 297C613.5 297 617.3 293.3 617.3 288.3Z"),
        Letter(0.648f, Sky, "M632.7 263.5H643.9L654.6 288.7L665.3 263.5H676L651.8 321H641L649.2 301.6Z"),
    )

    // Satu tarikan: dari ujung bawah ekor "y" ke kiri, naik, lalu mengelilingi segitiga
    private val line = Pen("M646.4 320L644.6 324.4H308.8V246.5")
    private val edges = Pen("M308.8 246.5Q308.8 234 297.8 239.9L228.5 276.6C223.6 279.2 223.6 279.2 228.5 281.8L297.8 318.5Q308.8 324.4 308.8 311.9")

    fun DrawScope.frame(p: Float) {
        val veil = 1f - homeReveal(p)
        val k = size.minDimension / 992f
        drawRect(Night, alpha = veil)
        drawRect(Brush.radialGradient(listOf(Sky.copy(alpha = 0.155f * veil), Sky.copy(alpha = 0f)), center, 230f * k))
        withTransform({
            translate(center.x - 496f * k, center.y - 278f * k)
            scale(k, k, Offset.Zero)
        }) {
            logo(p)
            mark(p)
        }
    }

    private fun DrawScope.logo(p: Float) {
        val intro = easeOut(ramp(p, 0.008f, 0.076f))
        translate(top = (1f - intro) * 15f) {
            for (letter in letters) {
                drawPath(letter.path, letter.color, alpha = intro * (1f - ramp(p, letter.gone, letter.gone + 0.012f)))
            }
        }
    }

    // Garis, segitiga, dan kapsul
    private fun DrawScope.mark(p: Float) {
        val drawn = ramp(p, 0.088f, 0.225f)
        val closed = ramp(p, 0.237f, 0.309f)
        val fill = easeOut(ramp(p, 0.309f, 0.343f))
        val rest = 1f - ramp(p, 0.305f, 0.357f)
        val stroke = Stroke(8.4f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        if (drawn > 0f && rest > 0f) {
            drawPath(line.upTo(drawn), Brush.horizontalGradient(listOf(Deep, Sky), 308.8f, 646f), alpha = rest, style = stroke)
        }
        if (closed > 0f && fill == 0f) drawPath(edges.upTo(closed), Sky, style = stroke)
        // Titik di kepala garis, mengecil saat segitiga mulai digambar
        val dot = 7.5f * ramp(p, 0.088f, 0.105f) * (1f - ramp(closed, 0f, 0.25f))
        if (dot > 0f) drawCircle(Sky, dot, if (closed > 0f) edges.head(closed) else line.head(drawn))
        if (fill > 0f) shape(p, fill)
    }

    private fun DrawScope.shape(p: Float, fill: Float) {
        val move = glide(p)
        val i = Morph.indexOfLast { it[0] <= move }.coerceAtMost(Morph.size - 2)
        val from = Morph[i]
        val to = Morph[i + 1]
        val t = ramp(move, from[0], to[0])
        val w = mix(from[1], to[1], t)
        if (w <= 0f) return
        val h = mix(from[2], to[2], t)
        val hl = mix(from[3], to[3], t)
        val cx = 266.2f + 438f * move
        val path = capsule(cx, w, h, hl)
        val alpha = (w / 8f).coerceAtMost(1f)
        drawPath(path, Sky, alpha = fill * alpha)
        // Bagian dalam yang lebih terang
        val round = hl / h
        scale(mix(0.57f, 0.55f, round), mix(0.57f, 0.8f, round), Offset(mix(cx + w * 0.18f, cx, round), CY)) {
            drawPath(path, Light, alpha = fill * alpha)
        }
        // Pinggiran terang bekas garis segitiga memudar, tidak hilang mendadak
        val rim = alpha * (1f - ramp(p, 0.345f, 0.37f))
        if (rim > 0f) drawPath(path, Sky, alpha = rim, style = Stroke(8.4f, join = StrokeJoin.Round))
        drawPath(path, lerp(Sky, Deep, fill), alpha = alpha, style = Stroke(4.2f, join = StrokeJoin.Round))
    }
}
