package com.potatube.app

import android.content.Context
import android.accounts.Account
import android.content.Intent
import android.content.IntentSender
import android.widget.Toast
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONObject
import android.graphics.Bitmap
import android.net.Uri
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.size.Precision
import coil3.toBitmap
import com.google.firebase.firestore.Blob
import kotlinx.coroutines.Dispatchers
import java.io.ByteArrayOutputStream
import java.io.File
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

data class Me(val uid: String, val name: String)

data class Msg(val id: String, val uid: String, val name: String, val text: String, val video: String?, val title: String?)

data class Profile(val photo: ByteArray? = null, val cover: ByteArray? = null, val video: Int = 0, val version: Long = 0)

data class Friend(val id: String, val uid: String, val name: String, val ok: Boolean, val incoming: Boolean)

private const val MAX_VIDEO = 5 * 1024 * 1024
private const val PART = 900_000
private const val WEB_CLIENT_ID = "466409459956-vjjbol6v0g6so58uk26tt8qah5gml4rf.apps.googleusercontent.com"

object Cloud {
    /** false bila app dibuild tanpa google-services.json. */
    var enabled = false
        private set
    var me by mutableStateOf<Me?>(null)
        private set

    /** Isi "subs", "likes", "saved" milik pengguna, selalu sinkron dengan server. */
    val library = mutableStateMapOf<String, List<Video>>()
    /** Video yang disukai dan disimpan, sebagai acuan rekomendasi. */
    val liked get() = library["likes"].orEmpty() + library["saved"].orEmpty()
    var friends by mutableStateOf(listOf<Friend>())
        private set
    private var listeners = emptyList<ListenerRegistration>()
    /** Akun yang sudah login di perangkat ini: (slot, username). */
    var accounts by mutableStateOf(listOf<Pair<String, String>>())
        private set
    private var context: Context? = null
    private var slot = "[DEFAULT]"
    private var watcher: FirebaseAuth.AuthStateListener? = null
    private val scope = MainScope()
    // Daftar yang diambil dari YouTube bila akun Google sudah terhubung
    private val fromYoutube = setOf("subs", "likes", "later", "history")

    // Tiap akun punya instance Firebase sendiri, jadi sesinya tersimpan tanpa menyimpan password
    private fun app(name: String): FirebaseApp = FirebaseApp.getApps(context!!).firstOrNull { it.name == name }
        ?: FirebaseApp.initializeApp(context!!, FirebaseApp.getInstance().options, name)

    private val auth get() = FirebaseAuth.getInstance(app(slot))
    val db get() = FirebaseFirestore.getInstance(app(slot))

    fun init(ctx: Context) {
        YtAccount.init(ctx)
        enabled = FirebaseApp.getApps(ctx).isNotEmpty()
        if (!enabled) return
        context = ctx.applicationContext
        accounts = store().getString("list", "").orEmpty().split("\n").mapNotNull { line ->
            line.split("\t").takeIf { it.size == 2 }?.let { it[0] to it[1] }
        }
        activate(store().getString("slot", null) ?: "[DEFAULT]")
    }

    private fun store() = context!!.getSharedPreferences("accounts", Context.MODE_PRIVATE)

    private fun save(list: List<Pair<String, String>>) {
        accounts = list
        store().edit().putString("list", list.joinToString("\n") { "${it.first}\t${it.second}" }).apply()
    }

    private fun activate(name: String) {
        watcher?.let { auth.removeAuthStateListener(it) }
        slot = name
        store().edit().putString("slot", name).apply()
        val listener = FirebaseAuth.AuthStateListener { if (it === auth) show(it.currentUser) }
        watcher = listener
        show(auth.currentUser)
        auth.addAuthStateListener(listener)
    }

    fun switchTo(name: String) {
        if (name != slot) activate(name)
    }

    fun addAccount() {
        val free = (listOf("[DEFAULT]") + (2..20).map { "akun$it" })
            .firstOrNull { s -> accounts.none { it.first == s } } ?: return
        FirebaseAuth.getInstance(app(free)).signOut()
        activate(free)
    }

