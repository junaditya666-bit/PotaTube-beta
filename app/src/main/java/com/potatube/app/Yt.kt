package com.potatube.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"

data class Video(
    val url: String,
    val title: String,
    val channel: String = "",
    val channelUrl: String = "",
    val thumb: String? = null,
    val duration: Long = 0,
    val avatar: String? = null,
    val views: Long = -1,
    val short: Boolean = false,
)

class Comment(val name: String, val text: String, val avatar: String?, val thread: String?, val count: Int, val channel: String?) {
    var open by mutableStateOf(false)
    var busy by mutableStateOf(false)
    var replies by mutableStateOf(emptyList<Comment>())
    var next by mutableStateOf(thread)
    var shown by mutableStateOf(6)
}

class ChannelInfo(val name: String, val avatar: String?, val banner: String?, val subscribers: String, val description: String)

/** Parameter tab channel InnerTube. */
object ChannelTabs {
    const val VIDEOS = "EgZ2aWRlb3PyBgQKAjoA"
    const val SHORTS = "EgZzaG9ydHPyBgUKA5oBAA%3D%3D"
    const val LIVESTREAMS = "EgdzdHJlYW1z8gYECgJ6AA%3D%3D"
    const val PLAYLISTS = "EglwbGF5bGlzdHPyBgQKAkIA"
}

class ContentNotAvailableException(message: String) : Exception(message)

/** Data YouTube untuk layar app; semuanya lewat InnerTube (YtAccount.data memakai akun bila terhubung). */
object Yt {
    private suspend fun api(endpoint: String, key: String, value: String) =
        YtAccount.data(endpoint, JSONObject().put(key, value))

    // Permintaan dan pembacaan JSON di thread latar
    private suspend fun <T> io(block: suspend () -> T): T = withContext(Dispatchers.IO) { block() }

    private suspend fun find(query: String): List<Video> = io { YtParse.search(api("search", "query", query)) }

    /** Tebakan kata pencarian asli YouTube (layanan saran YouTube; InnerTube tidak punya endpoint-nya). */
    suspend fun suggest(text: String): List<String> = withContext(Dispatchers.IO) {
        val http = URL(
            "https://suggestqueries.google.com/complete/search?client=firefox&ds=yt&ie=utf-8&oe=utf-8" +
                "&hl=${Region.language}&gl=${Region.country}&q=${URLEncoder.encode(text, "UTF-8")}",
        ).openConnection() as HttpURLConnection
        http.connectTimeout = 10_000
        http.readTimeout = 10_000
        val list = JSONArray(http.inputStream.bufferedReader().use { it.readText() }).getJSONArray(1)
        (0 until list.length()).map { list.getString(it) }
    }

    suspend fun search(query: String): List<Video> = find(query)

    private suspend fun browse(url: String, tab: String) = YtAccount.data(
        "browse", JSONObject().put("browseId", YtAccount.channelId(url)).put("params", tab),
    )

    suspend fun channelInfo(url: String): ChannelInfo =
        io { YtParse.channel(api("browse", "browseId", YtAccount.channelId(url))) }

    // Channel tanpa tab itu dijawab dengan tab Beranda: dianggap kosong
    private fun content(page: JSONObject, tab: String): JSONObject? = YtParse.tab(
        page,
        when (tab) {
            ChannelTabs.SHORTS -> "/shorts"
            ChannelTabs.LIVESTREAMS -> "/streams"
            ChannelTabs.PLAYLISTS -> "/playlists"
            else -> "/videos"
        },
    )

    suspend fun channel(url: String, tab: String = ChannelTabs.VIDEOS): List<Video> = io {
        val page = browse(url, tab)
        val info = YtParse.channel(page)
        val items = content(page, tab) ?: return@io emptyList<Video>()
        val list = if (tab == ChannelTabs.SHORTS) YtParse.shorts(items) else YtParse.videos(items)
        list.map { it.copy(channel = info.name, channelUrl = url, avatar = info.avatar) }
    }

    suspend fun playlists(url: String): List<Video> = io {
        val page = browse(url, ChannelTabs.PLAYLISTS)
        val name = YtParse.channel(page).name
        val items = content(page, ChannelTabs.PLAYLISTS) ?: return@io emptyList<Video>()
        YtParse.playlists(items).map { it.copy(channel = name, channelUrl = url) }
    }

    suspend fun playlist(url: String): List<Video> = io {
        YtParse.videos(api("browse", "browseId", "VL" + url.substringAfter("list=").substringBefore('&')))
    }

    // YouTube sudah menghapus halaman Trending: "viral" diambil dari topik acak di negara pengguna
    private suspend fun popular(): List<Video> {
        val topics = if (Region.country == "ID") listOf("viral hari ini", "trending indonesia", "komedi indonesia", "kuliner viral indonesia",
            "musik indonesia terbaru", "berita viral indonesia", "game indonesia", "horor indonesia", "vlog seru indonesia",
            "podcast indonesia terbaru", "film pendek indonesia", "timnas indonesia", "otomotif indonesia", "hewan lucu indonesia", "dangdut terbaru")
        else listOf("viral", "trending", "comedy", "food", "music", "news", "gaming", "vlog", "sports", "movie", "podcast", "animals").map { "$it ${Region.name}" }
        return gather(topics.shuffled().take(6)) { query ->
            find(query).filter { !it.isShort() && (it.views < 0 || it.views >= 20_000) }.shuffled().take(12)
        }
    }

