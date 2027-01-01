package com.potatube.app

import android.os.SystemClock
import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class Quality(val stream: Stream, val needsAudio: Boolean) {
    val height: Int get() = stream.height
}

fun StreamInfo.qualities(): List<Quality> {
    // Seperti YouTube: pakai DASH (video dan audio terpisah); progresif hanya cadangan
    val source = video.map { Quality(it, true) }.takeIf { it.isNotEmpty() && bestAudio() != null }
        ?: muxed.map { Quality(it, false) }
    return source.sortedWith(
        compareByDescending<Quality> { it.height }
            .thenByDescending { it.stream.codecs.startsWith("avc") }
            .thenByDescending { it.stream.mime.endsWith("mp4") },
    ).distinctBy { it.height }
}

fun List<Quality>.pick(max: Int): Quality? = firstOrNull { it.height <= max } ?: lastOrNull()

// Utamakan trek audio asli (bukan dubbing), lalu M4A, lalu bitrate tertinggi
fun StreamInfo.bestAudio(): Stream? = audio.sortedWith(
    compareByDescending<Stream> { it.original }
        .thenByDescending { it.mime == "audio/mp4" }
        .thenByDescending { it.bitrate },
).firstOrNull()

/** Manifest DASH dari initRange/indexRange InnerTube; null bila format tidak punya rentang itu. */
fun manifest(streams: List<Stream>, seconds: Long): String? {
    val list = streams.filter { it.init != null && it.index != null }
    val first = list.firstOrNull() ?: return null
    val items = list.mapIndexed { i, s ->
        val isVideo = s.mime.startsWith("video/")
        val size = if (isVideo) "width=\"${s.width}\" height=\"${s.pixelHeight}\" frameRate=\"${s.fps}\""
        else "audioSamplingRate=\"${s.sampleRate}\""
        val channels = if (isVideo) "" else
            "<AudioChannelConfiguration schemeIdUri=\"urn:mpeg:dash:23003:3:audio_channel_configuration:2011\" value=\"${s.channels}\"/>"
        "<Representation id=\"$i\" codecs=\"${s.codecs}\" bandwidth=\"${s.bitrate}\" $size>$channels" +
            "<BaseURL>${s.url.replace("&", "&amp;")}</BaseURL>" +
            "<SegmentBase indexRange=\"${s.index}\"><Initialization range=\"${s.init}\"/></SegmentBase></Representation>"
    }.joinToString("")
    return "<MPD xmlns=\"urn:mpeg:dash:schema:mpd:2011\" type=\"static\" mediaPresentationDuration=\"PT${seconds}S\" " +
        "minBufferTime=\"PT1.5S\" profiles=\"urn:mpeg:dash:profile:isoff-on-demand:2011\">" +
        "<Period><AdaptationSet mimeType=\"${first.mime}\" subsegmentAlignment=\"true\">$items</AdaptationSet></Period></MPD>"
}

private fun mediaSource(ctx: Context, url: String, info: StreamInfo, quality: Quality?, auto: Boolean): MediaSource {
    val item = MediaItem.Builder()
        .setMediaId(url)
        .setMediaMetadata(
            MediaMetadata.Builder().setTitle(info.name).setArtist(info.uploaderName)
                .setArtworkUri(info.thumbnail?.let { Uri.parse(it) }).build(),
        )
        .build()
    val data = DefaultDataSource.Factory(ctx, Net.http(ctx))
    val cached = MediaCache.factory(ctx)
    fun withUri(u: String) = item.buildUpon().setUri(u).build()
    fun direct(u: String): MediaSource = ProgressiveMediaSource.Factory(cached).createMediaSource(withUri(u))
    // Stream video/audio terpisah diputar lewat manifest DASH agar bisa digeser dan tidak di-throttle
    fun dash(streams: List<Stream>): MediaSource? = runCatching<MediaSource?> {
        val mpd = manifest(streams, info.duration) ?: return@runCatching null
        val u = streams.first().url
        DashMediaSource.Factory(cached).createMediaSource(DashManifestParser().parse(Uri.parse(u), mpd.byteInputStream()), withUri(u))
    }.getOrNull()
    fun adaptive(s: Stream): MediaSource = dash(listOf(s)) ?: direct(s.url)

    // Siaran langsung (atau rekaman yang belum punya rentang indeks) diputar lewat HLS
    if (quality == null || info.live || (quality.needsAudio && quality.stream.index == null && info.hls != null)) {
        val hls = info.hls ?: error("Video ini tidak punya stream yang bisa diputar")
        return HlsMediaSource.Factory(data).createMediaSource(withUri(hls))
    }
    if (!quality.needsAudio) return direct(quality.stream.url)
    // Auto: semua resolusi H.264 dalam satu manifest, ExoPlayer berpindah tanpa buffer ulang
    fun merged(): MediaSource? {
        val list = info.video.filter { it.codecs.startsWith("avc") && it.init != null && it.index != null && it.height <= quality.height }
            .distinctBy { it.height }
        return if (list.size < 2) null else dash(list)
    }
    val video = (if (auto) merged() else null) ?: adaptive(quality.stream)
    val audio = info.bestAudio() ?: return video
    return MergingMediaSource(video, adaptive(audio))
}

