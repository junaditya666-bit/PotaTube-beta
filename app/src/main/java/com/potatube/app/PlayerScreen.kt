package com.potatube.app

import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Rect
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.material.icons.outlined.ThumbDown
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material.icons.rounded.ThumbDown
import androidx.compose.material.icons.rounded.ThumbUp
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.graphics.vector.ImageVector
import org.schabi.newpipe.extractor.stream.StreamInfo
import java.util.Locale
import android.text.Html
import android.icu.text.CompactDecimalFormat
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.NotificationsNone
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.WatchLater
import androidx.media3.common.C
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.layout.ContentScale
import android.view.LayoutInflater
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.zIndex
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.launch
import kotlin.math.pow
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Comment
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.takeWhile
import org.schabi.newpipe.extractor.stream.StreamInfoItem

var expandFromMini = false

/** Geseran jari pada pratinjau: 1 = masih pratinjau, 0 = layar penuh; null = tidak sedang digeser. */
var miniDrag by mutableStateOf<Float?>(null)

@Composable
fun VideoSurface(player: Player) {
    AndroidView(
        factory = { LayoutInflater.from(it).inflate(R.layout.shorts_player, null) as PlayerView },
        modifier = Modifier.fillMaxSize(),
        onRelease = { it.player = null },
        update = { it.player = player },
    )
}

