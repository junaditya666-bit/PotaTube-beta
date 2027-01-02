package com.potatube.app

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth

private const val LOGIN = "https://accounts.google.com/ServiceLogin?service=youtube&hl=id&continue=" +
    "https%3A%2F%2Fwww.youtube.com%2Fsignin%3Faction_handle_signin%3Dtrue%26app%3Ddesktop%26next%3Dhttps%253A%252F%252Fwww.youtube.com%252F"

// Sesi login (uid + waktu masuk) yang sudah dibukakan halaman login otomatis
private var asked: String? = null

// Tiap akun punya instance Firebase sendiri: ambil sesi terbaru milik akun aktif
private fun currentUser(context: Context) = FirebaseApp.getApps(context)
    .mapNotNull { FirebaseAuth.getInstance(it).currentUser }
    .filter { it.uid == Cloud.me?.uid }
    .maxByOrNull { it.metadata?.lastSignInTimestamp ?: 0L }

/**
 * Akun Google: halaman login YouTube dibuka otomatis setiap login baru (dan sekali tiap app dibuka bila belum masuk).
 * Kartu ini hanya tampil bila login itu ditutup, gagal, atau sesinya berakhir.
 */
@Composable
fun YoutubeCard(onLogin: () -> Unit) {
    val user = currentUser(LocalContext.current)
    val session = "${user?.uid}:${user?.metadata?.lastSignInTimestamp}"
    val on = YtAccount.on
    LaunchedEffect(session, on) {
        if (!on && asked != session) {
            asked = session
            onLogin()
        }
    }
    if (on && YtAccount.problem == null) return
    Column(Modifier.fillMaxWidth().glass(18.dp).padding(16.dp), Arrangement.spacedBy(8.dp)) {
        Text(if (on) "Akun YouTube bermasalah" else "Login Google belum selesai", fontWeight = FontWeight.Bold)
        Text("Selesaikan login di halaman Google agar memakai akun YouTube-mu. Sesinya hanya disimpan di HP ini.", fontSize = 13.sp)
        YtAccount.problem?.let { Text(it.replace("hubungkan", "login"), color = Color.Red, fontSize = 13.sp) }
        Glass(onLogin, active = true) { Text(if (on) "Login ulang" else "Lanjutkan login") }
    }
}

/** Login Google di WebView. Setelah tiba di youtube.com, cookie sesi diambil lalu WebView dibersihkan. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun YtLogin(onClose: () -> Unit) {
    var web by remember { mutableStateOf<WebView?>(null) }
    val context = LocalContext.current
    // Email diisikan dari akun yang baru dipilih, jadi tidak perlu diketik lagi
    val start = remember { LOGIN + currentUser(context)?.email?.let { "&Email=" + Uri.encode(it) }.orEmpty() }
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
        BackHandler {
            val page = web
            if (page != null && page.canGoBack()) page.goBack() else onClose()
        }
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.statusBarsPadding().navigationBarsPadding().imePadding()) {
                Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    LiquidIconButton(onClose) { Icon(Icons.Rounded.Close, "Tutup") }
                    Text("Login Google", Modifier.padding(horizontal = 12.dp), fontWeight = FontWeight.Bold)
                }
                AndroidView(
                    factory = { ctx ->
                        WebView(ctx).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            // Halaman login Google menolak WebView bawaan (ciri "; wv)" di User-Agent); disamarkan jadi Chrome biasa agar lolos & autofill email/password Android bisa jalan
                            settings.userAgentString = settings.userAgentString.replace("; wv)", ")")
                            var done = false
                            webViewClient = object : WebViewClient() {
                                override fun onPageFinished(view: WebView, url: String) {
                                    if (done || !url.startsWith("https://www.youtube.com") && !url.startsWith("https://m.youtube.com")) return
                                    val cookie = CookieManager.getInstance().getCookie("https://www.youtube.com").orEmpty()
                                    if ("SAPISID" !in cookie) return
                                    done = true
                                    CookieManager.getInstance().removeAllCookies(null)
                                    Cloud.youtube(cookie)
                                    onClose()
                                }
                            }
                            web = this
                            // Sisa sesi akun lain dibuang dulu
                            CookieManager.getInstance().removeAllCookies { loadUrl(start) }
                        }
                    },
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    onRelease = { it.destroy() },
                )
            }
        }
    }
}