    // Akun Google: username diambil dari cache yang diisi loginGoogle(); akun lama: dari email buatan
    private fun username(user: FirebaseUser): String? =
        if (user.providerData.any { it.providerId == GoogleAuthProvider.PROVIDER_ID }) {
            store().getString("name_${user.uid}", null)
        } else user.email.orEmpty().substringBefore('@')

    private fun show(user: FirebaseUser?) {
        if (user != null && user.uid == me?.uid && listeners.isNotEmpty()) return
        me = user?.let { u -> username(u)?.let { Me(u.uid, it) } }
        // YouTube asli hanya untuk akun Google
        val google = user?.providerData?.any { it.providerId == GoogleAuthProvider.PROVIDER_ID } == true
        YtAccount.use(me?.uid?.takeIf { google })
        listeners.forEach { it.remove() }
        listeners = emptyList()
        library.clear()
        friends = emptyList()
        val now = me ?: return
        if (accounts.firstOrNull { it.first == slot }?.second != now.name) {
            save(accounts.filterNot { it.first == slot || it.second == now.name } + (slot to now.name))
        }
        val uid = now.uid
        listeners = listOf("subs", "likes", "saved", "later", "history", "bell").map { kind ->
            val all = db.collection("users/$uid/$kind")
            val query: Query = if (kind == "history") all.orderBy("ts", Query.Direction.DESCENDING).limit(100) else all
            query.addSnapshotListener { snap, _ ->
                if (snap != null && !(YtAccount.on && kind in fromYoutube)) library[kind] = snap.documents.map { it.video() }
            }
        } + db.collection("friends").whereArrayContains("members", uid).addSnapshotListener { snap, _ ->
            if (snap != null) friends = snap.documents.map { d ->
                val incoming = d.getString("from") != uid
                val other = (d.get("members") as? List<*>)?.firstOrNull { it != uid } as? String ?: ""
                Friend(d.id, other, d.getString(if (incoming) "fromName" else "toName").orEmpty(), d.getBoolean("ok") == true, incoming)
            }
        }
        if (YtAccount.on) scope.launch { syncYoutube() }
    }

    /** Sambungkan (cookie) atau putuskan (null) akun YouTube, lalu muat ulang semua daftar. */
    fun youtube(cookie: String?) {
        if (cookie != null) YtAccount.connect(cookie) else YtAccount.disconnect()
        listeners.forEach { it.remove() }
        listeners = emptyList()
        show(auth.currentUser)
        shortsCache.clear()
        refreshFeed()
    }

    /** Langganan, disukai, tonton nanti, dan riwayat asli dari YouTube. */
    suspend fun syncYoutube(): Unit = coroutineScope {
        val uid = me?.uid
        if (uid == null || !YtAccount.on) return@coroutineScope
        YtAccount.problem = null
        fun report(e: Throwable) {
            if (e !is CancellationException) YtAccount.problem = e.message
        }
        launch { runCatching { YtAccount.account() }.onFailure(::report) }
        fromYoutube.forEach { kind ->
            launch {
                runCatching { YtAccount.list(kind) }
                    .onSuccess { if (me?.uid == uid && YtAccount.on) library[kind] = it }
                    .onFailure(::report)
            }
        }
    }

    private fun DocumentSnapshot.video() = Video(
        getString("url").orEmpty(), getString("title").orEmpty(), getString("channel").orEmpty(),
        getString("channelUrl").orEmpty(), getString("thumb"),
    )

    /** ID dokumen dari URL video atau channel. */
    fun key(url: String) = url.trimEnd('/').substringAfterLast('/').substringAfter("v=").substringBefore('&')

    fun has(kind: String, url: String) = library[kind].orEmpty().any { key(it.url) == key(url) }

    suspend fun photo(uid: String): ByteArray? = db.document("profiles/$uid").get().await().getBlob("photo")?.toBytes()

    fun toggle(kind: String, v: Video) {
        val uid = me?.uid ?: return
        if (v.url.isEmpty()) return
        if (YtAccount.on && kind in fromYoutube) return toggleYoutube(kind, v)
        val doc = db.document("users/$uid/$kind/${key(v.url)}")
        if (has(kind, v.url)) doc.delete()
        else doc.set(data(v))
    }

