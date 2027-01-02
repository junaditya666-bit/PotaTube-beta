package com.potatube.app

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.CompletableDeferred
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import com.google.firebase.auth.FirebaseAuthUserCollisionException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UserScreen(open: (String) -> Unit) {
    val me = Cloud.me
    val ctx = LocalContext.current
    var section by rememberSaveable { mutableStateOf("") }
    BackHandler(section.isNotEmpty()) { section = "" }
    var login by remember { mutableStateOf(false) }
    var pulling by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    // Segarkan data YouTube tiap tab ini dibuka
    LaunchedEffect(me?.uid, YtAccount.on) { Cloud.syncYoutube() }
    val names = mapOf(
        "history" to "Histori", "likes" to "Disukai", "later" to "Tonton nanti", "saved" to "Disimpan",
        "subs" to "Langganan", "friends" to "Teman", "settings" to "Pengaturan",
    )

    // Koleksi yang dibuka menjadi playlist (dipakai tombol loop satu playlist)
    fun openFrom(list: List<Video>, v: Video) {
        Playback.queue = list.map { it.url }
        open(v.url)
    }

    Column(Modifier.fillMaxSize()) {
        TopBar("Pengguna")
        // Tarik ke bawah: histori, disukai, tonton nanti, dan langganan diambil ulang dari YouTube.
        // Daftar di Firebase sudah tersinkron otomatis.
        PullToRefreshBox(
            pulling,
            {
                pulling = true
                scope.launch {
                    Cloud.syncYoutube()
                    delay(400) // tanpa YouTube selesai seketika; beri waktu indikator tampil lalu menutup
                    pulling = false
                }
            },
            Modifier.weight(1f).fillMaxWidth(),
        ) {
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 180.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (!Cloud.enabled) {
                    item { Notice("Akun belum aktif: pasang google-services.json (lihat PROGRESS.md), lalu build ulang.") }
                    item { SettingsCard() }
                } else if (me == null) {
                    item { LoginCard() }
                } else if (section.isEmpty()) {
                    item { ProfileHeader(me.uid, me.name, true) }
                    if (YtAccount.available) item { YoutubeCard { login = true } }
                    item {
                        val history = Cloud.library["history"].orEmpty()
                        Shelf("Histori  ›", history.take(15), { section = "history" }) { openFrom(history, it) }
                    }
                    item {
                        val collections = listOf("likes", "later", "saved").map { id ->
                            val list = Cloud.library[id].orEmpty()
                            Video(id, "${names[id]} • ${list.size}", thumb = list.firstOrNull()?.thumb)
                        }
                        Shelf("Koleksi", collections) { section = it.url }
                    }
                    items(listOf("subs", "friends", "settings")) { id ->
                        Glass({ section = id }, Modifier.fillMaxWidth()) { Text(names.getValue(id)) }
                    }
                    item {
                        Box(Modifier.fillMaxWidth(), Alignment.CenterEnd) {
                            androidx.compose.material3.TextButton({ Cloud.logout() }) { Text("Log out", color = Color.Red) }
                        }
                    }
                } else {
                    item { Glass({ section = "" }) { Text("‹  ${names[section]}") } }
                    val list = Cloud.library[section].orEmpty()
                    if (section == "settings") item { SettingsCard() }
                    else if (section == "friends") {
                        if (Cloud.friends.isEmpty()) item { Notice("Belum ada teman. Ketuk nama pengguna di obrolan, lalu pilih Profil.") }
                        else items(Cloud.friends) { FriendRow(it) }
                    }
                    else if (list.isEmpty()) item { Notice("Belum ada isi.") }
                    else if (section == "subs") items(list) { sub -> ChannelRow(sub) { openChannel(ctx, sub.url) } }
                    else items(list) { video -> VideoCard(video) { openFrom(list, video) } }
                }
            }
        }
    }
    if (login) YtLogin { login = false }
}

