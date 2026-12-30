package com.potatube.app

import android.content.Context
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
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

data class Me(val uid: String, val name: String)

data class Msg(val id: String, val uid: String, val name: String, val text: String, val video: String?, val title: String?)

data class Profile(val photo: ByteArray? = null, val cover: ByteArray? = null, val video: Int = 0, val version: Long = 0)

data class Friend(val id: String, val uid: String, val name: String, val ok: Boolean, val incoming: Boolean)

private const val MAX_VIDEO = 5 * 1024 * 1024
private const val PART = 900_000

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

    // Cache lokal profil minat pengguna (cepat di memori, tersimpan di SharedPreferences & Firestore)
    private val topicScores = ConcurrentHashMap<String, Double>()
    private val channelScores = ConcurrentHashMap<String, Double>()
    private val searchHistory = CopyOnWriteArrayList<String>()
    private val stopWords = setOf(
        "yang", "dan", "ini", "itu", "dari", "untuk", "dengan", "pada", "adalah", "tidak", "bisa", "akan",
        "juga", "atau", "dalam", "oleh", "agar", "karena", "saat", "sudah", "belum", "lagi", "banget",
        "video", "shorts", "official", "full", "episode", "part", "terbaru", "viral", "hari", "the", "and", "with", "for",
    )

    // Tiap akun punya instance Firebase sendiri, jadi sesinya tersimpan tanpa menyimpan password
    private fun app(name: String): FirebaseApp = FirebaseApp.getApps(context!!).firstOrNull { it.name == name }
        ?: FirebaseApp.initializeApp(context!!, FirebaseApp.getInstance().options, name)

    private val auth get() = FirebaseAuth.getInstance(app(slot))
    val db get() = FirebaseFirestore.getInstance(app(slot))

    fun init(ctx: Context) {
        context = ctx.applicationContext
        loadLocalProfile()
        enabled = FirebaseApp.getApps(ctx).isNotEmpty()
        if (!enabled) return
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

    private fun show(user: FirebaseUser?) {
        if (user != null && user.uid == me?.uid && listeners.isNotEmpty()) return
        me = user?.let { Me(it.uid, it.email.orEmpty().substringBefore('@')) }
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
                if (snap != null) library[kind] = snap.documents.map { it.video() }
            }
        } + db.collection("friends").whereArrayContains("members", uid).addSnapshotListener { snap, _ ->
            if (snap != null) friends = snap.documents.map { d ->
                val incoming = d.getString("from") != uid
                val other = (d.get("members") as? List<*>)?.firstOrNull { it != uid } as? String ?: ""
                Friend(d.id, other, d.getString(if (incoming) "fromName" else "toName").orEmpty(), d.getBoolean("ok") == true, incoming)
            }
        } + db.document("users/$uid/signals/profile").addSnapshotListener { doc, _ ->
            if (doc != null && doc.exists()) {
                (doc.get("topics") as? Map<*, *>)?.forEach { (k, v) ->
                    val key = k as? String ?: return@forEach
                    val score = (v as? Number)?.toDouble() ?: return@forEach
                    topicScores.merge(key, score) { old, remote -> maxOf(old, remote) }
                }
                (doc.get("channels") as? Map<*, *>)?.forEach { (k, v) ->
                    val key = k as? String ?: return@forEach
                    val score = (v as? Number)?.toDouble() ?: return@forEach
                    channelScores.merge(key, score) { old, remote -> maxOf(old, remote) }
                }
                (doc.get("searches") as? List<*>)?.mapNotNull { it as? String }?.forEach { q ->
                    if (q !in searchHistory) searchHistory.add(q)
                }
                saveLocalProfile()
            }
        } + db.document("users/$uid/signals/seen").addSnapshotListener { doc, _ ->
            val ids = (doc?.get("ids") as? List<*>)?.mapNotNull { it as? String }.orEmpty()
            if (ids.isNotEmpty()) Region.mergeSeen(ids)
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
        val doc = db.document("users/$uid/$kind/${key(v.url)}")
        if (has(kind, v.url)) {
            doc.delete()
        } else {
            doc.set(data(v))
            when (kind) {
                "likes" -> recordEngagement(v, "like")
                "subs" -> recordEngagement(v, "subscribe")
                "saved" -> recordEngagement(v, "save")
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
    }

    fun clearHistory() {
        Region.forget()
        topicScores.clear()
        channelScores.clear()
        searchHistory.clear()
        saveLocalProfile()
        val uid = me?.uid ?: return
        library["history"].orEmpty().forEach { db.document("users/$uid/history/${key(it.url)}").delete() }
        db.document("users/$uid/signals/profile").delete()
        db.document("users/$uid/signals/seen").delete()
    }

    // --- Pelacakan Perilaku & Profil Minat Pengguna (FYP) ---

    private fun profileStore() = context?.getSharedPreferences("interest_profile", Context.MODE_PRIVATE)

    private fun loadLocalProfile() {
        val sp = profileStore() ?: return
        runCatching {
            val tJson = JSONObject(sp.getString("topics", "{}") ?: "{}")
            tJson.keys().forEach { k -> topicScores[k] = tJson.optDouble(k, 0.0) }
            val cJson = JSONObject(sp.getString("channels", "{}") ?: "{}")
            cJson.keys().forEach { k -> channelScores[k] = cJson.optDouble(k, 0.0) }
            searchHistory.clear()
            sp.getString("searches", "").orEmpty().split("\n").filter { it.isNotBlank() }.forEach { searchHistory.add(it) }
        }
    }

    private fun saveLocalProfile() {
        val sp = profileStore() ?: return
        val topTopics = topicScores.entries.sortedByDescending { kotlin.math.abs(it.value) }.take(80)
        val topChannels = channelScores.entries.sortedByDescending { kotlin.math.abs(it.value) }.take(80)
        val tObj = JSONObject().apply { topTopics.forEach { put(it.key, it.value) } }
        val cObj = JSONObject().apply { topChannels.forEach { put(it.key, it.value) } }
        sp.edit()
            .putString("topics", tObj.toString())
            .putString("channels", cObj.toString())
            .putString("searches", searchHistory.take(25).joinToString("\n"))
            .apply()
    }

    private fun syncProfileToCloud() {
        val uid = me?.uid ?: return
        if (!enabled) return
        val topTopics = topicScores.entries.sortedByDescending { kotlin.math.abs(it.value) }.take(60).associate { it.key to it.value }
        val topChannels = channelScores.entries.sortedByDescending { kotlin.math.abs(it.value) }.take(60).associate { it.key to it.value }
        db.document("users/$uid/signals/profile").set(
            mapOf(
                "topics" to topTopics,
                "channels" to topChannels,
                "searches" to searchHistory.take(20).toList(),
                "updatedAt" to System.currentTimeMillis(),
            ),
            SetOptions.merge(),
        )
    }

    fun syncSeen(ids: List<String>) {
        val uid = me?.uid ?: return
        if (!enabled || ids.isEmpty()) return
        val merged = (ids + Region.seenIds()).distinct().take(500)
        db.document("users/$uid/signals/seen").set(
            mapOf("ids" to merged, "updatedAt" to System.currentTimeMillis()),
            SetOptions.merge(),
        )
    }

    private fun extractKeywords(text: String): List<String> = text.lowercase()
        .split(Regex("[^\\p{L}\\p{N}]+"))
        .filter { it.length >= 3 && it !in stopWords && !it.all { c -> c.isDigit() } }
        .distinct()
        .take(5)

    private fun applyDelta(video: Video, delta: Double, category: String = "") {
        val chKey = key(video.channelUrl).ifEmpty { video.channel.lowercase() }
        if (chKey.isNotBlank()) {
            channelScores.merge(chKey, delta) { old, d -> (old + d).coerceIn(-120.0, 200.0) }
        }
        val tokens = extractKeywords(video.title) + listOf(category.lowercase().trim()).filter { it.length >= 3 }
        tokens.distinct().forEach { token ->
            topicScores.merge(token, delta * 0.7) { old, d -> (old + d).coerceIn(-120.0, 200.0) }
        }
        saveLocalProfile()
        syncProfileToCloud()
    }

    /**
     * Catat retensi tonton & looping:
     * - >= 70% (atau looping > 100% di Shorts) = +30 (atau +40 jika looping)
     * - < 10% (skip cepat) = penalti -20
     */
    fun recordRetention(video: Video, watchPercent: Float, category: String = "") {
        if (!Prefs.history || video.url.isEmpty()) return
        val delta = when {
            watchPercent >= 1.0f -> 40.0
            watchPercent >= 0.70f -> 30.0
            watchPercent in 0.005f..0.10f -> -20.0
            else -> return
        }
        applyDelta(video, delta, category)
        val uid = me?.uid ?: return
        if (!enabled) return
        db.document("users/$uid/signals/ret_${key(video.url)}").set(
            mapOf(
                "videoId" to key(video.url),
                "channelId" to key(video.channelUrl),
                "categoryId" to category,
                "watchPercent" to watchPercent.toDouble(),
                "delta" to delta,
                "ts" to System.currentTimeMillis(),
            ),
            SetOptions.merge(),
        )
    }

    /** Catat sinyal interaksi eksplisit (like, subscribe, share, save, dislike). */
    fun recordEngagement(video: Video, action: String) {
        if (video.url.isEmpty()) return
        val delta = when (action) {
            "like" -> 35.0
            "subscribe" -> 45.0
            "share" -> 40.0
            "save" -> 30.0
            "dislike" -> -35.0
            else -> return
        }
        applyDelta(video, delta)
    }

    /** Simpan riwayat pencarian dan perkuat afinitas topik terkait. */
    fun recordSearch(query: String) {
        val clean = query.trim()
        if (clean.length < 2) return
        searchHistory.removeAll { it.equals(clean, ignoreCase = true) }
        searchHistory.add(0, clean)
        while (searchHistory.size > 25) searchHistory.removeAt(searchHistory.lastIndex)
        extractKeywords(clean).forEach { token ->
            topicScores.merge(token, 25.0) { old, d -> (old + d).coerceIn(-120.0, 200.0) }
        }
        saveLocalProfile()
        syncProfileToCloud()
    }

    /** Daftar topik teratas pengguna dari retensi tonton, interaksi, dan pencarian. */
    fun topUserTopics(limit: Int = 8): List<String> {
        val fromScores = topicScores.entries
            .filter { it.value >= 15.0 }
            .sortedByDescending { it.value }
            .map { it.key }
        val fromSearch = searchHistory.take(5)
        return (fromSearch + fromScores).distinctBy { it.lowercase() }.take(limit)
    }

    fun topicScore(text: String): Double {
        if (topicScores.isEmpty()) return 0.0
        val tokens = extractKeywords(text)
        if (tokens.isEmpty()) return 0.0
        return tokens.sumOf { topicScores[it] ?: 0.0 }
    }

    fun channelScore(channelKey: String): Double = channelScores[channelKey] ?: 0.0

    /** true bila pengguna memang memiliki riwayat menonton topik beraksara non-Latin. */
    fun hasNonLatinAffinity(): Boolean {
        val allowed = setOf("LATIN", "COMMON", "INHERITED")
        return topicScores.entries.any { (k, v) ->
            v >= 20.0 && k.any { it.isLetter() && Character.UnicodeScript.of(it.code).name !in allowed }
        }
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

    // NonCancellable: form daftar hilang begitu akun dibuat, tapi dokumen username tetap harus tersimpan
    suspend fun register(name: String, pass: String) {
        withContext(NonCancellable) {
            val user = auth.createUserWithEmailAndPassword(email(name), pass).await().user!!
            db.document("usernames/$name").set(mapOf("uid" to user.uid)).await()
        }
    }

    fun logout() {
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
