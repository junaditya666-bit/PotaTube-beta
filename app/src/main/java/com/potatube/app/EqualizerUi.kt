package com.potatube.app

import android.content.Context
import android.content.Intent
import android.media.audiofx.AudioEffect
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.util.UnstableApi

/**
 * Dua jenis equalizer yang diminta pengguna:
 *  1. "Android"  -> membuka equalizer bawaan Android (system audio effect),
 *                    dipakai lewat intent `ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL`.
 *  2. "PotaTube"  -> mesin equalizer open-source (kaskade biquad RBJ) yang
 *                    ditanam di aplikasi dan UI-nya ikut gaya aplikasi ini.
 */
object Eq {
    /** true bila mesin internal aktif (mode "PotaTube"). */
    var engineOn by mutableStateOf(false)
    /** true bila memakai equalizer bawaan Android (mode "Android"). */
    var systemOn by mutableStateOf(false)
    var mode by mutableStateOf("android") // "android" | "potatube"
    var bands by mutableStateOf(FloatArray(10))
    /** 0 = normal, 1 = bass, 2 = vokal, 3 = treble */
    var preset by mutableIntStateOf(0)

    private const val FILE = "equalizer"
    private var engine: EngineEqualizer? = null
    private var storedCtx: Context? = null

    fun init(ctx: Context) {
        storedCtx = ctx.applicationContext
        val s = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        mode = s.getString("mode", "android").orEmpty().ifEmpty { "android" }
        systemOn = s.getBoolean("system", false)
        preset = s.getInt("preset", 0)
        val arr = s.getString("bands", null)?.split(",")?.mapNotNull { it.toFloatOrNull() }
        bands = if (arr != null && arr.size == 10) arr.toFloatArray() else FloatArray(10)
        applyPreset(preset, save = false)
    }

    fun save(ctx: Context) {
        val s = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        s.edit().putString("mode", mode).putBoolean("system", systemOn).putInt("preset", preset)
            .putString("bands", bands.joinToString(",")).apply()
    }

    /** Mesin internal dipasang ke pemutar saat pemutar dibuat. */
    @OptIn(UnstableApi::class)
    fun attach(e: EngineEqualizer) {
        engine = e
        e.setEnabled(engineOn)
        for (i in bands.indices) e.setBand(i, bands[i])
    }

    /** Ganti nilai satu band (dB) lalu simpan. */
    fun setBand(ctx: Context, index: Int, db: Float) {
        preset = -1
        bands = bands.copyOf().also { it[index] = db.coerceIn(-15f, 15f) }
        engine?.setBand(index, bands[index])
        engineOn = bands.any { kotlin.math.abs(it) > 0.05f }
        save(ctx)
    }

    fun applyPreset(id: Int, save: Boolean = true) {
        preset = id
        bands = when (id) {
            1 -> floatArrayOf(8f, 7f, 5f, 3f, 0f, 0f, 0f, 0f, 0f, 0f)      // Bass
            2 -> floatArrayOf(-2f, 0f, 2f, 4f, 5f, 5f, 4f, 2f, 0f, -1f)     // Vokal
            3 -> floatArrayOf(0f, 0f, 0f, 0f, 1f, 3f, 5f, 7f, 8f, 9f)       // Treble
            else -> FloatArray(10)
        }
        engineOn = id != 0
        engine?.setEnabled(engineOn)
        for (i in bands.indices) engine?.setBand(i, bands[i])
        if (save) storedCtx?.let { save(it) }
    }

    /** Buka equalizer bawaan Android untuk sesi audio pemutar aplikasi. */
    fun openSystem(ctx: Context) {
        systemOn = true
        storedCtx?.let { save(it) }
        val sessionId = (ctx as? MainActivity)?.player?.audioSessionId ?: 0
        val intent = Intent(AudioEffect.ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL).apply {
            putExtra(AudioEffect.EXTRA_AUDIO_SESSION, sessionId)
            putExtra(AudioEffect.EXTRA_PACKAGE_NAME, ctx.packageName)
            putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MOVIE)
        }
        try {
            ctx.startActivity(Intent.createChooser(intent, "Equalizer Android").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
            toast(ctx, "Perangkat ini tidak punya equalizer bawaan")
        }
    }

    fun toggleSystem(on: Boolean) {
        systemOn = on
        storedCtx?.let { save(it) }
    }
}

