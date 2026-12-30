package com.potatube.app

import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.localization.ContentCountry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.channel.ChannelInfo
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabs
import org.schabi.newpipe.extractor.comments.CommentsInfo
import org.schabi.newpipe.extractor.comments.CommentsInfoItem
import org.schabi.newpipe.extractor.Page
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.net.HttpURLConnection
import java.net.URL

const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"

data class Video(
    val url: String,
    val title: String,
    val channel: String = "",
    val channelUrl: String = "",
    val thumb: String? = null,
    val duration: Long = 0,
    val avatar: String? = null,
    /** Jumlah view & waktu unggah dari hasil pencarian (-1/null bila tidak diketahui). */
    val views: Long = -1,
    val publishedMs: Long? = null,
)

fun List<Image>.best(): String? = maxByOrNull { it.height }?.url

fun List<Image>.medium(): String? = filter { it.height >= 180 }.minByOrNull { it.height }?.url ?: best()

fun StreamInfoItem.video(channelName: String = "", channelLink: String = "", channelAvatar: String? = null) = Video(
    url, name,
    uploaderName?.takeIf { it.isNotEmpty() } ?: channelName,
    uploaderUrl?.takeIf { it.isNotEmpty() } ?: channelLink,
    thumbnails.medium(), duration, uploaderAvatars.best() ?: channelAvatar,
    viewCount, uploadDate?.instant?.toEpochMilli(),
)

class Comment(val name: String, val text: String, val avatar: String?, val thread: Page?, val count: Int, val channel: String?) {
    var open by mutableStateOf(false)
    var busy by mutableStateOf(false)
    var replies by mutableStateOf(emptyList<Comment>())
    var next by mutableStateOf(thread)
    var shown by mutableStateOf(6)
}

/** Pengunduh HTTP yang dipakai NewPipeExtractor. */
object Http : Downloader() {
    override fun execute(request: Request): Response {
        val c = URL(request.url()).openConnection() as HttpURLConnection
        c.requestMethod = request.httpMethod()
        c.connectTimeout = 20_000
        c.readTimeout = 30_000
        c.setRequestProperty("User-Agent", UA)
        request.headers().forEach { (name, values) ->
            values.forEachIndexed { i, v -> if (i == 0) c.setRequestProperty(name, v) else c.addRequestProperty(name, v) }
        }
        request.dataToSend()?.let { body ->
            c.doOutput = true
            c.outputStream.use { it.write(body) }
        }
        val code = c.responseCode
        if (code == 429) throw ReCaptchaException("YouTube membatasi permintaan (429)", request.url())
        val text = (if (code >= 400) c.errorStream else c.inputStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
        return Response(code, c.responseMessage, c.headerFields.filterKeys { it != null }, text, c.url.toString())
    }
}

object Yt {
    private val yt get() = ServiceList.YouTube

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }

    private fun find(query: String) = yt.getSearchExtractor(query).apply { fetchPage() }
        .initialPage.items.filterIsInstance<StreamInfoItem>()

    /** Tebakan kata pencarian asli YouTube. */
    suspend fun suggest(text: String): List<String> = io { yt.suggestionExtractor.suggestionList(text) }

    suspend fun search(query: String): List<Video> = io { find(query).map { it.video() } }

    suspend fun channel(url: String, tab: String = ChannelTabs.VIDEOS): List<Video> = io {
        val info = ChannelInfo.getInfo(yt, url)
        val link = info.tabs.firstOrNull { tab in it.contentFilters } ?: return@io emptyList<Video>()
        ChannelTabInfo.getInfo(yt, link).relatedItems.filterIsInstance<StreamInfoItem>().map { it.video(info.name, url, info.avatars.best()) }
    }

    suspend fun playlists(url: String): List<Video> = io {
        val info = ChannelInfo.getInfo(yt, url)
        val link = info.tabs.firstOrNull { ChannelTabs.PLAYLISTS in it.contentFilters } ?: return@io emptyList<Video>()
        ChannelTabInfo.getInfo(yt, link).relatedItems.filterIsInstance<org.schabi.newpipe.extractor.playlist.PlaylistInfoItem>()
            .map { Video(it.url, it.name, info.name, url, it.thumbnails.best()) }
    }

    suspend fun playlist(url: String): List<Video> = io {
        org.schabi.newpipe.extractor.playlist.PlaylistInfo.getInfo(yt, url).relatedItems.map { it.video() }
    }

    // YouTube sudah menghapus halaman Trending: trending lokal diambil dari topik populer negara pengguna

