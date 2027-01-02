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

    // Lensa kapsul mini ala Liquid Glass: dipasang di seluruh layar. Isi diambil dari LEBIH LUAR (lensa cekung),
    // jadi semua di bawah kapsul mengecil dan garis kapsul besar menyempit ke dalam.
    // Bezel bias lebar (0.65 radius) dengan warna terurai mengikuti bibir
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
                if (len >= r) { return float4(content.eval(xy)); }
                float2 n = v / max(len, 0.001);
                float e = clamp(1.0 - (r - len) / (r * 0.65), 0.0, 1.0);
                float2 at = center + p * 1.1 + n * (0.2 * r * e * e);
                float2 spread = n * (0.07 * r * e * e);
                float4 c = float4(content.eval(at));
                c.r = float4(content.eval(at - spread)).r;
                c.b = float4(content.eval(at + spread)).b;
                // Pelangi di bezel: merah dan biru bertukar sisi tiap kuadran, tepi luar kehijauan
                float q = p.x * p.y / (halfSize.x * r);
                float arc = smoothstep(0.3, 0.7, e) * (1.0 - smoothstep(0.75, 0.98, e));
                float3 hue = mix(float3(0.1, 0.25, 1.0), float3(1.0, 0.15, 0.1), smoothstep(-0.08, 0.08, q));
                c.rgb += hue * (0.4 * arc * clamp(abs(q) * 3.0, 0.0, 1.0));
                float lip = smoothstep(0.82, 0.92, e) * (1.0 - smoothstep(0.92, 1.0, e));
                c.rgb += float3(0.15, 0.5, 0.35) * (0.45 * lip);
                float rim = smoothstep(r * 0.94, r, len);
                c.rgb = min(c.rgb + 0.04 + 0.08 * e * e * e + rim * (0.22 + 0.25 * abs(n.y)), float3(1.0));
                return c;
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
