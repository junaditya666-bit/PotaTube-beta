package com.potatube.app

import android.os.Build
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot

// Isi di belakang tombol (video atau sampul) yang diburamkan oleh tombol kaca
class Backdrop(val layer: GraphicsLayer) { var origin = Offset.Zero }

val LocalBackdrop = compositionLocalOf<Backdrop?> { null }

@Composable
fun rememberBackdrop(): Backdrop {
    val layer = rememberGraphicsLayer()
    return remember { Backdrop(layer) }
}

fun Modifier.backdropSource(b: Backdrop) = onGloballyPositioned { b.origin = it.positionInRoot() }
    .drawWithContent {
        b.layer.record { this@drawWithContent.drawContent() }
        drawLayer(b.layer)
    }

@Composable
fun Modifier.frosted(): Modifier {
    val source = LocalBackdrop.current
    val blurred = rememberGraphicsLayer()
    var origin by remember { mutableStateOf(Offset.Zero) }
    if (source == null || Build.VERSION.SDK_INT < 31) return this
    return onGloballyPositioned { origin = it.positionInRoot() }.drawBehind {
        blurred.renderEffect = BlurEffect(24f, 24f, TileMode.Clamp)
        blurred.record { translate(source.origin.x - origin.x, source.origin.y - origin.y) { drawLayer(source.layer) } }
        drawLayer(blurred)
    }
}