/** Menyiapkan sumber media di thread latar, lalu memutarnya di [player]. */
suspend fun play(ctx: Context, player: ExoPlayer, url: String, info: StreamInfo, quality: Quality?, startMs: Long, auto: Boolean = false) {
    val source = withContext(Dispatchers.IO) { mediaSource(ctx, url, info, quality, auto) }
    player.setMediaSource(source, startMs)
    player.prepare()
    player.play()
}

/** Keadaan pemutar utama, dipakai layar pemutar dan mini player. */
object Playback {
    private val scope = MainScope()
    private var job: Job? = null
    var url by mutableStateOf<String?>(null)
        private set
    var info by mutableStateOf<StreamInfo?>(null)
        private set
    var quality by mutableStateOf<Quality?>(null)
        private set
    var error by mutableStateOf<String?>(null)
    var audioOnly by mutableStateOf(false)

    /** Mode audio: 0 = loop mati, 1 = ulang satu playlist, 2 = ulang satu lagu. */
    var loop by mutableStateOf(0)

    /** Playlist yang diputar: koleksi yang dibuka, atau lagu pertama ditambah "Selanjutnya"-nya. */
    var queue = emptyList<String>()

    var auto by mutableStateOf(true)
        private set
    private var lastSwitch = 0L

    private var retries = 0

    fun applyLoop(player: ExoPlayer) {
        player.repeatMode = if (audioOnly && loop == 2) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
    }

    // Lagu berikutnya di playlist; setelah yang terakhir kembali ke awal
    fun next(ctx: Context, player: ExoPlayer) {
        val now = url ?: return
        if (queue.isEmpty()) return
        val link = queue[(queue.indexOf(now) + 1) % queue.size]
        if (link == now) player.seekTo(0) else open(ctx, player, link, keep = true)
    }

    // Ambil ulang alamat stream (bisa kedaluwarsa/ditolak) sebelum menyerah
    fun reload(ctx: Context, player: ExoPlayer): Boolean {
        val link = url ?: return false
        if (retries >= 2) return false
        retries++
        val position = player.currentPosition
        Yt.forget(link)
        job?.cancel()
        job = scope.launch {
            try {
                val fresh = Yt.info(link)
                info = fresh
                quality = fresh.qualities().pick(quality?.height ?: capFor(ctx, Prefs.quality))
                play(ctx, player, link, fresh, quality, position, auto)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Gagal memuat video: ${e.message}"
            }
        }
        return true
    }

    fun fallback(ctx: Context, player: ExoPlayer): Boolean {
        val lower = info?.qualities()?.firstOrNull { it.height < (quality?.height ?: 0) } ?: return false
        lastSwitch = SystemClock.elapsedRealtime()
        changeQuality(ctx, player, lower, false)
        return true
    }

    fun adapt(ctx: Context, player: ExoPlayer) {
        if (auto && quality?.needsAudio == false && player.currentPosition > 3000 && SystemClock.elapsedRealtime() - lastSwitch > 15_000) fallback(ctx, player)
    }

    fun useAuto(ctx: Context, player: ExoPlayer) {
        auto = true
        info?.qualities()?.pick(capFor(ctx, 0))?.let { changeQuality(ctx, player, it, false) }
    }

    // keep = pindah lagu otomatis: pemutar tidak dikosongkan agar layanan background tetap hidup
    fun open(ctx: Context, player: ExoPlayer, link: String, keep: Boolean = false) {
        if (link == url && error == null && (info != null || job?.isActive == true)) return
        job?.cancel()
        retries = 0
        if (link !in queue) queue = emptyList()
        url = link
        info = null
        quality = null
        error = null
        if (!keep) {
            player.stop()
            player.clearMediaItems()
        }
        job = scope.launch {
            try {
                val loaded = Yt.info(link)
                info = loaded
                if (queue.isEmpty()) {
                    val related = loaded.related.filter { it.duration > 62 }.map { it.url }
                    queue = (listOf(link) + related).distinct()
                }
                Cloud.record(Video(link, loaded.name, loaded.uploaderName, loaded.uploaderUrl, loaded.thumbnail))
                auto = Prefs.quality == 0
                quality = loaded.qualities().pick(capFor(ctx, Prefs.quality))
                play(ctx, player, link, loaded, quality, 0, auto)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Gagal memuat video: ${e.message ?: e.javaClass.simpleName}"
            }
        }
    }

    fun changeQuality(ctx: Context, player: ExoPlayer, choice: Quality, manual: Boolean = true) {
        if (manual) auto = false
        val link = url ?: return
        val loaded = info ?: return
        val position = player.currentPosition
        job?.cancel()
        quality = choice
        error = null
        job = scope.launch {
            try {
                play(ctx, player, link, loaded, choice, position, auto)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Gagal mengganti resolusi: ${e.message}"
            }
        }
    }

    fun stop(player: ExoPlayer) {
        job?.cancel()
        player.stop()
        player.clearMediaItems()
        url = null
        info = null
        quality = null
        error = null
        queue = emptyList()
    }
}