@Composable
fun PlayerScreen(act: MainActivity, onClose: () -> Unit, onOpen: (String) -> Unit) {
    val url = Playback.url ?: return
    val info = Playback.info
    val player = act.player
    val view = LocalView.current
    val ctx = LocalContext.current
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val full = landscape || act.inPip
    var controls by remember { mutableStateOf(true) }
    var menu by remember { mutableStateOf(false) }
    var comments by remember { mutableStateOf(false) }
    var playing by remember { mutableStateOf(player.playWhenReady) }
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var scrub by remember { mutableStateOf<Float?>(null) }

    // 0 = layar penuh, 1 = sudah jadi pratinjau di kanan bawah
    // Dibuka dari pratinjau: putar balik animasi mengecil
    val fromMini = remember { expandFromMini.also { expandFromMini = false } }
    val pull = remember { Animatable(if (fromMini) 1f else 0f) }
    val backdrop = rememberBackdrop()
    val scope = rememberCoroutineScope()
    var root by remember { mutableStateOf(IntSize.Zero) }
    var home by remember { mutableStateOf(Offset.Zero) }
    val navInset = WindowInsets.navigationBars.getBottom(LocalDensity.current)
    val moving by remember { derivedStateOf { pull.value > 0f } }
    val prefs = remember { ctx.getSharedPreferences("player", 0) }
    var skip by remember { mutableIntStateOf(prefs.getInt("skip", 10)) }
    var more by remember { mutableStateOf(false) }
    var audioOnly by Playback::audioOnly
    var flash by remember { mutableIntStateOf(0) }
    var taps by remember { mutableIntStateOf(0) }
    LaunchedEffect(taps) {
        delay(600)
        flash = 0
    }
    fun jump(direction: Int) {
        player.seekTo((player.currentPosition + direction * skip * 1000L).coerceAtLeast(0L))
        flash = direction
        taps++
    }
    fun minimize() {
        scope.launch {
            pull.animateTo(1f, tween(480, easing = FastOutSlowInEasing))
            onClose()
        }
    }
    // Dari pratinjau: ikuti jari selama digeser, lalu tuntaskan; geseran terlalu pendek kembali jadi pratinjau
    LaunchedEffect(Unit) {
        if (!fromMini) return@LaunchedEffect
        val swiped = miniDrag != null
        snapshotFlow { miniDrag }.takeWhile { it != null }.collect { pull.snapTo(it!!) }
        if (swiped && pull.value > 0.75f) minimize() else pull.animateTo(0f, tween(480, easing = FastOutSlowInEasing))
    }

    LaunchedEffect(Unit) {
        while (true) {
            playing = player.playWhenReady && player.playbackState != Player.STATE_ENDED
            position = player.currentPosition
            duration = player.duration.coerceAtLeast(0L)
            view.keepScreenOn = player.isPlaying
            delay(250)
        }
    }
    LaunchedEffect(controls, playing, menu, scrub) {
        if (controls && playing && !menu && scrub == null) {
            delay(3500)
            controls = false
        }
    }
    val bars = WindowCompat.getInsetsController(act.window, view)
    LaunchedEffect(landscape) {
        if (landscape) bars.hide(WindowInsetsCompat.Type.systemBars()) else bars.show(WindowInsetsCompat.Type.systemBars())
    }
    DisposableEffect(Unit) {
        onDispose {
            view.keepScreenOn = false
            bars.show(WindowInsetsCompat.Type.systemBars())
            act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }
    BackHandler {
        if (landscape) {
            act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        } else {
            minimize()
        }
    }

    val base = if (full) Color.Black else MaterialTheme.colorScheme.background
    Surface(
        Modifier.fillMaxSize().onSizeChanged { root = it }.then(if (fromMini) Modifier else Modifier.growFrom(tapAt)),
        color = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onBackground,
    ) {
        Column(
            Modifier.fillMaxSize()
                .morphTo(base, { pull.value }) {
                    val w = miniW.dp.toPx()
                    val h = w * 9f / 16f
                    Rect(Offset(size.width - 12.dp.toPx() - w, size.height - navInset - 84.dp.toPx() - h), Size(w, h))
                }
                .then(if (full) Modifier else if (moving) Modifier.statusBarsPadding() else Modifier.glow().statusBarsPadding()),
        ) {
            Box(
                if (full) Modifier.fillMaxSize().background(Color.Black)
                else Modifier.fillMaxWidth().aspectRatio(16f / 9f).zIndex(1f)
                    .onGloballyPositioned { if (pull.value == 0f || home == Offset.Zero) home = it.positionInRoot() }
                    // Seluruh area video bisa ditarik ke bawah, termasuk di atas tombol
                    .pointerInput(Unit) {
                        detectVerticalDragGestures(
                            onDragEnd = { if (pull.value > 0.25f) minimize() else scope.launch { pull.animateTo(0f) } },
                            onDragCancel = { scope.launch { pull.animateTo(0f) } },
                        ) { change, dy ->
                            change.consume()
                            scope.launch { pull.snapTo((pull.value + dy / (size.height * 2.2f)).coerceIn(0f, 1f)) }
                        }
                    }
                    .graphicsLayer {
                        val p = pull.value.coerceIn(0f, 1f)
                        val mini = miniW.dp.toPx()
                        val k = 1f - p * (1f - mini / size.width)
                        transformOrigin = TransformOrigin(0f, 0f)
                        scaleX = k
                        scaleY = k
                        translationX = p * (root.width - 12.dp.toPx() - mini - home.x)
                        translationY = p * (root.height - navInset - 84.dp.toPx() - mini * 9f / 16f - home.y)
                        shape = RoundedCornerShape(24.dp.toPx() * p)
                        clip = p > 0f
                    }
                    .background(Color.Black),
            ) {
                Box(Modifier.matchParentSize().backdropSource(backdrop)) {
                VideoSurface(player)
                // Mode audio: track video dimatikan, tampilkan poster
                if (audioOnly) AsyncImage(info?.thumbnails?.best(), null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
                }
                Box(
                    Modifier.matchParentSize()
                        .background(Color.Black.copy(alpha = if (controls && !act.inPip && !moving) 0.4f else 0f))
                        // Ketuk 2x kiri/kanan untuk melompat, ketuk sekali untuk kontrol
                        .pointerInput(Unit) {
                            detectTapGestures(
                                onTap = { controls = !controls },
                                onDoubleTap = { at ->
                                    if (at.x < size.width * 0.4f) jump(-1) else if (at.x > size.width * 0.6f) jump(1)
                                },
                            )
                        },
                )
                if (flash != 0) Text(
                    if (flash < 0) "« $skip dtk" else "$skip dtk »",
                    Modifier.align(if (flash < 0) Alignment.CenterStart else Alignment.CenterEnd)
                        .padding(horizontal = 24.dp)
                        .background(Color.Black.copy(alpha = 0.6f), CircleShape)
                        .padding(14.dp),
                    color = Color.White,
                )
                if (info == null && Playback.error == null) CircularProgressIndicator(Modifier.align(Alignment.Center))
                Playback.error?.let {
                    Text(it, Modifier.align(Alignment.TopCenter).padding(top = 52.dp, start = 16.dp, end = 16.dp), color = Color.White, textAlign = TextAlign.Center)
                }
                if (controls && !act.inPip && !moving) CompositionLocalProvider(LocalBackdrop provides backdrop) { Dark {
                    Row(Modifier.align(Alignment.TopStart).fillMaxWidth().padding(8.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                        LiquidIconButton({ minimize() }) { Icon(Icons.Rounded.KeyboardArrowDown, "Kecilkan") }
                        Spacer(Modifier.weight(1f))
                        Box {
                            Glass({ menu = true }) { Text((if (Playback.auto) "Auto " else "") + (Playback.quality?.let { "${it.height}p" } ?: ""), color = Color.White) }
                            DropdownMenu(menu, { menu = false }) {
                                DropdownMenuItem({ Text("Auto") }, { menu = false; Playback.useAuto(act.applicationContext, player) })
                                info?.qualities()?.forEach { choice ->
                                    DropdownMenuItem({ Text("${choice.height}p") }, {
                                        menu = false
                                        Playback.changeQuality(act.applicationContext, player, choice)
                                    })
                                }
                            }
                        }
                        LiquidIconButton({
                            audioOnly = !audioOnly
                            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, audioOnly).build()
                            Playback.applyLoop(player)
                        }) { Icon(if (audioOnly) Icons.Rounded.MusicNote else Icons.Rounded.Videocam, "Mode audio atau video") }
                        Box {
                            LiquidIconButton({ more = true }) { Icon(Icons.Rounded.MoreVert, "Pengaturan") }
                            DropdownMenu(more, { more = false }) {
                                Text("Ketuk 2x melompat", Modifier.padding(horizontal = 12.dp), fontSize = 12.sp)
                                listOf(10, 15, 20, 30, 60).forEach { seconds ->
                                    DropdownMenuItem(
                                        { Text("$seconds detik") },
                                        {
                                            skip = seconds
                                            prefs.edit().putInt("skip", seconds).apply()
                                            more = false
                                        },
                                        trailingIcon = { if (seconds == skip) Icon(Icons.Rounded.Check, null) },
                                    )
                                }
                            }
                        }
                    }
                    Row(
                        Modifier.align(Alignment.Center),
                        horizontalArrangement = Arrangement.spacedBy(28.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        LiquidIconButton({ jump(-1) }) { Icon(if (skip == 10) Icons.Rounded.Replay10 else Icons.Rounded.FastRewind, "Mundur") }
                        Glass({
                            if (player.playbackState == Player.STATE_ENDED) {
                                player.seekTo(0)
                                player.play()
                            } else if (player.playWhenReady) {
                                player.pause()
                            } else {
                                player.play()
                            }
                        }) { Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, "Putar atau jeda", Modifier.size(32.dp)) }
                        LiquidIconButton({ jump(1) }) { Icon(if (skip == 10) Icons.Rounded.Forward10 else Icons.Rounded.FastForward, "Maju") }
                    }
                    Column(Modifier.align(Alignment.BottomCenter).padding(horizontal = 14.dp)) {
                        val shown = scrub?.let { (it * duration).toLong() } ?: position
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("${clock(shown / 1000)} / ${clock(duration / 1000)}", Modifier.weight(1f), fontSize = 12.sp)
                            // Satu tombol bergilir: mati, satu playlist, satu lagu
                            if (audioOnly) {
                                LiquidIconButton({
                                    Playback.loop = (Playback.loop + 1) % 3
                                    Playback.applyLoop(player)
                                    toast(ctx, listOf("Loop mati", "Loop satu playlist", "Loop satu lagu")[Playback.loop])
                                }) {
                                    Icon(
                                        if (Playback.loop == 2) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                                        "Mode loop",
                                        tint = if (Playback.loop == 0) Color.White.copy(alpha = 0.5f) else MaterialTheme.colorScheme.primary,
                                    )
                                }
                                Spacer(Modifier.width(8.dp))
                            }
                            LiquidIconButton({
                                act.requestedOrientation =
                                    if (landscape) ActivityInfo.SCREEN_ORIENTATION_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                            }) {
                                Icon(if (landscape) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen, "Layar penuh")
                            }
                        }
                        PillSlider(
                            scrub ?: if (duration > 0) position.toFloat() / duration else 0f,
                            onChange = { scrub = it },
                            onDone = {
                                scrub?.let { player.seekTo((it * duration).toLong()) }
                                scrub = null
                            },
                        )
                    }
                } }
            }
            if (!full) LazyColumn(
                // Sama seperti isi chat: ikut ke tengah kotak lalu memudar
                modifier = Modifier.graphicsLayer {
                    val p = pull.value.coerceIn(0f, 1f)
                    val w = miniW.dp.toPx()
                    translationX = p * (root.width / 2f - 12.dp.toPx() - w / 2)
                    translationY = p * (root.height / 2f - navInset - 84.dp.toPx() - w * 9f / 32f)
                    alpha = ((0.8f - p) / 0.6f).coerceIn(0f, 1f)
                },
                contentPadding = PaddingValues(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (info != null) {
                    val video = Video(url, info.name, info.uploaderName.orEmpty(), info.uploaderUrl.orEmpty(), info.thumbnails.best())
                    val channel = Video(video.channelUrl, video.channel, video.channel, video.channelUrl, info.uploaderAvatars.best())
                    item { WatchInfo(info, video, channel) { comments = true } }
                    item { Text("Selanjutnya", fontSize = 18.sp, fontWeight = FontWeight.Bold) }
                    items(info.relatedItems.filterIsInstance<StreamInfoItem>().map { it.video() }) { next ->
                        VideoCard(next) { onOpen(next.url) }
                    }
                }
            }
        }
    }
    if (comments) CommentsSheet(url) { comments = false }
}

@Composable
fun MiniPlayer(player: ExoPlayer, modifier: Modifier = Modifier, onExpand: () -> Unit) {
    var playing by remember { mutableStateOf(player.playWhenReady) }
    var progress by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        while (true) {
            playing = player.playWhenReady
            progress = if (player.duration > 0) player.currentPosition.toFloat() / player.duration else 0f
            delay(300)
        }
    }
    val screen = LocalConfiguration.current.smallestScreenWidthDp // sisi pendek: jarak geser tetap wajar saat lanskap
    // Pratinjau dilepas dari layar di tengah geseran (mis. pindah tab): akhiri geseran
    DisposableEffect(Unit) { onDispose { miniDrag = null } }
    Box(
        modifier
            // Tetap terpasang tapi tak terlihat selama digeser: pemutar penuh yang menggambar videonya
            .graphicsLayer { alpha = if (miniDrag == null) 1f else 0f }
            .size(miniW.dp, (miniW * 9f / 16f).dp).glassShadow(12.dp).clip(RoundedCornerShape(12.dp)).glassSheen(12.dp, 0f).background(Color.Black)
            // Geser ke atas: membesar mengikuti jari ke layar nonton, kebalikan tarik-ke-bawah
            .pointerInput(screen) {
                val travel = screen.dp.toPx() * 9f / 16f * 2.2f // jarak yang sama dengan tarik-ke-bawah
                detectVerticalDragGestures(
                    onDragEnd = { miniDrag = null },
                    onDragCancel = { miniDrag = null },
                ) { change, dy ->
                    val from = miniDrag
                    if (from == null && dy >= 0f) return@detectVerticalDragGestures
                    change.consume()
                    miniDrag = ((from ?: 1f) + dy / travel).coerceIn(0f, 1f)
                    if (from == null) onExpand()
                }
            },
    ) {
        val backdrop = rememberBackdrop()
        Box(Modifier.matchParentSize().backdropSource(backdrop)) { VideoSurface(player) }
        val max = LocalConfiguration.current.screenWidthDp - 24f
        val haptic = LocalView.current
        // Tahan lalu geser: ke kiri/atas membesar, ke kanan/bawah mengecil
        Box(Modifier.matchParentSize().clickable(onClick = onExpand).pointerInput(max) {
            detectDragGesturesAfterLongPress(onDragStart = { haptic.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS) }) { change, drag ->
                change.consume()
                miniW = (miniW - (drag.x + drag.y) / density).coerceIn(160f, max)
            }
        })
        CompositionLocalProvider(LocalBackdrop provides backdrop) {
        LiquidIconButton({ if (player.playWhenReady) player.pause() else player.play() }, Modifier.align(Alignment.TopStart).padding(6.dp)) {
            Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, "Putar atau jeda", tint = Color.White)
        }
        LiquidIconButton({ Playback.stop(player) }, Modifier.align(Alignment.TopEnd).padding(6.dp)) {
            Icon(Icons.Rounded.Close, "Tutup pemutar", tint = Color.White)
        }
        }
        Box(Modifier.align(Alignment.BottomStart).fillMaxWidth(progress.coerceIn(0f, 1f)).height(2.dp).background(Color.Red))
    }
}