    private suspend fun <T> gather(items: List<T>, load: suspend (T) -> List<Video>): List<Video> = coroutineScope {
        items.map { async { runCatching { load(it) }.getOrDefault(emptyList()) } }.awaitAll().flatten()
    }

    private fun Video.isShort() = short || duration in 1L..62L

    private suspend fun related(url: String): List<Video> =
        io { YtParse.watch(api("next", "videoId", Cloud.key(url))).related.filterNot { it.isShort() } }

    private suspend fun findShorts(query: String): List<Video> = find(query).filter { it.isShort() }

    private fun keywords(title: String) = title.lowercase().split(Regex("[^\\p{L}\\p{N}]+"))
        .filter { it.length > 3 && it != "shorts" && it != "video" }.take(4).joinToString(" ")

    /** Rekomendasi dari channel lain: yang cocok dengan banyak acuan didahulukan, maksimal 2 per channel. */
    private fun discover(found: List<Video>, subs: List<String>, liked: List<Video>): List<Video> {
        val followed = (subs + liked.map { it.channelUrl }).filter { it.isNotEmpty() }.map { Cloud.key(it) }.toSet()
        val seen = liked.map { Cloud.key(it.url) }.toSet()
        val perChannel = HashMap<String, Int>()
        return found.filter { Cloud.key(it.channelUrl) !in followed && Cloud.key(it.url) !in seen }
            .shuffled().groupBy { Cloud.key(it.url) }.values.sortedByDescending { it.size }.map { it.first() }
            .filter { perChannel.merge(it.channel, 1, Int::plus)!! <= 2 }
    }

    /** Satu video langganan tiap tiga video serupa. */
    private fun mix(mine: List<Video>, extra: List<Video>): List<Video> {
        val own = mine.iterator()
        val mixed = extra.chunked(10).flatMap { if (own.hasNext()) it + own.next() else it }
        return (mixed + own.asSequence()).distinctBy { it.url }
    }

    /** Terutama video viral acak dari negara pengguna, diselingi yang serupa riwayat; langganan hanya sedikit. */
    suspend fun feed(subs: List<String>, liked: List<Video>): List<Video> {
        // Akun YouTube terhubung: FYP asli; algoritma app di bawah hanya cadangan
        if (YtAccount.on) runCatching { YtAccount.home() }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { return it }
        val watched = Region.watched()
        val mine = gather(subs.shuffled().take(1)) { channel(it).take(2) }.shuffled().take(1)
        val seeds = (watched.take(6) + liked.shuffled().take(3)).distinctBy { it.url }.shuffled().take(4)
        val similar = discover(gather(seeds) { related(it.url) }, subs, liked).take(20)
        val viral = discover(popular(), subs, liked)
        val old = watched.map { Cloud.key(it.url) }.toSet()
        val extra = Region.rank((viral + similar).filter { Cloud.key(it.url) !in old })
        return Region.unseen(mix(mine, extra)).take(60).also { Region.markSeen(it) }
    }

    suspend fun shorts(subs: List<String>, liked: List<Video>): List<Video> {
        if (YtAccount.on) runCatching { YtAccount.shorts() }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { return it }
        val mine = gather(subs.shuffled().take(1)) { channel(it, ChannelTabs.SHORTS).take(1) }
        val seeds = (Region.watched().take(4) + liked.shuffled().take(3)).distinctBy { it.url }.shuffled().take(3)
        val topics = if (Region.country == "ID") listOf("lucu", "viral", "fyp", "game", "kuliner", "kucing", "musik", "olahraga", "komedi", "horor")
        else listOf("funny", "viral", "fyp", "game", "food", "cat", "music", "sports", "comedy", "horror")
        val queries = topics.shuffled().take(4).map { "#shorts $it ${Region.name}" } + seeds.map { "${keywords(it.title)} #shorts" }
        val extra = discover(gather(queries) { findShorts(it).take(10) }, subs, liked)
        return Region.unseen(mix(mine, Region.rank(extra))).also { Region.markSeen(it) }
    }

    private val infoCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, StreamInfo>>()

    // Cache 10 menit agar Shorts berikutnya bisa disiapkan lebih dulu
    suspend fun info(url: String): StreamInfo =
        infoCache[url]?.takeIf { System.currentTimeMillis() - it.first < 600_000 }?.second
            ?: io { YtStream.load(url) }.also { infoCache[url] = System.currentTimeMillis() to it }

    fun forget(url: String) { infoCache.remove(url) }

    private suspend fun commentPage(token: String) = io { YtParse.comments(api("next", "continuation", token)) }

    /** Jumlah komentar dan komentar teratas. */
    suspend fun topComment(url: String): Pair<Int, Comment?> {
        val token = info(url).comments ?: return -1 to null
        return io {
            val page = api("next", "continuation", token)
            YtParse.commentCount(page) to YtParse.comments(page).first.firstOrNull()
        }
    }

    private val avatars = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** Cadangan bila komentar datang tanpa foto: ambil dari channel penulisnya. */
    suspend fun avatar(channel: String): String? = avatars[channel]
        ?: runCatching { channelInfo(channel).avatar }.getOrNull()?.also { avatars[channel] = it }

    /** Komentar asli YouTube (hanya baca). */
    suspend fun comments(url: String): List<Comment> = info(url).comments?.let { commentPage(it).first }.orEmpty()

    /** Balasan sebuah komentar; nilai kedua = halaman berikutnya bila masih ada. */
    suspend fun replies(url: String, page: String): Pair<List<Comment>, String?> = commentPage(page)
}