@Composable
private fun Shelf(title: String, list: List<Video>, onTitle: () -> Unit = {}, onClick: (Video) -> Unit) {
    Column {
        Text(title, Modifier.clickable(onClick = onTitle).padding(vertical = 6.dp), fontSize = 18.sp, fontWeight = FontWeight.Bold)
        if (list.isEmpty()) Text("Belum ada isi.")
        else LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(list) { v ->
                Column(Modifier.width(150.dp).clickable { onClick(v) }) {
                    AsyncImage(
                        v.thumb, null, Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(SubShape).glassSheen(18.dp, 0f).background(Color.Gray.copy(alpha = 0.3f)),
                        contentScale = ContentScale.Crop,
                    )
                    Text(v.title, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun ChannelRow(channel: Video, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().glass(18.dp).clickable(onClick = onClick).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        AsyncImage(channel.thumb, null, Modifier.size(44.dp).clip(CircleShape))
        Text(channel.title, Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
        Glass({ Cloud.toggle("subs", channel) }) { Text("Berhenti", fontSize = 13.sp) }
    }
}

@Composable
private fun LoginCard() {
    var name by rememberSaveable { mutableStateOf("") }
    var pass by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var reg by rememberSaveable { mutableStateOf(false) }
    var pass2 by rememberSaveable { mutableStateOf("") }
    BackHandler(reg) { reg = false }
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current

    fun submit(register: Boolean) {
        val user = name.trim().lowercase()
        if (!Regex("[a-z0-9_]{3,20}").matches(user) || pass.length < 6) {
            toast(ctx, "Username 3–20 huruf/angka/_ dan password minimal 6 karakter")
            return
        }
        busy = true
        scope.launch {
            try {
                if (register) Cloud.register(user, pass) else Cloud.login(user, pass)
            } catch (e: FirebaseAuthUserCollisionException) {
                toast(ctx, "Username sudah dipakai")
            } catch (e: Exception) {
                toast(ctx, if (register) "Gagal daftar: ${e.message}" else "Username atau password salah")
            }
            busy = false
        }
    }

    var waiting by remember { mutableStateOf<CompletableDeferred<Intent?>?>(null) }
    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        waiting?.complete(it.data)
    }

    fun google() {
        busy = true
        scope.launch {
            try {
                Cloud.loginGoogle(ctx) { sender ->
                    val answer = CompletableDeferred<Intent?>()
                    waiting = answer
                    consent.launch(IntentSenderRequest.Builder(sender).build())
                    answer.await()
                }
            } catch (e: Exception) {
                // Pesan asli ditampilkan: SHA-1 yang belum terdaftar sering muncul sebagai "dibatalkan"
                toast(ctx, "Login Google gagal: ${e.message}")
            }
            busy = false
        }
    }

    Column(
        Modifier.fillMaxWidth().clip(CardShape).background(MaterialTheme.colorScheme.surface).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(if (reg) "Daftar" else "Masuk", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("Username") }, singleLine = true, shape = SubShape)
        OutlinedTextField(
            pass, { pass = it }, Modifier.fillMaxWidth(), label = { Text("Password") }, singleLine = true, shape = SubShape,
            visualTransformation = PasswordVisualTransformation(),
        )
        if (reg) OutlinedTextField(
            pass2, { pass2 = it }, Modifier.fillMaxWidth(), label = { Text("Ulangi password") }, singleLine = true, shape = SubShape,
            visualTransformation = PasswordVisualTransformation(),
        )
        Cloud.accounts.forEach { (slot, user) ->
            Text("Kembali ke @$user", Modifier.clickable { Cloud.switchTo(slot) }.padding(4.dp), color = Color(0xFF1A73E8))
        }
        if (busy) Loading()
        else Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp), Alignment.CenterHorizontally) {
            Glass({ if (reg && pass != pass2) toast(ctx, "Password tidak sama") else submit(reg) }, active = true) {
                Text(if (reg) "Daftar" else "Masuk")
            }
            Glass({ google() }) { Text("Login dengan Google") }
            Text(
                if (reg) "Sudah punya akun? Masuk di sini." else "Tidak punya akun? Daftar disini.",
                Modifier.clickable { reg = !reg }.padding(8.dp), color = Color(0xFF1A73E8),
            )
        }
    }
}