@Composable
private fun WatchInfo(info: StreamInfo, video: Video, channel: Video, onComments: () -> Unit) {
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("player", 0) }
    val id = "dislike_" + Cloud.key(video.url)
    var disliked by remember(id) { mutableStateOf(prefs.getBoolean(id, false)) }
    var desc by remember(id) { mutableStateOf(false) }
    var more by remember { mutableStateOf(false) }
    var chat by remember { mutableStateOf(false) }
    var top by remember(id) { mutableStateOf<Pair<Int, Comment?>?>(null) }
    var failed by remember(id) { mutableStateOf(false) }
    LaunchedEffect(id) { runCatching { Yt.topComment(video.url) }.onSuccess { top = it }.onFailure { failed = true } }
    val liked = Cloud.has("likes", video.url)
    val subbed = Cloud.has("subs", channel.url)
    val short = remember { CompactDecimalFormat.getInstance(Locale.forLanguageTag("id"), CompactDecimalFormat.CompactStyle.SHORT) }
    fun signedIn(action: () -> Unit) { if (Cloud.me == null) toast(ctx, "Masuk dulu di tab Pengguna") else action() }
    fun dislike(value: Boolean) { disliked = value; prefs.edit().putBoolean(id, value).apply() }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(Modifier.fillMaxWidth().clickable { desc = true }) {
            Text(info.name, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                "${channel.title}  ${short.format(info.viewCount.coerceAtLeast(0))} x ditonton  ${short.format(info.likeCount.coerceAtLeast(0))} suka  ${info.textualUploadDate.orEmpty()}  …selengkapnya",
                fontSize = 12.sp, maxLines = 2,
            )
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
            AsyncImage(channel.thumb, "Profil channel", Modifier.size(38.dp).clip(CircleShape).clickable { openChannel(ctx, channel.url) })
            Glass({ signedIn { Cloud.toggle("subs", channel) } }, active = subbed) { Text(if (subbed) "Disubscribe" else "Subscribe", fontSize = 13.sp) }
            SocialButton("bell", channel, Icons.Rounded.NotificationsNone, Icons.Rounded.NotificationsActive, "Lonceng", iconOnly = true)
            Act(if (liked) Icons.Rounded.ThumbUp else Icons.Outlined.ThumbUp, "Suka") {
                signedIn { if (!liked) dislike(false); Cloud.toggle("likes", video) }
            }
            Act(if (disliked) Icons.Rounded.ThumbDown else Icons.Outlined.ThumbDown, "Tidak suka") {
                if (!disliked && liked) Cloud.toggle("likes", video)
                dislike(!disliked)
            }
            Act(Icons.Rounded.Share, "Bagikan") { share(ctx, video.url) }
            Box {
                Act(Icons.Rounded.MoreVert, "Lainnya") { more = true }
                DropdownMenu(more, { more = false }) {
                    listOf("saved" to "Simpan", "later" to "Tonton nanti").forEach { (kind, label) ->
                        DropdownMenuItem(
                            { Text(label) }, { more = false; signedIn { Cloud.toggle(kind, video) } },
                            trailingIcon = { if (Cloud.has(kind, video.url)) Icon(Icons.Rounded.Check, null) },
                        )
                    }
                    DropdownMenuItem({ Text("Kirim ke chat") }, { more = false; signedIn { chat = true } })
                }
                SendToChat(video, chat) { chat = false }
            }
        }
        Column(
            Modifier.fillMaxWidth().clip(SubShape).background(MaterialTheme.colorScheme.surfaceVariant)
                .clickable(onClick = onComments).padding(12.dp),
            Arrangement.spacedBy(8.dp),
        ) {
            val count = top?.first?.takeIf { it >= 0 }?.let { short.format(it.toLong()) }.orEmpty()
            Text("Komentar $count", fontWeight = FontWeight.Bold)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Avatar(top?.second?.name.orEmpty(), top?.second?.avatar, top?.second?.channel, 28.dp)
                val text = top?.let { Html.fromHtml(it.second?.text.orEmpty(), Html.FROM_HTML_MODE_COMPACT).toString().trim() }
                Text(
                    if (failed) "Komentar gagal dimuat" else if (text == null) "Memuat komentar…" else text.ifEmpty { "Belum ada komentar" },
                    fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
    if (desc) DescriptionSheet(info) { desc = false }
}

@Composable
private fun Act(icon: ImageVector, label: String, onClick: () -> Unit) {
    Box(Modifier.size(38.dp).clip(CircleShape).clickable(onClick = onClick), Alignment.Center) { Icon(icon, label) }
}

@Composable
private fun SendToChat(video: Video, open: Boolean, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var contacts by remember { mutableStateOf(emptyList<Pair<String, String>>()) }
    DisposableEffect(open) {
        val registration = if (open) Cloud.dms { contacts = it } else null
        onDispose { registration?.remove() }
    }
    DropdownMenu(open, onDismiss) {
        fun send(path: String) {
            Cloud.send(path, "Tonton video ini", video)
            onDismiss()
            toast(ctx, "Terkirim")
        }
        DropdownMenuItem({ Text("Global Chat") }, { send("global") })
        contacts.forEach { (room, name) -> DropdownMenuItem({ Text("@$name") }, { send("dms/$room/messages") }) }
    }
}