    // Ubah di akun YouTube asli: tampilan diubah dulu, dikembalikan bila gagal
    private fun toggleYoutube(kind: String, v: Video) {
        val add = !has(kind, v.url)
        val before = library[kind].orEmpty()
        library[kind] = if (add) listOf(v) + before else before.filterNot { key(it.url) == key(v.url) }
        scope.launch {
            runCatching { YtAccount.change(kind, v.url, add) }.onFailure {
                library[kind] = before
                toast(context!!, "YouTube: ${it.message}")
            }
        }
    }

    private fun data(v: Video) =
        mapOf("url" to v.url, "title" to v.title, "channel" to v.channel, "channelUrl" to v.channelUrl, "thumb" to v.thumb)

    fun record(v: Video) {
        if (!Prefs.history || v.url.isEmpty()) return
        Region.remember(v)
        val uid = me?.uid ?: return
        db.document("users/$uid/history/${key(v.url)}").set(data(v) + ("ts" to System.currentTimeMillis()))
        if (!YtAccount.on) return
        library["history"] = listOf(v) + library["history"].orEmpty().filterNot { key(it.url) == key(v.url) }
        scope.launch { runCatching { YtAccount.watched(v.url) } }
    }

    fun clearHistory() {
        Region.forget()
        val uid = me?.uid ?: return
        // Hanya riwayat di app; riwayat YouTube tidak disentuh
        if (YtAccount.on) toast(context!!, "Riwayat YouTube tidak ikut dihapus")
        db.collection("users/$uid/history").get().addOnSuccessListener { snap -> snap.documents.forEach { it.reference.delete() } }
    }

    fun addFriend(other: String, name: String) {
        val user = me ?: return
        val members = listOf(user.uid, other).sorted()
        db.document("friends/${members.joinToString("_")}")
            .set(mapOf("members" to members, "from" to user.uid, "fromName" to user.name, "toName" to name, "ok" to false))
    }

    fun accept(f: Friend) { db.document("friends/${f.id}").update("ok", true) }

    fun unfriend(f: Friend) { db.document("friends/${f.id}").delete() }

    fun watchProfile(uid: String, on: (Profile) -> Unit): ListenerRegistration =
        db.document("profiles/$uid").addSnapshotListener { d, _ ->
            if (d != null) on(
                Profile(
                    d.getBlob("photo")?.toBytes(), d.getBlob("cover")?.toBytes(),
                    d.getLong("video")?.toInt() ?: 0, d.getLong("ver") ?: 0,
                ),
            )
        }