    private suspend fun <T> gather(items: List<T>, load: suspend (T) -> List<Video>): List<Video> = coroutineScope {
        items.map { async { runCatching { load(it) }.getOrDefault(emptyList()) } }.awaitAll().flatten()
    }

    private val day = 86_400_000L

    private fun StreamInfoItem.isShort() = isShortFormContent || duration in 1L..62L

    /** Filter publishedAfter: hanya video yang diunggah dalam [days] hari terakhir (null = tidak diketahui, dibiarkan). */
    private fun StreamInfoItem.fresh(days: Int): Boolean {
        val date = uploadDate?.instant?.toEpochMilli() ?: return true
        return System.currentTimeMillis() - date <= days * day
    }

    // ---- Kandidat FYP: 50% viral sesuai minat, 30% trending lokal, 20% langganan ----

    /** Pemicu tren untuk query rotation agar tiap refresh memakai variasi kata kunci yang berbeda. */
    private val triggers = listOf("viral", "terbaru", "hari ini", "trending", "populer")

    /** Seed keyword lokal Indonesia untuk cold start (pengguna belum punya riwayat). */
    private val seeds = listOf(
        "podcast indonesia", "gaming indonesia", "vlog terbaru", "musik indo", "viral hari ini",
        "komedi indonesia", "kuliner indonesia", "berita indonesia", "olahraga indonesia", "teknologi indonesia",
    )

    /** Query viral personal: topik minat + pemicu tren bergiliran; cold start memakai seed lokal acak. */
    private fun viralQueries(short: Boolean, offset: Int = 0): List<String> {
        val topics = Taste.topUserTopics(4).ifEmpty { seeds.shuffled().take(4) }
        val tag = if (short) " #shorts" else ""
        return topics.mapIndexed { i, topic -> "$topic ${triggers[(i + offset) % triggers.size]}$tag" }
    }

    /** Trending lokal nasional (setara chart mostPopular region pengguna): topik populer negara. */
    private suspend fun popular(): List<Video> {
        val topics = if (Region.country == "ID") listOf("viral hari ini", "trending indonesia", "komedi indonesia", "kuliner viral indonesia",
            "musik indonesia terbaru", "berita viral indonesia", "game indonesia", "horor indonesia", "vlog seru indonesia",
            "podcast indonesia terbaru", "film pendek indonesia", "timnas indonesia", "otomotif indonesia", "hewan lucu indonesia", "dangdut terbaru")
        else listOf("viral", "trending", "comedy", "food", "music", "news", "gaming", "vlog", "sports", "movie", "podcast", "animals").map { "$it ${Region.name}" }
        return gather(topics.shuffled().take(6)) { query ->
            io { find(query).filter { !it.isShort() && (it.viewCount < 0 || it.viewCount >= 20_000) }.map { it.video() } }.shuffled().take(12)
        }
    }

    /** Rekomendasi dari channel lain: buang channel yang sudah di-subscribe/liked, maksimal 2 per channel. */
    private fun discover(found: List<Video>, subs: List<String>, liked: List<Video>): List<Video> {
        val followed = (subs + liked.map { it.channelUrl }).filter { it.isNotEmpty() }.map { Cloud.key(it) }.toSet()
        val seen = liked.map { Cloud.key(it.url) }.toSet()
        val perChannel = HashMap<String, Int>()
        return found.filter { Cloud.key(it.channelUrl) !in followed && Cloud.key(it.url) !in seen }
            .shuffled().groupBy { Cloud.key(it.url) }.values.sortedByDescending { it.size }.map { it.first() }
            .filter { perChannel.merge(it.channel, 1, Int::plus)!! <= 2 }
    }

    /** Satu video langganan tiap sepuluh video lain agar langganan tidak mendominasi. */
    private fun mix(mine: List<Video>, extra: List<Video>): List<Video> {
        val own = mine.iterator()
        val mixed = extra.chunked(10).flatMap { if (own.hasNext()) it + own.next() else it }
        return (mixed + own.asSequence()).distinctBy { it.url }
    }

    private fun rank(list: List<Video>) = Region.rank(
        list, list.associate { Cloud.key(it.url) to it.views }, list.associate { Cloud.key(it.url) to it.publishedMs },
    )

