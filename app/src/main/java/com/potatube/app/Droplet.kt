package com.potatube.app

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import androidx.annotation.RequiresApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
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

    // Lensa kapsul mini ala Liquid Glass: dipasang di seluruh layar. Tengah tidak diubah. Di bezel isi diambil dari
    // luar lalu di bibir berbalik ke dalam, jadi isinya terlipat (tercermin). Warna hanya dari uraian isi itu sendiri
    private val lensShader = runCatching {
        RuntimeShader(
            """
            uniform shader content;
            uniform float2 center;
            uniform float2 halfSize;
            float4 main(float2 xy) {
                float2 p = xy - center;
                float r = halfSize.y;
                float span = max(halfSize.x - r, 0.0);
                float2 v = p - float2(clamp(p.x, -span, span), 0.0);
                float len = length(v);
                float4 orig = float4(content.eval(xy));
                if (len >= r) { return orig; }
                float2 n = v / max(len, 0.001);
                float x = len / r;
                float d = 0.14 * smoothstep(0.35, 0.6, x) - 0.34 * smoothstep(0.8, 1.0, x);
                float q = clamp(p.x * p.y / (halfSize.x * r) * 3.0, -1.0, 1.0) * smoothstep(0.45, 0.75, x);
                float3 c = float3(0.0);
                for (int i = -1; i <= 1; i++) {
                    float j = float(i) * 0.015;
                    c.r += float4(content.eval(xy + n * ((d + (j - 0.045) * q) * r))).r;
                    c.g += float4(content.eval(xy + n * ((d + j * q) * r))).g;
                    c.b += float4(content.eval(xy + n * ((d + (j + 0.045) * q) * r))).b;
                }
                c /= 3.0;
                // Kaca sedikit terang (hitam tetap hitam) plus garis tipis di bibir
                c += 0.13 * (1.0 - c) * smoothstep(0.0, 0.08, c) + 0.22 * smoothstep(0.955, 1.0, x);
                return mix(orig, float4(min(c, float3(1.0)), orig.a), clamp(r - len, 0.0, 1.0));
            }
            """
        )
    }.getOrNull()

    val ready get() = lensShader != null

    fun lens(area: Rect) = lensShader?.let {
        it.setFloatUniform("center", area.center.x, area.center.y)
        it.setFloatUniform("halfSize", area.width / 2, area.height / 2)
        RenderEffect.createRuntimeShaderEffect(it, "content")
    }
}

/** Pantulan di bibir kapsul: kilau putih dengan semburat warna. */
fun Modifier.dropletRim() = drawWithContent {
    drawContent()
    val colors = listOf<Long>(0x5500D5FF, 0xAAFFFFFF, 0x22FFFFFF, 0x55FF6AC1, 0x55FFD36A, 0x22FFFFFF, 0xAAFFFFFF, 0x5500D5FF).map { Color(it) }
    drawRoundRect(Brush.sweepGradient(colors), cornerRadius = CornerRadius(size.height / 2), style = Stroke(1.5.dp.toPx()))
}
