package com.potatube.app

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool

/** Suara pendek chat global: pop (pesan sendiri) dan ding (pesan orang lain). */
object Sfx {
    private var pool: SoundPool? = null
    private var pop = 0
    private var ding = 0

    fun load(context: Context) {
        if (pool != null) return
        val made = SoundPool.Builder().setMaxStreams(2)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).build())
            .build()
        pop = made.load(context.applicationContext, R.raw.pop, 1)
        ding = made.load(context.applicationContext, R.raw.ding, 1)
        pool = made
    }

    fun play(mine: Boolean) {
        pool?.play(if (mine) pop else ding, 1f, 1f, 1, 0, 1f)
    }
}
