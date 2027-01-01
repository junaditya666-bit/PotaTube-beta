package com.potatube.app

import android.app.Application
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization

class App : Application() {
    /** Satu pemutar utama; PlaybackService memakainya untuk background play. */
    val player: ExoPlayer by lazy {
        ExoPlayer.Builder(this)
            .setAudioAttributes(AudioAttributes.DEFAULT, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            // Buffer ala YouTube: mulai setelah 0,5 dtk, isi jauh ke depan, simpan 30 dtk ke belakang
            .setLoadControl(
                androidx.media3.exoplayer.DefaultLoadControl.Builder()
                    .setBufferDurationsMs(30_000, 90_000, 500, 1000)
                    .setBackBuffer(30_000, true).build(),
            )
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .build()
            .apply {
                addListener(object : Player.Listener {
                    var seeking = false

                    override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                        if (reason == Player.DISCONTINUITY_REASON_SEEK) seeking = true
                    }

                    override fun onPlaybackStateChanged(state: Int) {
                        if (state == Player.STATE_BUFFERING && !seeking) Playback.adapt(applicationContext, this@apply)
                        if (state == Player.STATE_READY) seeking = false
                        // Loop satu playlist (mode audio): lanjut ke lagu berikutnya
                        if (state == Player.STATE_ENDED && Playback.audioOnly && Playback.loop == 1) Playback.next(applicationContext, this@apply)
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        if (Playback.reload(applicationContext, this@apply)) return
                        if (Playback.fallback(applicationContext, this@apply)) return
                        Playback.error = "Gagal memutar (${error.errorCodeName}). Periksa koneksi lalu buka ulang video."
                    }
                })
            }
    }

    override fun onCreate() {
        super.onCreate()
        // Aktifkan mesin jaringan Cronet (HTTP/3) milik Google Play Services
        runCatching { com.google.android.gms.net.CronetProviderInstaller.installProvider(this) }
        Region.init(this)
        NewPipe.init(Http, Localization(Region.language, Region.country), ContentCountry(Region.country))
        Prefs.init(this)
        Cloud.init(this)
        NotifyJob.schedule(this)
    }
}
