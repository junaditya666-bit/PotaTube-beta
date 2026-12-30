package com.potatube.app

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Cyan = Color(0xFF4FC3F7)

/** Animasi pembuka: teks muncul, garis menggambar segitiga, lalu segitiga berputar menyapu teks. */
@Composable
fun Splash(done: () -> Unit) {
    val time = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        time.animateTo(1f, tween(3000, easing = LinearEasing))
        done()
    }
    val measurer = rememberTextMeasurer()
    val word = remember {
        measurer.measure(
            buildAnnotatedString {
                withStyle(SpanStyle(color = Color.White)) { append("Furin") }
                withStyle(SpanStyle(color = Cyan)) { append("Play") }
            },
            TextStyle(fontSize = 38.sp, fontWeight = FontWeight.Bold),
        )
    }
    Canvas(Modifier.fillMaxSize().clickable(interactionSource = null, indication = null) {}) {
        val t = time.value
        fun phase(a: Float, b: Float) = FastOutSlowInEasing.transform(((t - a) / (b - a)).coerceIn(0f, 1f))
        val out = 1f - phase(0.9f, 1f)
        drawRect(Color(0xFF0A1222).copy(alpha = out))
        drawRect(Brush.radialGradient(listOf(Cyan.copy(alpha = 0.16f * out), Color.Transparent), center, size.minDimension * 0.55f))
        val w = word.size.width.toFloat()
        val x = center.x - w / 2 + 18.dp.toPx() * phase(0.18f, 0.45f)
        val y = center.y - word.size.height / 2f
        val r = 13.dp.toPx()
        val back = x - 10.dp.toPx()
        val base = y + word.size.height + 3.dp.toPx()
        val line = Path().apply {
            moveTo(x + w, base)
            lineTo(back, base)
            lineTo(back, center.y - r)
            lineTo(back - r * 1.75f, center.y)
            lineTo(back, center.y + r)
        }
        val measure = PathMeasure().apply { setPath(line, false) }
        val drawn = Path()
        measure.getSegment(0f, measure.length * phase(0.12f, 0.45f), drawn, true)
        if (t > 0.12f) drawPath(drawn, Cyan.copy(alpha = 1f - phase(0.45f, 0.56f)), style = Stroke(2.dp.toPx()))

        val sweep = phase(0.66f, 0.9f)
        val start = back - r * 0.75f
        val tx = start + (x + w + 24.dp.toPx() - start) * sweep
        clipRect(left = if (sweep > 0f) tx else 0f) {
            drawText(word, topLeft = Offset(x, y), alpha = phase(0f, 0.14f) * out)
        }
        val ring = phase(0.46f, 0.66f)
        if (ring > 0f && ring < 1f) {
            drawCircle(Cyan.copy(alpha = 1f - ring), r * (1.3f + ring), Offset(start, center.y), style = Stroke(1.5.dp.toPx()))
        }
        val triangle = Path().apply {
            moveTo(tx - r, center.y)
            lineTo(tx + r * 0.75f, center.y - r)
            lineTo(tx + r * 0.75f, center.y + r)
            close()
        }
        rotate(360f * sweep, Offset(tx, center.y)) {
            drawPath(triangle, Cyan.copy(alpha = phase(0.42f, 0.52f) * out))
        }
    }
}
