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
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        if (Playback.fallback(applicationContext, this@apply)) return
                        Playback.error = "Gagal memutar (${error.errorCodeName}). Coba resolusi lain."
                    }
                })
            }
    }

    override fun onCreate() {
        super.onCreate()
        Region.init(this)
        NewPipe.init(Http, Localization(Region.language, Region.country), ContentCountry(Region.country))
        Prefs.init(this)
        Cloud.init(this)
        NotifyJob.schedule(this)
    }
}
