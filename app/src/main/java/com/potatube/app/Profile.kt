package com.potatube.app

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.view.LayoutInflater
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil3.compose.AsyncImage
import kotlinx.coroutines.launch

object Prefs {
    private lateinit var store: SharedPreferences
    var background by mutableStateOf(true)
    var pip by mutableStateOf(true)
    var history by mutableStateOf(true)
    var quality by mutableIntStateOf(0)
    // Tampilan
    var wallColor by mutableIntStateOf(0)
    var wallFile by mutableStateOf("")
    var wallVideo by mutableStateOf(false)
    var wallBlur by mutableFloatStateOf(0f)

    fun init(ctx: Context) {
        store = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
        background = store.getBoolean("background", true)
        pip = store.getBoolean("pip", true)
        history = store.getBoolean("history", true)
        quality = store.getInt("quality", 0)
        wallColor = store.getInt("wallColor", 0)
        wallFile = store.getString("wallFile", "").orEmpty()
        wallVideo = store.getBoolean("wallVideo", false)
        wallBlur = store.getFloat("wallBlur", 0f)
    }

    fun save() = store.edit().putBoolean("background", background).putBoolean("pip", pip)
        .putBoolean("history", history).putInt("quality", quality)
        .putInt("wallColor", wallColor).putString("wallFile", wallFile)
        .putBoolean("wallVideo", wallVideo).putFloat("wallBlur", wallBlur).apply()
}

@Composable
fun ProfileHeader(uid: String, name: String, editable: Boolean) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var profile by remember(uid) { mutableStateOf(Profile()) }
    var busy by remember { mutableStateOf(false) }
    DisposableEffect(uid) {
        val listener = Cloud.watchProfile(uid) { profile = it }
        onDispose { listener.remove() }
    }
    fun upload(uri: Uri?, avatar: Boolean) {
        if (uri == null) return
        busy = true
        scope.launch {
            runCatching { Cloud.upload(ctx.applicationContext, uri, avatar) }
                .onFailure { toast(ctx, "Gagal unggah: ${it.message}") }
            busy = false
        }
    }
    val pickPhoto = rememberLauncherForActivityResult(PickVisualMedia()) { upload(it, true) }
    val pickCover = rememberLauncherForActivityResult(PickVisualMedia()) { upload(it, false) }
    val surface = MaterialTheme.colorScheme.surface

    val cover = rememberBackdrop()
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.fillMaxWidth().height(210.dp).clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))) {
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant).backdropSource(cover)) {
                if (profile.video > 0) CoverVideo(uid, profile)
                else profile.cover?.let { AsyncImage(it, "Sampul", Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
            }
            // Fade bawah, sekaligus area ketuk untuk mengganti sampul
            Box(
                Modifier.fillMaxSize()
                    .background(Brush.verticalGradient(0.5f to Color.Transparent, 1f to MaterialTheme.colorScheme.background))
            )
            if (editable) CompositionLocalProvider(LocalBackdrop provides cover) {
                Glass({ if (!busy) pickCover.launch(PickVisualMediaRequest(PickVisualMedia.ImageAndVideo)) }, Modifier.align(Alignment.TopEnd).padding(10.dp)) {
                    Text("Ubah background", color = Color.White, fontSize = 12.sp)
                }
            }
            Box(
                Modifier.align(Alignment.BottomCenter).padding(bottom = 6.dp).size(100.dp).clip(CircleShape)
                    .background(surface).border(3.dp, Color.White, CircleShape)
                    .clickable(enabled = editable && !busy) { pickPhoto.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) },
                Alignment.Center,
            ) {
                val photo = profile.photo
                if (photo != null) AsyncImage(photo, "Foto profil", Modifier.fillMaxSize().clip(CircleShape), contentScale = ContentScale.Crop)
                else Text(name.take(1).uppercase(), fontSize = 40.sp, fontWeight = FontWeight.Bold)
            }
            if (busy) CircularProgressIndicator(Modifier.align(Alignment.Center))
        }
        // Ketuk username untuk berpindah akun
        var switcher by remember { mutableStateOf(false) }
        Box {
            Text(
                if (editable) "@$name ▾" else "@$name",
                Modifier.clickable(enabled = editable) { switcher = true }.padding(8.dp),
                fontSize = 22.sp, fontWeight = FontWeight.Bold,
            )
            DropdownMenu(switcher, { switcher = false }) {
                Cloud.accounts.forEach { (slot, user) ->
                    DropdownMenuItem(
                        { Text("@$user") }, { switcher = false; Cloud.switchTo(slot) },
                        trailingIcon = { if (user == name) Icon(Icons.Rounded.Check, null) },
                    )
                }
                DropdownMenuItem({ Text("+ Login dengan akun lain") }, { switcher = false; Cloud.addAccount() })
            }
        }
    }
}

