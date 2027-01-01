package com.potatube.app

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

private const val ORIGIN = "https://www.youtube.com"

/**
 * Akun YouTube asli (khusus akun Google) lewat InnerTube, API internal situs YouTube.
 * Cookie sesi disimpan hanya di HP (allowBackup=false) dan hanya dikirim ke youtube.com.
 */
object YtAccount {
    private var store: SharedPreferences? = null
    private var uid by mutableStateOf<String?>(null)
    private var cookie: String? = null

    /** true bila akun app ini akun Google (boleh menghubungkan YouTube). */
    val available get() = uid != null
    var on by mutableStateOf(false)
        private set
    var name by mutableStateOf("")
        private set
    var problem by mutableStateOf<String?>(null)

    // Penanda halaman Shorts berikutnya
    private var reel: String? = null

    // Versi client WEB dibaca dari YouTube agar tidak basi; angka tetap hanya cadangan. Dipanggil di thread IO.
    private val version by lazy {
        runCatching {
            val http = URL("$ORIGIN/sw.js").openConnection() as HttpURLConnection
            http.connectTimeout = 10_000
            http.readTimeout = 10_000
            http.setRequestProperty("User-Agent", UA)
            http.setRequestProperty("Referer", "$ORIGIN/")
            val script = http.inputStream.bufferedReader().use { it.readText() }
            Regex("INNERTUBE_CONTEXT_CLIENT_VERSION\":\"([0-9.]+)\"").find(script)!!.groupValues[1]
        }.getOrDefault("2.20260805.01.00")
    }

    fun init(ctx: Context) {
        store = ctx.getSharedPreferences("youtube", Context.MODE_PRIVATE)
    }

    fun use(user: String?) {
        uid = user
        cookie = user?.let { store?.getString("cookie_$it", null) }
        name = user?.let { store?.getString("name_$it", null) }.orEmpty()
        on = cookie != null
        reel = null
        problem = null
    }

    fun connect(value: String) {
        val user = uid ?: return
        store?.edit()?.putString("cookie_$user", value)?.apply()
        use(user)
    }

    fun disconnect() {
        val user = uid ?: return
        store?.edit()?.remove("cookie_$user")?.remove("name_$user")?.apply()
        use(user)
    }

    private fun parse(jar: String): Map<String, String> =
        jar.split(";").filter { '=' in it }.associate { it.substringBefore('=').trim() to it.substringAfter('=').trim() }

    private fun open(url: String, jar: String?): HttpURLConnection {
        val http = URL(url).openConnection() as HttpURLConnection
        http.connectTimeout = 20_000
        http.readTimeout = 30_000
        http.setRequestProperty("User-Agent", UA)
        http.setRequestProperty("Origin", ORIGIN)
        http.setRequestProperty("X-Origin", ORIGIN)
        http.setRequestProperty("X-Youtube-Client-Name", "1")
        http.setRequestProperty("X-Youtube-Client-Version", version)
        if (jar == null) return http // tamu
        http.setRequestProperty("Cookie", jar)
        http.setRequestProperty("X-Goog-AuthUser", "0")
        val cookies = parse(jar)
        val secret = cookies["SAPISID"] ?: cookies["__Secure-3PAPISID"]
        if (secret != null) {
            val time = System.currentTimeMillis() / 1000
            val hash = MessageDigest.getInstance("SHA-1").digest("$time $secret $ORIGIN".toByteArray())
                .joinToString("") { "%02x".format(it) }
            http.setRequestProperty("Authorization", "SAPISIDHASH ${time}_$hash")
        }
        return http
    }

    // Google memutar sebagian cookie; nilai barunya disimpan agar sesi tidak cepat mati
    private fun keep(headers: Map<String?, List<String>>, jar: String) {
        val user = uid ?: return
        val fresh = headers.entries.filter { it.key.equals("Set-Cookie", true) }.flatMap { it.value }
            .map { it.substringBefore(';') }.filter { it.substringAfter('=', "").isNotEmpty() }
        // Akun sudah diganti atau cookie sudah diperbarui permintaan lain: lewati
        if (fresh.isEmpty() || cookie != jar) return
        val merged = (parse(jar) + parse(fresh.joinToString(";"))).entries.joinToString("; ") { "${it.key}=${it.value}" }
        cookie = merged
        store?.edit()?.putString("cookie_$user", merged)?.apply()
    }

    private suspend fun post(endpoint: String, body: JSONObject = JSONObject()): JSONObject =
        send(endpoint, body, cookie ?: error("YouTube belum terhubung"))

    /** Data publik (pencarian, channel, video, komentar): pakai akun bila terhubung, jadi tamu bila sesinya bermasalah. */
    suspend fun data(endpoint: String, body: JSONObject): JSONObject {
        val jar = cookie ?: return send(endpoint, body, null)
        return try {
            send(endpoint, body, jar)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            send(endpoint, body, null)
        }
    }

    private suspend fun send(endpoint: String, body: JSONObject, jar: String?): JSONObject = withContext(Dispatchers.IO) {
        val client = JSONObject().put("clientName", "WEB").put("clientVersion", version)
            .put("hl", Region.language).put("gl", Region.country)
        body.put("context", JSONObject().put("client", client))
        val http = open("$ORIGIN/youtubei/v1/$endpoint?prettyPrint=false", jar)
        http.doOutput = true
        http.setRequestProperty("Content-Type", "application/json")
        http.outputStream.use { it.write(body.toString().toByteArray()) }
        val code = http.responseCode
        check(jar == null || code != 401 && code != 403) { "Sesi YouTube berakhir, hubungkan ulang" }
        check(code == 200) { "YouTube menjawab $code" }
        if (jar != null) keep(http.headerFields, jar)
        val response = JSONObject(http.inputStream.bufferedReader().use { it.readText() })
        // Cookie mati tetap dijawab 200, tapi sebagai tamu
        check(jar == null || "\"logged_in\",\"value\":\"0\"" !in response.optJSONObject("responseContext").toString()) {
            "Sesi YouTube berakhir, hubungkan ulang"
        }
        response
    }