/** Panel "Equalizer" di dalam Pengaturan: memunculkan dua jenis equalizer. */
@Composable
fun EqualizerPanel() {
    val ctx = LocalContext.current
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Equalizer", fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Text(
            "Pilih dua jenis equalizer suara. Equalizer Android memakai mesin bawaan HP, " +
                "equalizer PotaTube memakai mesin open-source di dalam aplikasi.",
            fontSize = 13.sp, color = colors.onSurfaceVariant,
        )

        // Dua pilihan jenis equalizer
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            EqModeCard("Android", "Bawaan HP", Eq.mode == "android", Modifier.weight(1f)) {
                Eq.mode = "android"
                Eq.save(ctx)
            }
            EqModeCard("PotaTube", "Mesin open-source", Eq.mode == "potatube", Modifier.weight(1f)) {
                Eq.mode = "potatube"
                Eq.save(ctx)
            }
        }

        if (Eq.mode == "android") {
            Text("Equalizer bawaan Android", fontWeight = FontWeight.SemiBold)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Aktifkan equalizer Android", Modifier.weight(1f))
                Switch(Eq.systemOn, { Eq.toggleSystem(it) })
            }
            Glass({ Eq.openSystem(ctx) }, active = true) {
                Text("Buka equalizer Android")
            }
            Text(
                "Equalizer bawaan dipakai langsung oleh sistem audio HP, jadi tampilannya " +
                    "mengikuti HP masing-masing dan tidak bisa diubah aplikasi.",
                fontSize = 12.sp, color = colors.onSurfaceVariant,
            )
        } else {
            // ----- Mesin open-source internal (UI ikut gaya aplikasi) -----
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Mesin PotaTube (10 band)", Modifier.weight(1f))
                Switch(Eq.engineOn, {
                    Eq.applyPreset(if (it) 1 else 0)
                    Eq.save(ctx)
                })
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("Normal", "Bass", "Vokal", "Treble").forEachIndexed { i, label ->
                    Glass({ Eq.applyPreset(i); Eq.save(ctx) }, active = Eq.preset == i) { Text(label) }
                }
            }
            EqBandSliders()
        }
    }
}

/** Satu kartu pilihan jenis equalizer. */
@Composable
private fun EqModeCard(title: String, sub: String, on: Boolean, modifier: Modifier = Modifier, pick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier
            .glass(radius = 18.dp, active = on)
            .background(Color.Transparent)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(title, fontWeight = FontWeight.Bold, color = if (on) colors.primary else colors.onSurface)
        Text(sub, fontSize = 11.sp, color = colors.onSurfaceVariant)
    }
}

/** Deretan slider vertikal 10 band, gaya kaca ala aplikasi ini. */
@Composable
private fun EqBandSliders() {
    val ctx = LocalContext.current
    val bands = Eq.bands
    val hz = intArrayOf(31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000)
    val color = MaterialTheme.colorScheme.primary
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        bands.forEachIndexed { i, gain ->
            var dragging by remember { mutableStateOf(false) }
            Column(
                Modifier.width(30.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Box(
                    Modifier.fillMaxWidth().height(120.dp).glass(radius = 15.dp)
                        .pointerInput(i) {
                            detectHorizontalDragGestures(
                                onDragStart = { dragging = true },
                                onDragEnd = {
                                    dragging = false
                                    Eq.save(ctx)
                                },
                            ) { change, _ ->
                                change.consume()
                                // Geser kanan = tambah gain, kiri = kurangi
                                Eq.setBand(ctx, i, Eq.bands[i] + change.position.x / 12f)
                            }
                        },
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    val frac = ((gain + 15f) / 30f).coerceIn(0f, 1f)
                    Box(
                        Modifier.fillMaxWidth(0.55f).fillMaxHeight(frac)
                            .clip(CircleShape)
                            .background(if (dragging) color.copy(alpha = 0.85f) else color.copy(alpha = 0.5f)),
                    )
                    Text(
                        "${gain.toInt()}", Modifier.align(Alignment.TopCenter).padding(top = 4.dp),
                        fontSize = 10.sp, color = Color.White,
                    )
                }
                Text(if (hz[i] >= 1000) "${hz[i] / 1000}k" else "${hz[i]}", fontSize = 10.sp)
            }
        }
    }
}
