package com.potatube.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInAccount
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.common.api.ApiException
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

/**
 * Masuk dengan akun Google lewat Firebase Auth yang sudah dipakai aplikasi.
 *
 * Kunci OAuth BELUM dipasang: Client ID diambil dari properti Gradle
 * `GOOGLE_WEB_CLIENT_ID` (di gradle.properties / local.properties), sehingga
 * kunci tidak pernah masuk ke repo GitHub. Selama kunci kosong, tombol Google
 * hanya memunculkan pesan bahwa kunci belum dipasang — aplikasi tetap jalan.
 */
object GoogleLogin {
    /** true bila kunci OAuth sudah dipasang saat build. */
    val ready: Boolean get() = BuildConfig.GOOGLE_WEB_CLIENT_ID.isNotBlank()

    private fun options(ctx: Context): GoogleSignInOptions {
        val builder = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
            .requestEmail()
            .requestProfile()
        if (ready) builder.requestIdToken(BuildConfig.GOOGLE_WEB_CLIENT_ID)
        return builder.build()
    }

    private fun client(ctx: Context) = GoogleSignIn.getClient(ctx, options(ctx))

    fun intent(ctx: Context): Intent = client(ctx).signInIntent

    /** @return akun Google, atau null bila pengguna membatalkan. */
    fun fromIntent(data: Intent?): GoogleSignInAccount? =
        GoogleSignIn.getSignedInAccountFromIntent(data).getResult(ApiException::class.java)

    /** Tukarkan akun Google menjadi sesi Firebase Auth. */
    suspend fun signIn(account: GoogleSignInAccount): FirebaseUser {
        val credential = GoogleAuthProvider.getCredential(account.idToken, null)
        return FirebaseAuth.getInstance().signInWithCredential(credential).await().user!!
    }

    fun signOut(ctx: Context) {
        runCatching { client(ctx).signOut() }
        runCatching { FirebaseAuth.getInstance().signOut() }
    }
}

/** Tombol "Masuk dengan Google" di kartu login. */
@Composable
fun GoogleButton(busy: Boolean, onBusy: (Boolean) -> Unit, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val account = runCatching { GoogleLogin.fromIntent(result.data) }.getOrNull()
        if (account == null) {
            toast(ctx, "Login Google dibatalkan")
            return@rememberLauncherForActivityResult
        }
        onBusy(true)
        scope.launch {
            try {
                GoogleLogin.signIn(account)
                onDone()
            } catch (e: Exception) {
                toast(ctx, "Login Google gagal: ${e.message}")
            } finally {
                onBusy(false)
            }
        }
    }
    Glass({
        if (busy) return@Glass
        if (!GoogleLogin.ready) {
            toast(ctx, "Kunci Google belum dipasang. Isi GOOGLE_WEB_CLIENT_ID di gradle.properties lalu build ulang.")
            return@Glass
        }
        launcher.launch(GoogleLogin.intent(ctx))
    }, active = true) {
        Box(Modifier.size(16.dp).clip(CircleShape).background(Color(0xFF1A73E8)))
        Text(if (busy) "Menghubungkan…" else "Masuk dengan Google", fontWeight = FontWeight.Medium)
    }
}

/**
 * KEAMANAN STANDAR YANG BERJALAN DI LATAR BELAKANG untuk akun Google pengguna.
 * Berjalan otomatis di Application.onCreate tanpa interaksi pengguna:
 *
 *  1. Token Google tidak pernah disimpan aplikasi: sesi ditangani Firebase Auth
 *     di penyimpanan sistem; aplikasi hanya menyimpan UID dan nama tampilan.
 *  2. Cek integritas penanda tangan APK: bila sertifikat penanda tangan aplikasi
 *     berbeda dari yang resmi (APK hasil modifikasi), sesi Google langsung
 *     diakhiri agar token tidak dipakai aplikasi palsu.
 *  3. Cek flag debuggable: build yang masih debuggable tidak membawa sesi Google
 *     (APK rilis di repo ini memakai isDebuggable = false, jadi tidak terpengaruh).
 */
object Guard {
    /**
     * Sidik jari SHA-256 sertifikat resmi. Dibiarkan kosong sampai kunci diberikan:
     * selama kosong, pemeriksaan tanda tangan tidak memblokir sesi.
     */
    private const val OFFICIAL_SHA256 = ""

    /** @return true bila sesi Google aman dipakai di perangkat ini. */
    fun sessionAllowed(ctx: Context): Boolean = !tampered(ctx) && !debuggable(ctx)

    /** Jalankan pemeriksaan; cabut sesi bila terdeteksi tidak aman. */
    fun enforce(ctx: Context) {
        if (!sessionAllowed(ctx)) runCatching { GoogleLogin.signOut(ctx) }
    }

    private fun debuggable(ctx: Context): Boolean =
        (ctx.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0

    /** Bandingkan sidik jari sertifikat penanda tangan dengan yang resmi. */
    private fun tampered(ctx: Context): Boolean {
        val expected = OFFICIAL_SHA256
        if (expected.isBlank()) return false // belum dikonfigurasi: tidak memblokir
        return runCatching { fingerprint(ctx) != expected }.getOrDefault(true)
    }

    private fun fingerprint(ctx: Context): String {
        val pm = ctx.packageManager
        val signatures: Array<*> = if (Build.VERSION.SDK_INT >= 28) {
            val info = pm.getPackageInfo(ctx.packageName, android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES)
            info.signingInfo?.apkContentsSigners ?: emptyArray()
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(ctx.packageName, android.content.pm.PackageManager.GET_SIGNATURES).signatures ?: emptyArray()
        }
        val cert = signatures.firstOrNull() as? android.content.pm.Signature ?: return ""
        val md = java.security.MessageDigest.getInstance("SHA-256")
        return md.digest(cert.toByteArray()).joinToString("") { "%02X".format(it) }
    }
}