    private suspend fun browse(id: String, pages: Int, read: (JSONObject) -> List<Video>): List<Video> {
        var page = post("browse", JSONObject().put("browseId", id))
        val all = read(page).toMutableList()
        for (i in 1 until pages) {
            val token = YtParse.next(page) ?: break
            page = runCatching { post("browse", JSONObject().put("continuation", token)) }.getOrNull() ?: break
            all += read(page)
        }
        return all.distinctBy { it.url }
    }

    /** FYP Beranda asli. */
    suspend fun home(): List<Video> = browse("FEwhat_to_watch", 3, YtParse::videos).take(60)

    /** [kind] = "subs", "likes", "later", atau "history". */
    suspend fun list(kind: String): List<Video> = when (kind) {
        "subs" -> browse("FEchannels", 10, YtParse::channels)
        "likes" -> browse("VLLL", 3, YtParse::videos)
        "later" -> browse("VLWL", 3, YtParse::videos)
        else -> browse("FEhistory", 2, YtParse::videos)
    }

    /** Panggilan pertama: Shorts di Beranda (berjudul) + urutan FYP Shorts; berikutnya melanjutkan urutan. */
    suspend fun shorts(): List<Video> {
        val shelf = if (reel == null) YtParse.shorts(post("browse", JSONObject().put("browseId", "FEwhat_to_watch"))) else emptyList()
        val sequence = runCatching {
            val token = reel ?: YtParse.find(
                post(
                    "reel/reel_item_watch",
                    JSONObject().put("inputType", "REEL_WATCH_INPUT_TYPE_SEEDLESS").put("params", "CA8%3D").put("disablePlayerResponse", true),
                ),
                "sequenceContinuation",
            ) as String
            val page = post("reel/reel_watch_sequence", JSONObject().put("sequenceParams", token))
            reel = YtParse.find(YtParse.find(page, "continuationEndpoint"), "token") as? String
            YtParse.shorts(page)
        }.getOrDefault(emptyList())
        return (shelf + sequence).distinctBy { it.url }
    }

    /** Simpan nama akun; kembalikan (foto profil, ID channel sendiri) bila ada. */
    suspend fun account(): Pair<String?, String?>? {
        val user = uid ?: return null
        val menu = post("account/account_menu")
        val header = YtParse.find(menu, "activeAccountHeaderRenderer")
        if (uid != user) return null
        name = YtParse.text(YtParse.find(header, "accountName"))
        store?.edit()?.putString("name_$user", name)?.apply()
        // Foto di menu berukuran kecil: minta 320 px
        val photo = YtParse.image(YtParse.find(header, "accountPhoto"))?.replace(Regex("=s\\d+"), "=s320")
        return photo to YtParse.ownChannel(menu)
    }

    // URL channel bisa berbentuk /@nama; API butuh ID "UC..."
    suspend fun channelId(url: String): String =
        Regex("/channel/(UC[\\w-]+)").find(url)?.groupValues?.get(1)
            ?: YtParse.find(data("navigation/resolve_url", JSONObject().put("url", url)), "browseId") as String

    /** Suka, subscribe, atau tonton nanti di akun YouTube asli. */
    suspend fun change(kind: String, url: String, add: Boolean) {
        val id = Cloud.key(url)
        when (kind) {
            "likes" -> post(if (add) "like/like" else "like/removelike", JSONObject().put("target", JSONObject().put("videoId", id)))
            "dislikes" -> post(if (add) "like/dislike" else "like/removelike", JSONObject().put("target", JSONObject().put("videoId", id)))
            "subs" -> post(
                if (add) "subscription/subscribe" else "subscription/unsubscribe",
                JSONObject().put("channelIds", JSONArray().put(channelId(url))),
            )
            else -> {
                val action = JSONObject().put("action", if (add) "ACTION_ADD_VIDEO" else "ACTION_REMOVE_VIDEO_BY_VIDEO_ID")
                    .put(if (add) "addedVideoId" else "removedVideoId", id)
                post("browse/edit_playlist", JSONObject().put("playlistId", "WL").put("actions", JSONArray().put(action)))
            }
        }
    }

    /** Catat tontonan ke riwayat YouTube, supaya FYP ikut belajar dari tontonan di app ini. */
    suspend fun watched(url: String) {
        val request = JSONObject().put("videoId", Cloud.key(url)).put("contentCheckOk", true).put("racyCheckOk", true)
        val stats = YtParse.find(post("player", request), "videostatsPlaybackUrl")
        val base = YtParse.find(stats, "baseUrl") as? String ?: return
        val host = URL(base).host
        if (host != "youtube.com" && !host.endsWith(".youtube.com")) return
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        val nonce = String(CharArray(16) { alphabet.random() })
        withContext(Dispatchers.IO) {
            val jar = cookie ?: return@withContext
            val http = open("$base&ver=2&c=WEB&cpn=$nonce", jar)
            http.responseCode
            http.disconnect()
        }
    }
}
