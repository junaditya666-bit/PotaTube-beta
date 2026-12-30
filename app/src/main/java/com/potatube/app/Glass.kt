package com.potatube.app

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Kaca bening: bayangan lembut, blur latar, pendar tepi, kilau diagonal. Radius besar = kapsul. */
@Composable
fun Modifier.glass(radius: Dp = 100.dp, active: Boolean = false, fill: Float = 0.10f): Modifier =
    glassShadow(radius).clip(RoundedCornerShape(radius)).frosted().glassSheen(radius, if (active) 0.42f else fill)

// Bayangan digambar hanya di luar bentuk agar isi kaca tetap bening
fun Modifier.glassShadow(radius: Dp) = drawBehind {
    val r = minOf(radius.toPx(), size.minDimension / 2)
    val hole = Path().apply { addRoundRect(RoundRect(0f, 0f, size.width, size.height, CornerRadius(r))) }
    clipPath(hole, ClipOp.Difference) {
        for (i in 1..3) {
            val s = i * 0.6.dp.toPx()
            drawRoundRect(
                Color.Black.copy(alpha = 0.03f), Offset(-s - 0.3.dp.toPx(), -s + 1.6.dp.toPx()),
                Size(size.width + s * 2, size.height + s * 2), CornerRadius(r + s),
            )
        }
    }
}

fun Modifier.glassSheen(radius: Dp, fill: Float) = drawWithContent {
    val corner = CornerRadius(minOf(radius.toPx(), size.minDimension / 2))
    drawRoundRect(Color.Gray.copy(alpha = fill), cornerRadius = corner)
    drawContent()
    for (i in 1..4) drawRoundRect(Color.White.copy(alpha = 0.012f), cornerRadius = corner, style = Stroke(i * 4.dp.toPx()))
    drawRoundRect(
        Brush.linearGradient(
            0f to Color.White.copy(alpha = 0.35f), 0.35f to Color.White.copy(alpha = 0.06f),
            0.65f to Color.White.copy(alpha = 0.06f), 1f to Color.White.copy(alpha = 0.25f),
            start = Offset(size.width, 0f), end = Offset(0f, size.height),
        ),
        cornerRadius = corner, style = Stroke(1.dp.toPx()),
    )
}