    // Gambar & video disimpan di Firestore (tanpa Cloud Storage); video dipecah karena batas 1 MB per dokumen
    suspend fun upload(ctx: Context, uri: Uri, avatar: Boolean) {
        val user = me ?: return
        val profile = db.document("profiles/${user.uid}")
        val isVideo = !avatar && ctx.contentResolver.getType(uri)?.startsWith("video") == true
        val fields: Map<String, Any> = if (isVideo) {
            val bytes = withContext(Dispatchers.IO) {
                val size = ctx.contentResolver.openAssetFileDescriptor(uri, "r")!!.use { it.length }
                require(size <= MAX_VIDEO) { "Video maksimal 5 MB" }
                ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
            }
            require(bytes.size <= MAX_VIDEO) { "Video maksimal 5 MB" }
            val parts = (bytes.size + PART - 1) / PART
            for (i in 0 until parts) {
                val part = bytes.copyOfRange(i * PART, minOf(bytes.size, (i + 1) * PART))
                db.document("profiles/${user.uid}/video/$i").set(mapOf("data" to Blob.fromBytes(part))).await()
            }
            mapOf("video" to parts, "ver" to System.currentTimeMillis(), "cover" to FieldValue.delete())
        } else {
            val max = if (avatar) 320 else 1080
            val request = ImageRequest.Builder(ctx).data(uri).size(max, max).precision(Precision.EXACT).allowHardware(false).build()
            val bitmap = SingletonImageLoader.get(ctx).execute(request).image?.toBitmap() ?: error("Gambar tidak terbaca")
            val out = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, 80, out)
            val blob = Blob.fromBytes(out.toByteArray())
            if (avatar) mapOf("photo" to blob) else mapOf("cover" to blob, "video" to 0)
        }
        profile.set(fields + ("name" to user.name), SetOptions.merge()).await()
    }

    suspend fun coverFile(dir: File, uid: String, p: Profile): File = withContext(Dispatchers.IO) {
        val file = File(dir, "cover_${uid}_${p.version}.mp4")
        if (!file.exists()) {
            val temp = File.createTempFile("cover", ".tmp", dir)
            temp.outputStream().use { out ->
                for (i in 0 until p.video) out.write(db.document("profiles/$uid/video/$i").get().await().getBlob("data")!!.toBytes())
            }
            temp.renameTo(file)
        }
        file
    }

    // Firebase Auth tidak mengenal username, jadi dipetakan ke email buatan (sekaligus menjamin unik)
    private fun email(name: String) = "$name@potatube.app"

    suspend fun login(name: String, pass: String) {
        auth.signInWithEmailAndPassword(email(name), pass).await()
    }

    // activity wajib Context milik Activity, karena dialog pilih akun ditampilkan di atasnya
    suspend fun loginGoogle(activity: Context, consent: suspend (IntentSender) -> Intent?) {
        val request = GetCredentialRequest.Builder()
            .addCredentialOption(GetSignInWithGoogleOption.Builder(WEB_CLIENT_ID).build())
            .build()
        val credential = CredentialManager.create(activity).getCredential(activity, request).credential
        val google = GoogleIdTokenCredential.createFrom(credential.data)
        val token = google.idToken
        // Izin YouTube diminta sebelum masuk Firebase: setelah masuk, layar login sudah hilang. Gagal = tetap login.
        val yt = runCatching { youtubeImages(activity, google.id, consent) }
            .onFailure { Toast.makeText(activity, "Foto YouTube gagal: ${it.message}", Toast.LENGTH_LONG).show() }.getOrNull()
        // Dikunci ke slot saat ini, kalau-kalau akun diganti di tengah proses
        val current = auth
        val store0 = db
        withContext(NonCancellable) {
            val user = current.signInWithCredential(GoogleAuthProvider.getCredential(token, null)).await().user!!
            val key = "name_${user.uid}"
            if (store().getString(key, null) == null) {
                try {
                    store().edit().putString(key, claimName(store0, user)).apply()
                } catch (e: Exception) {
                    current.signOut()
                    throw e
                }
            }
            if (current === auth) {
                show(user)
                // Foto/sampul pilihan sendiri tidak ditimpa
                if (yt != null) runCatching {
                    val (photo, banner) = yt
                    val old = store0.document("profiles/${user.uid}").get().await()
                    if (photo != null && old.getBlob("photo") == null) upload(activity, Uri.parse(photo), true)
                    if (banner != null && old.getBlob("cover") == null && (old.getLong("video") ?: 0L) == 0L) {
                        upload(activity, Uri.parse(banner), false)
                    }
                }.onFailure { Toast.makeText(activity, "Foto YouTube gagal disimpan: ${it.message}", Toast.LENGTH_LONG).show() }
            }
        }
    }

    /** (foto profil, banner) channel YouTube milik akun; null bila izin ditolak atau tak punya channel. */
    private suspend fun youtubeImages(
        activity: Context, email: String, consent: suspend (IntentSender) -> Intent?,
    ): Pair<String?, String?>? {
        val client = Identity.getAuthorizationClient(activity)
        var result = client.authorize(
            AuthorizationRequest.builder()
                .setRequestedScopes(listOf(Scope("https://www.googleapis.com/auth/youtube.readonly")))
                .setAccount(Account(email, "com.google"))
                .build(),
        ).await()
        if (result.hasResolution()) {
            val data = consent(result.pendingIntent!!.intentSender) ?: return null
            result = client.getAuthorizationResultFromIntent(data)
        }
        val token = result.accessToken ?: return null
        return withContext(Dispatchers.IO) {
            val http = URL("https://www.googleapis.com/youtube/v3/channels?part=snippet,brandingSettings&mine=true")
                .openConnection() as HttpURLConnection
            http.setRequestProperty("Authorization", "Bearer $token")
            check(http.responseCode == 200) { "YouTube API ${http.responseCode}" }
            val item = JSONObject(http.inputStream.bufferedReader().use { it.readText() })
                .optJSONArray("items")?.optJSONObject(0) ?: return@withContext null
            val photo = item.getJSONObject("snippet").getJSONObject("thumbnails").optJSONObject("high")?.optString("url")
            val banner = item.optJSONObject("brandingSettings")?.optJSONObject("image")?.optString("bannerExternalUrl")
            photo to banner?.takeIf { it.isNotEmpty() }?.let { "$it=w1080" }
        }
    }

    // Username unik untuk akun Google; disimpan di users/{uid}/account/me agar sama di perangkat lain
    private suspend fun claimName(fs: FirebaseFirestore, user: FirebaseUser): String {
        val mine = fs.document("users/${user.uid}/account/me")
        mine.get().await().getString("name")?.let { return it }
        val base = user.email.orEmpty().substringBefore('@').lowercase()
            .filter { it in 'a'..'z' || it in '0'..'9' || it == '_' }.take(17).padEnd(3, '_')
        for (name in sequenceOf(base) + (2..999).asSequence().map { "$base$it" }) {
            val doc = fs.document("usernames/$name")
            val owner = doc.get().await().getString("uid")
            if (owner != null && owner != user.uid) continue
            if (owner == null) doc.set(mapOf("uid" to user.uid)).await()
            mine.set(mapOf("name" to name)).await()
            return name
        }
        error("Username penuh")
    }

    // NonCancellable: form daftar hilang begitu akun dibuat, tapi dokumen username tetap harus tersimpan
    suspend fun register(name: String, pass: String) {
        // Username bisa sudah dipakai akun Google; bila gagal dibaca (rules lama), lanjut seperti biasa
        val taken = runCatching { db.document("usernames/$name").get().await().exists() }.getOrDefault(false)
        require(!taken) { "Username sudah dipakai" }
        withContext(NonCancellable) {
            val user = auth.createUserWithEmailAndPassword(email(name), pass).await().user!!
            db.document("usernames/$name").set(mapOf("uid" to user.uid)).await()
        }
    }

    fun logout() {
        YtAccount.disconnect()
        auth.signOut()
        show(null)
        save(accounts.filterNot { it.first == slot })
        accounts.firstOrNull()?.let { activate(it.first) }
    }

    fun listen(path: String, onData: (List<Msg>) -> Unit): ListenerRegistration =
        db.collection(path).orderBy("ts", Query.Direction.DESCENDING).limit(100).addSnapshotListener { snap, _ ->
            if (snap != null) onData(
                snap.documents.map {
                    Msg(
                        it.id, it.getString("uid").orEmpty(), it.getString("name").orEmpty(),
                        it.getString("text").orEmpty(), it.getString("video"), it.getString("title"),
                    )
                },
            )
        }

    fun send(path: String, text: String, video: Video? = null) {
        val user = me ?: return
        db.collection(path).add(
            mapOf(
                "uid" to user.uid, "name" to user.name, "text" to text,
                "video" to video?.url, "title" to video?.title, "ts" to FieldValue.serverTimestamp(),
            ),
        )
    }

    /** @return (room, username lawan bicara), atau null bila username tidak ada. */
    suspend fun openDm(name: String): Pair<String, String>? {
        val user = me ?: return null
        val other = db.document("usernames/$name").get().await().getString("uid") ?: return null
        if (other == user.uid) return null
        val members = listOf(user.uid, other).sorted()
        val room = members.joinToString("_")
        db.document("dms/$room")
            .set(mapOf("members" to members, "names" to mapOf(user.uid to user.name, other to name)), SetOptions.merge())
            .await()
        return room to name
    }

    fun dms(onData: (List<Pair<String, String>>) -> Unit): ListenerRegistration {
        val uid = me?.uid.orEmpty()
        return db.collection("dms").whereArrayContains("members", uid).addSnapshotListener { snap, _ ->
            if (snap != null) onData(
                snap.documents.map { doc ->
                    val names = doc.get("names") as? Map<*, *>
                    doc.id to (names?.entries?.firstOrNull { it.key != uid }?.value as? String ?: "?")
                },
            )
        }
    }
}
