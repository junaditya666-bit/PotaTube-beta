package com.potatube.app

import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.activity.compose.BackHandler
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import android.app.PictureInPictureParams
import android.content.ComponentName
import android.os.Build
import android.os.Bundle
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.delay

var pendingVideo by mutableStateOf<String?>(null)

class MainActivity : ComponentActivity() {
    var inPip by mutableStateOf(false)
        private set
    private var autoPip = false
    private var controller: ListenableFuture<MediaController>? = null
    val player: ExoPlayer get() = (application as App).player

    // Ketukan notifikasi: langsung ke chat atau video terkait
    private fun route(i: android.content.Intent) {
        i.getStringExtra("room")?.let { dmTarget = it to i.getStringExtra("name").orEmpty() }
        i.getStringExtra("video")?.let { pendingVideo = it }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        route(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        if (savedInstanceState == null) route(intent)
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Beranda hanya di-refresh bila app benar-benar dihapus dari recents
        restoreFeed(applicationContext, savedInstanceState != null)
        // Menyambungkan controller membuat PlaybackService aktif (notifikasi + background play)
        controller = MediaController.Builder(this, SessionToken(this, ComponentName(this, PlaybackService::class.java))).buildAsync()
        addOnPictureInPictureModeChangedListener {
            inPip = it.isInPictureInPictureMode
            // Jendela PiP ditutup pengguna: hentikan suara
            if (!inPip && lifecycle.currentState == Lifecycle.State.CREATED) player.pause()
        }
        setContent {
            PotaTheme {
                // Warna latar pilihan pengguna (Pengaturan > Tampilan)
                MaterialTheme(colorScheme = MaterialTheme.colorScheme.copy(background = wallColor())) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        var splash by rememberSaveable { mutableStateOf(true) }
                        Root(this@MainActivity)
                        if (splash) Splash { splash = false }
                    }
                }
            }
        }
    }

    // Di background cukup audionya saja (hemat data dan baterai)
    private fun videoEnabled(on: Boolean) {
        player.trackSelectionParameters =
            player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, !on).build()
    }

    override fun onStart() {
        super.onStart()
        videoEnabled(!Playback.audioOnly)
    }

    override fun onStop() {
        super.onStop()
        if (!Prefs.background && !isChangingConfigurations) player.pause()
        videoEnabled(false)
    }

    override fun onDestroy() {
        controller?.let { MediaController.releaseFuture(it) }
        super.onDestroy()
    }

    fun setAutoPip(on: Boolean) {
        autoPip = on
        if (Build.VERSION.SDK_INT >= 31) setPictureInPictureParams(pipParams())
    }

    fun refreshPip() = setAutoPip(autoPip)

    private fun pipParams(): PictureInPictureParams {
        val size = player.videoSize
        val fits = size.height > 0 && size.width.toFloat() / size.height in 0.42f..2.38f
        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(if (fits) Rational(size.width, size.height) else Rational(16, 9))
        if (Build.VERSION.SDK_INT >= 31) builder.setAutoEnterEnabled(autoPip && Prefs.pip)
        return builder.build()
    }

    // Android 8-11: masuk PiP manual saat pengguna meninggalkan app
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (autoPip && Prefs.pip && Build.VERSION.SDK_INT < 31) enterPictureInPictureMode(pipParams())
    }
}

@Composable
fun Root(act: MainActivity) {
    val player = act.player
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var showPlayer by rememberSaveable { mutableStateOf(false) }
    var chat by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(dmTarget) { if (dmTarget != null) chat = true }
    // Prioritas terendah: tombol kembali di layar utama mengirim app ke latar, bukan menutupnya
    BackHandler { act.moveTaskToBack(true) }
    val morph = remember { Animatable(if (chat) 1f else 0f) }
    LaunchedEffect(chat) { morph.animateTo(if (chat) 1f else 0f, tween(480, easing = FastOutSlowInEasing)) }
    val chatShown by remember { derivedStateOf { chat || morph.value > 0f } }
    val swiping by remember { derivedStateOf { miniDrag != null } }
    SideEffect { chatOpen = chatShown }
    LaunchedEffect(goShorts) { if (goShorts) { tab = 1; goShorts = false } }
    Notifier()
    var playing by remember { mutableStateOf(player.isPlaying) }
    val backdrop = rememberGraphicsLayer()
    val open: (String) -> Unit = { url ->
        Playback.open(act.applicationContext, player, url)
        showPlayer = true
        chat = false
    }
    val closePlayer = {
        showPlayer = false
        if (tab == 1) player.pause()
    }

    LaunchedEffect(pendingVideo) { pendingVideo?.let { open(it); pendingVideo = null } }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    // PiP otomatis hanya saat layar pemutar terbuka dan video berjalan
    LaunchedEffect(showPlayer, chat, playing, channelPage) { act.setAutoPip(showPlayer && !chat && channelPage == null && playing) }

    SideEffect { previewOn = tab == 0 && !showPlayer && !chat && channelPage == null }
    // Catat titik sentuhan: asal animasi membesar saat video dibuka
    Box(Modifier.fillMaxSize().pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                val e = awaitPointerEvent(PointerEventPass.Initial)
                if (e.type == PointerEventType.Press) tapAt = e.changes.first().position
            }
        }
    }) {
        // Konten direkam ke layer agar bisa diburamkan di belakang nav bar
        Box(
            Modifier.fillMaxSize()
                .drawWithContent {
                    backdrop.record { this@drawWithContent.drawContent() }
                    drawLayer(backdrop)
                }
                .background(MaterialTheme.colorScheme.background)
                // Pendar hanya untuk latar bawaan; warna/media pilihan tampil bersih
                .then(if (Prefs.wallColor == 0 && Prefs.wallFile.isEmpty()) Modifier.glow() else Modifier),
        ) {
            Wallpaper(active = !showPlayer && !chat && channelPage == null && tab != 1)
            // Beranda tetap hidup (hanya disembunyikan) agar kapsul navbar tidak tersendat saat kembali
            val home by animateFloatAsState(if (tab == 0) 1f else 0f, tween(280), label = "home")
            Box(
                Modifier.fillMaxSize()
                    .layout { measurable, constraints ->
                        val placeable = measurable.measure(constraints)
                        layout(placeable.width, placeable.height) { if (home > 0f) placeable.place(0, 0) }
                    }
                    .graphicsLayer { alpha = home },
            ) { HomeScreen({ chat = true }, open) }
            Crossfade(tab, animationSpec = tween(280), label = "tab") { page ->
                when (page) {
                    1 -> ShortsScreen(active = !showPlayer && !chat && channelPage == null && tab == 1)
                    2 -> FunimeScreen()
                    3 -> UserScreen(open)
                    else -> Unit
                }
            }
        }
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Pratinjau tetap terpasang selama digeser ke atas, agar gesturnya tidak putus
            if (tab != 1 && (!showPlayer || swiping) && Playback.url != null) {
                val expand = { expandFromMini = true; showPlayer = true }
                if (Playback.audioOnly) MusicBar(player, backdrop, expand)
                else MiniPlayer(player, Modifier.align(Alignment.End).padding(end = 12.dp), expand)
            }
            LiquidNav(tab, backdrop) {
                if (it == 1) player.pause()
                tab = it
            }
        }
        if (showPlayer && Playback.url != null) PlayerScreen(act, onClose = closePlayer, onOpen = open)
        channelPage?.let { ChannelScreen(it) { v -> channelPage = null; open(v) } }
        if (chatShown) ChatMorph({ morph.value }) { ChatScreen(onClose = { chat = false }, onOpen = open) }
    }
}