    /**
     * Feed beranda: 50% viral sesuai minat (publishedAfter 7 hari, query rotation),
     * 30% trending lokal nasional, 20% langganan (maks 1 channel, 2 video terbaru).
     */
    suspend fun feed(subs: List<String>, liked: List<Video>): List<Video> {
        val watched = Region.watched().map { Cloud.key(it.url) }.toSet()
        val viral = discover(gather(viralQueries(false)) { q ->
            io { find(q).filter { !it.isShort() && it.fresh(7) }.map { it.video() } }
        }, subs, liked).filterNot { Cloud.key(it.url) in watched }
        val trending = discover(popular(), subs, liked).filterNot { Cloud.key(it.url) in watched }
        val mine = gather(subs.shuffled().take(1)) { channel(it).take(2) }.shuffled().take(1)
        val pool = viral.take(30) + trending.take(18)
        return Region.unseen(mix(mine, rank(pool))).take(60).also { Region.markSeen(it) }
    }

    /** Halaman berikutnya untuk infinite scroll: query rotation dengan offset halaman agar kandidat berbeda. */
    suspend fun moreFeed(subs: List<String>, liked: List<Video>, page: Int): List<Video> {
        val watched = Region.watched().map { Cloud.key(it.url) }.toSet()
        val viral = discover(gather(viralQueries(false, page)) { q ->
            io { find(q).filter { !it.isShort() && it.fresh(7) }.map { it.video() } }
        }, subs, liked).filterNot { Cloud.key(it.url) in watched }
        val mine = gather(subs.shuffled().take(1)) { channel(it).take(2) }.shuffled().take(1)
        return Region.unseen(mix(mine, rank(viral))).take(60).also { Region.markSeen(it) }
    }

    /** Shorts: "#shorts indonesia", "shorts viral", "[topik] #shorts", publishedAfter 7 hari. */
    suspend fun shorts(subs: List<String>, liked: List<Video>): List<Video> {
        val mine = gather(subs.shuffled().take(1)) { channel(it, ChannelTabs.SHORTS).take(1) }
        val topics = Taste.topUserTopics(3)
        val queries = listOf("#shorts indonesia", "shorts viral", "#shorts ${Region.name}") +
            (if (topics.isEmpty()) seeds.shuffled().take(3).map { "$it #shorts" } else topics.map { "$it #shorts" })
        val extra = discover(gather(queries) { q ->
            io { find(q).filter { it.isShort() && it.fresh(7) }.map { it.video() } }.take(12)
        }, subs, liked)
        return Region.unseen(mix(mine, rank(extra))).also { Region.markSeen(it) }
    }

    private val infoCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, StreamInfo>>()

    // Cache 10 menit agar Shorts berikutnya bisa disiapkan lebih dulu
    suspend fun info(url: String): StreamInfo =
        infoCache[url]?.takeIf { System.currentTimeMillis() - it.first < 600_000 }?.second
            ?: io { extract(url) }.also { infoCache[url] = System.currentTimeMillis() to it }

    fun forget(url: String) { infoCache.remove(url) }

    // Coba ulang, lalu coba wilayah lain bila YouTube menjawab UNPLAYABLE
    private fun extract(url: String): StreamInfo = runCatching { StreamInfo.getInfo(yt, url) }
        .recoverCatching { StreamInfo.getInfo(yt, url) }
        .recoverCatching {
            StreamInfo.getInfo(yt.getStreamExtractor(url).apply {
                forceContentCountry(ContentCountry("US"))
                forceLocalization(Localization("en", "US"))
            })
        }.getOrThrow()

    /** Jumlah komentar dan komentar teratas. */
    suspend fun topComment(url: String): Pair<Int, Comment?> = io {
        val page = CommentsInfo.getInfo(yt, url)
        (page?.commentsCount ?: -1) to page?.relatedItems?.firstOrNull()?.comment()
    }

    private val avatars = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** Cadangan bila komentar datang tanpa foto: ambil dari channel penulisnya. */
    suspend fun avatar(channel: String): String? = avatars[channel] ?: runCatching {
        io { ChannelInfo.getInfo(yt, channel).avatars.best() }
    }.getOrNull()?.also { avatars[channel] = it }

    private fun CommentsInfoItem.comment() =
        Comment(uploaderName.orEmpty(), commentText.content.orEmpty(), uploaderAvatars.best(), replies, replyCount, uploaderUrl)

    /** Komentar asli YouTube (hanya baca). */
    suspend fun comments(url: String): List<Comment> = io {
        CommentsInfo.getInfo(yt, url)?.relatedItems?.map { it.comment() }.orEmpty()
    }

    /** Balasan sebuah komentar; nilai kedua = halaman berikutnya bila masih ada. */
    suspend fun replies(url: String, page: Page): Pair<List<Comment>, Page?> = io {
        val result = yt.getCommentsExtractor(url).getPage(page)
        result.items.map { it.comment() } to result.nextPage
    }
}
