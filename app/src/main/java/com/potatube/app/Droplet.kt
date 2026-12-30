package com.potatube.app

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import androidx.annotation.RequiresApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp

/** Pembiasan tepi kapsul seperti pinggir tetesan air: isi melengkung dan warnanya terurai. */
@RequiresApi(33)
object Droplet {
    private val shader = runCatching {
        RuntimeShader(
            """
            uniform shader content;
            uniform float2 size;
            uniform float band;
            uniform float core;
            float4 main(float2 xy) {
                float2 p = xy - size * 0.5;
                float r = size.y * 0.5;
                float span = max(size.x * 0.5 - r, 0.0);
                float2 v = p - float2(clamp(p.x, -span, span), 0.0);
                float len = length(v);
                float2 n = v / max(len, 0.001);
                float e = clamp(1.0 + (len - r) / band, 0.0, 1.0);
                float2 at = xy - n * (e * e * band * 1.7);
                float4 c = float4(content.eval(at));
                c.r = float(content.eval(at - n * (e * 6.0)).r);
                c.b = float(content.eval(at + n * (e * 6.0)).b);
                float glow = pow(e, 5.0) * 0.2;
                c = min(c + float4(glow, glow, glow, glow), float4(1.0));
                return c * max(e, core);
            }
            """
        )
    }.getOrNull()

    fun effect(size: Size, band: Float, core: Float) = shader?.let {
        it.setFloatUniform("size", size.width, size.height)
        it.setFloatUniform("band", band)
        it.setFloatUniform("core", core)
        RenderEffect.createRuntimeShaderEffect(it, "content").asComposeRenderEffect()
    }
}

/** Pantulan di bibir kapsul: kilau putih dengan semburat warna. */
fun Modifier.dropletRim() = drawWithContent {
    drawContent()
    val colors = listOf<Long>(0x5500D5FF, 0xAAFFFFFF, 0x22FFFFFF, 0x55FF6AC1, 0x55FFD36A, 0x22FFFFFF, 0xAAFFFFFF, 0x5500D5FF).map { Color(it) }
    drawRoundRect(Brush.sweepGradient(colors), cornerRadius = CornerRadius(size.height / 2), style = Stroke(1.5.dp.toPx()))
}
