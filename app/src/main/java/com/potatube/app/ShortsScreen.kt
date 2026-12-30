package com.potatube.app

import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.NotificationsNone
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import android.view.LayoutInflater
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Comment
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.media3.common.AudioAttributes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil3.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.stream.StreamInfo

internal val shortsCache = mutableStateListOf<Video>()
private var shortsPage = 0

fun openShort(video: Video) {
    if (shortsCache.none { it.url == video.url }) shortsCache.add(video)
    shortsPage = shortsCache.indexOfFirst { it.url == video.url }
    goShorts = true
}

// Panah bagikan bergaya TikTok
private val TikTokShare = ImageVector.Builder("TikTokShare", 24.dp, 24.dp, 24f, 24f)
    .addPath(addPathNodes("M13,3.5L22.5,11.5L13,19.5V15C8,15 4.5,16.8 1.8,20.5C2.5,13.5 6,9 13,8Z"), fill = SolidColor(Color.White))
    .build()

@Composable
fun ShortsScreen(active: Boolean) {
    val ctx = LocalContext.current
    val player = remember {
        ExoPlayer.Builder(ctx).setAudioAttributes(AudioAttributes.DEFAULT, true)
            .setLoadControl(androidx.media3.exoplayer.DefaultLoadControl.Builder().setBufferDurationsMs(2500, 20000, 250, 500).build()).build()
            .apply { repeatMode = Player.REPEAT_MODE_ONE }
    }
    val pager = rememberPagerState(initialPage = shortsPage) { shortsCache.size }
    var info by remember { mutableStateOf<StreamInfo?>(null) }
    var ready by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var paused by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    var skipped by remember { mutableIntStateOf(0) }
    var cap by remember { mutableIntStateOf(0) }
    var capUrl by remember { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }
    var desc by remember { mutableStateOf<StreamInfo?>(null) }
    var commentsFor by remember { mutableStateOf<String?>(null) }
    // Retensi Shorts: jumlah looping (RepeatMode ONE) dan penanda sinyal yang sudah dikirim
    var loops by remember { mutableIntStateOf(0) }
    var reported by remember { mutableStateOf<String?>(null) }

    DisposableEffect(Unit) {
        player.addListener(object : Player.Listener {
            override fun onPlayerError(e: PlaybackException) {
                ready = null
                // Otomatis turunkan resolusi sebelum menampilkan error
                if (cap > 144) { cap = if (cap > 360) 360 else 144; attempt++ }
                else error = "Gagal memutar (${e.errorCodeName})"
            }

            // RepeatMode ONE: video berakhir dan kembali ke awal = satu looping
            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) loops++
            }
        })
        onDispose { player.release() }
    }

    // Isi awal, lalu tambah saat mendekati akhir daftar
    LaunchedEffect(pager.currentPage, attempt) {
        if (pager.currentPage >= shortsCache.size - 3) {
            try {
                val more = Yt.shorts(Cloud.library["subs"].orEmpty().map { it.url }, Cloud.liked)
                shortsCache.addAll(more.filter { candidate -> shortsCache.none { Cloud.key(it.url) == Cloud.key(candidate.url) } })
                if (shortsCache.isEmpty()) error = "Shorts belum ditemukan"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Gagal memuat: ${e.message}"
            }
        }
    }

    val current = shortsCache.getOrNull(pager.settledPage)?.url

    // Snapshot video yang sedang/telah diputar: url, posisi terjauh, durasi, jumlah looping
    var lastPlayed by remember { mutableStateOf(Triple("", 0L, 0L)) }

    // Poll retensi tiap 500ms: looping (>100%) langsung dicatat sebagai sinyal positif
    LaunchedEffect(current) {
        if (current == null) return@LaunchedEffect
        loops = 0
        while (true) {
            delay(500)
            val d = player.duration
            if (d > 0) lastPlayed = Triple(current, maxOf(lastPlayed.second.takeIf { lastPlayed.first == current } ?: 0L, player.currentPosition), d)
            if (loops >= 1 && reported != "$current\u0001loop" && ready == current) {
                reported = "$current\u0001loop"
                Taste.watched(Video(current, info?.name.orEmpty(), info?.uploaderName.orEmpty(), info?.uploaderUrl.orEmpty()), 100, short = true, looped = true)
            }
        }
    }
    // Saat pindah halaman: retensi video yang ditinggalkan dihitung dari snapshot (sebelum pemutar di-reset)
    // <10% = skip (penalti), >=70% = minat
    LaunchedEffect(current) {
        val (url, pos, dur) = lastPlayed
        if (url.isNotEmpty() && url != current && reported != "$url\u0001pct") {
            reported = "$url\u0001pct"
            val pct = if (dur <= 0) 0 else (pos * 100 / dur).toInt().coerceIn(0, 100)
            Taste.watched(Video(url, info?.takeIf { it.url == url }?.name.orEmpty(), info?.uploaderName.orEmpty(), info?.uploaderUrl.orEmpty()), pct, short = true, looped = loops >= 1)
        }
    }

    LaunchedEffect(current, attempt) {
        player.stop()
        player.clearMediaItems()
        ready = null
        info = null
        paused = false
        if (current == null) return@LaunchedEffect
        error = null
        shortsPage = pager.settledPage
        if (capUrl != current) { capUrl = current; cap = capFor(ctx, Prefs.quality) }
        try {
            val loaded = Yt.info(current)
            play(ctx.applicationContext, player, current, loaded, loaded.qualities().pick(cap), 0)
            info = loaded
            if (active) Cloud.record(Video(current, loaded.name, loaded.uploaderName.orEmpty(), loaded.uploaderUrl.orEmpty(), loaded.thumbnails.best()))
            ready = current
            skipped = 0
        } catch (e: CancellationException) {
            throw e
        } catch (e: ContentNotAvailableException) {
            // Video tidak tersedia: buang dan lanjut ke berikutnya (maksimal 3 kali beruntun)
            if (skipped < 3 && shortsCache.size > 1) {
                skipped++
                shortsCache.removeAll { it.url == current }
            } else error = "Video tidak tersedia"
        } catch (e: Exception) {
            error = "Gagal memuat: ${e.message}"
        }
    }
    LaunchedEffect(current) {
        for (i in 1..2) shortsCache.getOrNull(pager.settledPage + i)?.let { runCatching { prebuffer(ctx.applicationContext, Yt.info(it.url), capFor(ctx, Prefs.quality)) } }
    }
    LaunchedEffect(active, paused, ready) { player.playWhenReady = active && !paused }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { player.pause() }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { player.playWhenReady = active && !paused }

    Dark {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            VerticalPager(pager, Modifier.fillMaxSize()) { page ->
                val item = shortsCache.getOrNull(page) ?: return@VerticalPager
                val loaded = info.takeIf { ready == item.url }
                val video = Video(
                    item.url, loaded?.name ?: item.title, loaded?.uploaderName ?: item.channel,
                    loaded?.uploaderUrl ?: item.channelUrl, item.thumb,
                )
                val backdrop = rememberBackdrop()
                CompositionLocalProvider(LocalBackdrop provides backdrop) {
                Box(Modifier.fillMaxSize()) {
                    Box(Modifier.matchParentSize().backdropSource(backdrop)) {
                        if (loaded != null && page == pager.settledPage) ShortSurface(player)
                        else AsyncImage(
                            item.thumb, null, Modifier.align(Alignment.Center).fillMaxWidth().aspectRatio(9f / 16f),
                            contentScale = ContentScale.Crop,
                        )
                    }
                    Box(Modifier.matchParentSize().clickable(interactionSource = null, indication = null) { paused = !paused })
                    if (paused) Icon(Icons.Rounded.PlayArrow, "Dijeda", Modifier.align(Alignment.Center).size(72.dp))
                    if (loaded == null) {
                        val message = error
                        if (message == null) CircularProgressIndicator(Modifier.align(Alignment.Center))
                        else Box(Modifier.align(Alignment.Center)) { Notice(message, "Coba lagi") { attempt++ } }
                    }
                    Column(
                        Modifier.align(Alignment.BottomStart).navigationBarsPadding().padding(start = 16.dp, end = 140.dp, bottom = 100.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (video.channelUrl.isNotEmpty()) {
                            val channel = Video(video.channelUrl, video.channel, video.channel, video.channelUrl, loaded?.uploaderAvatars?.best())
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                AsyncImage(
                                    channel.thumb, "Profil channel",
                                    Modifier.size(36.dp).clip(CircleShape).background(Color.Gray).clickable { openChannel(ctx, channel.url) },
                                    contentScale = ContentScale.Crop,
                                )
                                Text("@${video.channel.removePrefix("@")}", fontWeight = FontWeight.Bold)
                            }
                            SocialButton("bell", channel, Icons.Rounded.NotificationsNone, Icons.Rounded.NotificationsActive, "Lonceng", iconOnly = true)
                            SocialButton(
                                "subs", channel, Icons.Rounded.PersonAdd, Icons.Rounded.Check,
                                if (Cloud.has("subs", channel.url)) "Disubscribe" else "Subscribe",
                            )
                        }
                        Text(video.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    Column(
                        Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(end = 12.dp, bottom = 100.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        horizontalAlignment = Alignment.End,
                    ) {
                        SocialButton("likes", video, Icons.Rounded.FavoriteBorder, Icons.Rounded.Favorite, "Like", iconOnly = true)
                        Glass({ commentsFor = video.url }) {
                            Icon(Icons.AutoMirrored.Rounded.Comment, "Komentar")
                        }
                        SocialButton("saved", video, Icons.Rounded.BookmarkBorder, Icons.Rounded.Bookmark, "Simpan", iconOnly = true)
                        Glass({ Cloud.shared(video); share(ctx, video.url) }) {
                            Icon(TikTokShare, "Bagikan")
                        }
                    }
                } }
            }
            TopBar("Shorts")
            Box(Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(top = 8.dp, end = 20.dp)) {
                Glass({ menu = true }) { Icon(Icons.Rounded.MoreVert, "Menu") }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text("Deskripsi") }, { menu = false; desc = info })
                    listOf(0, 1080, 720, 480, 360, 144).forEach { q ->
                        DropdownMenuItem(
                            { Text(if (q == 0) "Resolusi Auto" else "Resolusi ${q}p") },
                            { menu = false; Prefs.quality = q; Prefs.save(); cap = capFor(ctx, q); attempt++ },
                            trailingIcon = { if (Prefs.quality == q) Icon(Icons.Rounded.Check, null) },
                        )
                    }
                }
            }
            if (shortsCache.isEmpty()) {
                val message = error
                if (message == null) CircularProgressIndicator(Modifier.align(Alignment.Center))
                else Box(Modifier.align(Alignment.Center)) { Notice(message, "Coba lagi") { error = null; attempt++ } }
            }
        }
    }
    desc?.let { DescriptionSheet(it) { desc = null } }
    commentsFor?.let { CommentsSheet(it) { commentsFor = null } }
}

// TextureView (lihat layout) agar video ikut terburamkan di belakang nav bar
@Composable
private fun ShortSurface(player: ExoPlayer) {
    AndroidView(
        factory = { LayoutInflater.from(it).inflate(R.layout.shorts_player, null) as PlayerView },
        modifier = Modifier.fillMaxSize(),
        onRelease = { it.player = null },
        update = { it.player = player },
    )
}
