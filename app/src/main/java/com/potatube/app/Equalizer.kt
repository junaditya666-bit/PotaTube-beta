package com.potatube.app

import android.content.Context
import android.content.Intent
import android.media.audiofx.Equalizer as SystemFx
import android.media.audiofx.AudioEffect
import androidx.annotation.OptIn
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

/**
 * MESEL EQUALIZER OPEN-SOURCE (RBJ Audio EQ Cookbook).
 *
 * Engine yang dipakai proyek equalizer open-source Android berkualitas tinggi
 * (seperti Quve, AetherDSP, Starman Sound, dan vivi-music) adalah kaskade
 * biquad RBJ yang dijalankan sebagai AudioProcessor Media3, bukan pembungkus
 * `android.media.audiofx.Equalizer`. Alasannya: jumlah band mesin sistem
 * ditentukan vendor (umumnya hanya 5) dan sering tidak tersedia di Bluetooth,
 * sedangkan kaskade biquad selalu punya 10 band yang bisa diatur.
 *
 * Di sini mesinnya ditanam langsung di repo agar tidak menambah dependensi
 * (menghindari risiko gagal build di GitHub Actions) dan tidak menyertakan
 * lisensi restriktif seperti AGPL/GPL.
 *
 * Referensi: Robert Biquad, "Cookbook formulae for audio equalizer biquad
 * filter coefficients", audio-eq-cookbook. Semua matematikanya standar umum
 * (public domain), bukan salinan kode milik proyek lain.
 */
@UnstableApi
class EngineEqualizer : BaseAudioProcessor() {

    /** Frekuensi tengah 10 band (oktaf 31 Hz - 16 kHz), standar pemutar musik. */
    val bandHz = intArrayOf(31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000)

    @Volatile private var gains = FloatArray(10)
    @Volatile private var enabled = false
    private var sampleRate = 0
    private var channels = 0
    // Koefisien [band][b0,b1,b2,a1,a2] dan riwayat [channel][band][x1,x2,y1,y2]
    private var coeff = Array(0) { DoubleArray(5) }
    private var state = Array(0) { Array(0) { DoubleArray(4) } }

    fun setBand(index: Int, gainDb: Float) {
        if (index !in gains.indices) return
        val next = gains.copyOf().also { it[index] = gainDb.coerceIn(-15f, 15f) }
        gains = next
        recompute()
    }

    fun setEnabled(on: Boolean) {
        enabled = on
        state.forEach { band -> band.forEach { it.fill(0.0) } }
    }

    fun bandValues(): FloatArray = gains.copyOf()

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        val changed = sampleRate != inputAudioFormat.sampleRate || channels != inputAudioFormat.channelCount
        sampleRate = inputAudioFormat.sampleRate
        channels = inputAudioFormat.channelCount
        if (changed || state.size != channels) {
            coeff = Array(10) { DoubleArray(5) }
            state = Array(channels) { Array(10) { DoubleArray(4) } }
            recompute()
        }
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val frames = inputBuffer.remaining() / (2 * channels)
        if (frames == 0 || channels == 0) return
        val out = replaceOutputBuffer(frames * 2 * channels)
        val active = enabled && gains.any { abs(it) > 0.05f }
        if (!active) { out.put(inputBuffer).flip(); return }

        // Prapenguat menurunkan headroom sebesar puncak gain agar tidak clipping
        val peak = gains.max().coerceAtLeast(0f)
        val pre = 10.0.pow(-peak / 20.0)
        repeat(frames) {
            for (ch in 0 until channels) {
                var x = inputBuffer.short.toDouble()
                for (b in 0 until 10) {
                    val g = gains[b]
                    if (abs(g) <= 0.05f) continue
                    val c = coeff[b]; val s = state[ch][b]
                    val y = c[0] * x + c[1] * s[0] + c[2] * s[1] - c[3] * s[2] - c[4] * s[3]
                    s[1] = s[0]; s[0] = x; s[3] = s[2]; s[2] = y
                    x = y
                }
                out.putShort((x * pre).coerceIn(-32768.0, 32767.0).toInt().toShort())
            }
        }
        out.flip()
        inputBuffer.position(inputBuffer.limit())
    }

    /** Koefisien peaking biquad (RBJ), dihitung ulang saat gain berubah. */
    private fun recompute() {
        if (sampleRate == 0) return
        val sr = sampleRate.toDouble()
        for (b in 0 until 10) {
            val g = gains[b]
            if (abs(g) <= 0.05f) continue
            val a = 10.0.pow(g / 40.0)
            val w = 2 * PI * bandHz[b].coerceAtMost(sampleRate / 2 - 1) / sr
            val q = 1.41 // Q pemutar musik: lebar cukup agar band tidak saling bentrok
            val alpha = sin(w) / (2 * q)
            val cosw = cos(w)
            val b0 = 1 + alpha * a
            val b1 = -2 * cosw
            val b2 = 1 - alpha * a
            val a0 = 1 + alpha / a
            val a1 = -2 * cosw
            val a2 = 1 - alpha / a
            coeff[b] = doubleArrayOf(b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0)
            state.forEach { it[b].fill(0.0) }
        }
    }

    override fun onReset() { sampleRate = 0; channels = 0 }
    override fun isActive(): Boolean = super.isActive() && channels > 0
}