@Composable
private fun CoverVideo(uid: String, profile: Profile) {
    val ctx = LocalContext.current
    val exo = remember { ExoPlayer.Builder(ctx).build().apply { volume = 0f; repeatMode = Player.REPEAT_MODE_ALL } }
    DisposableEffect(Unit) { onDispose { exo.release() } }
    LaunchedEffect(uid, profile.version) {
        runCatching { Cloud.coverFile(ctx.cacheDir, uid, profile) }.onSuccess {
            exo.setMediaItem(MediaItem.fromUri(Uri.fromFile(it)))
            exo.prepare()
            exo.play()
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { exo.pause() }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { exo.play() }
    AndroidView(
        factory = {
            val view = LayoutInflater.from(it).inflate(R.layout.shorts_player, null) as PlayerView
            view.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_ZOOM)
            view.player = exo
            view
        },
        modifier = Modifier.fillMaxSize(),
        onRelease = { it.player = null },
    )
}

/** Nama pengguna: ketuk, lalu pilih Profil. */
@Composable
fun UserName(uid: String, name: String) {
    var menu by remember { mutableStateOf(false) }
    var profile by remember { mutableStateOf(false) }
    var photo by remember(uid) { mutableStateOf<ByteArray?>(null) }
    LaunchedEffect(uid) { photo = runCatching { Cloud.photo(uid) }.getOrNull() }
    val scope = rememberCoroutineScope()
    Box {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.size(28.dp).clip(CircleShape).background(Color.Gray).clickable { menu = true }, Alignment.Center) {
                if (photo != null) AsyncImage(photo, "Foto profil", Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                else Text(name.take(1).uppercase(), color = Color.White)
            }
            Text("@$name", color = MaterialTheme.colorScheme.primary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        }
        DropdownMenu(menu, { menu = false }) {
            DropdownMenuItem(text = { Text("Profil") }, onClick = { menu = false; profile = true })
            if (Cloud.me?.uid != uid) DropdownMenuItem(text = { Text("Whisper") }, onClick = {
                menu = false
                scope.launch { runCatching { Cloud.openDm(name) }.getOrNull()?.let { dmTarget = it } }
            })
        }
    }
    if (profile) Dialog(onDismissRequest = { profile = false }) {
        Column(
            Modifier.clip(CardShape).background(MaterialTheme.colorScheme.background).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            ProfileHeader(uid, name, false)
            val me = Cloud.me
            if (me != null && me.uid != uid) {
                val friend = Cloud.friends.firstOrNull { it.uid == uid }
                if (friend == null) Glass({ Cloud.addFriend(uid, name) }, active = true) { Text("Tambah teman") }
                else FriendActions(friend)
            }
        }
    }
}

@Composable
private fun FriendActions(f: Friend) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!f.ok && f.incoming) Glass({ Cloud.accept(f) }, active = true) { Text("Terima") }
        Glass({ Cloud.unfriend(f) }) { Text(if (f.ok) "Hapus teman" else if (f.incoming) "Tolak" else "Batalkan") }
    }
}

@Composable
fun FriendRow(f: Friend) {
    Row(
        Modifier.fillMaxWidth().glass(18.dp).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            UserName(f.uid, f.name)
            Text(if (f.ok) "Teman" else if (f.incoming) "Ingin berteman" else "Menunggu diterima", fontSize = 12.sp)
        }
        FriendActions(f)
    }
}

@Composable
fun SettingsCard() {
    val ctx = LocalContext.current
    var group by rememberSaveable { mutableStateOf("") }
    Column(
        Modifier.fillMaxWidth().clip(CardShape)
            .background(MaterialTheme.colorScheme.surface.copy(alpha = if (Prefs.wallFile.isEmpty()) 1f else 0.8f))
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("Pengaturan", fontSize = 20.sp, fontWeight = FontWeight.Bold)
        SettingsGroup("Pemutaran", group == "play", { group = if (group == "play") "" else "play" }) {
            Option("Putar di latar belakang", Prefs.background) { Prefs.background = it }
            Option("Picture-in-Picture otomatis", Prefs.pip) { Prefs.pip = it; (ctx as? MainActivity)?.refreshPip() }
            Option("Simpan riwayat tonton", Prefs.history) { Prefs.history = it }
            Text("Kualitas video default")
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(0, 360, 480, 720, 1080).forEach {
                    Glass({ Prefs.quality = it; Prefs.save() }, active = Prefs.quality == it) { Text(if (it == 0) "Auto" else "${it}p") }
                }
            }
            if (Cloud.me != null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Glass({ Cloud.clearHistory(); toast(ctx, "Riwayat dihapus") }) { Text("Hapus riwayat") }
            }
        }
        SettingsGroup("Tampilan", group == "look", { group = if (group == "look") "" else "look" }) { AppearanceOptions() }
    }
}

/** Tombol grup yang membuka/menutup isinya, seperti folder di DynaLock. */
@Composable
private fun SettingsGroup(title: String, open: Boolean, toggle: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Glass(toggle, Modifier.fillMaxWidth(), active = open) {
        Text(title, Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
        Text(if (open) "▾" else "▸")
    }
    AnimatedVisibility(open) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}

@Composable
private fun Option(label: String, on: Boolean, change: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(on, { change(it); Prefs.save() })
    }
}
