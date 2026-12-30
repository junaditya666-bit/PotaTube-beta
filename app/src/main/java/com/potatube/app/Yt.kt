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
)

fun List<Image>.best(): String? = maxByOrNull { it.height }?.url

fun List<Image>.medium(): String? = filter { it.height >= 180 }.minByOrNull { it.height }?.url ?: best()

fun StreamInfoItem.video(channelName: String = "", channelLink: String = "", channelAvatar: String? = null) = Video(
    url, name,
    uploaderName?.takeIf { it.isNotEmpty() } ?: channelName,
    uploaderUrl?.takeIf { it.isNotEmpty() } ?: channelLink,
    thumbnails.medium(), duration, uploaderAvatars.best() ?: channelAvatar,
)

class Comment(val name: String, val text: String, val avatar: String?, val thread: Page?, val count: Int, val channel: String?) {
    var open by mutableStateOf(false)
    var busy by mutableStateOf(false)
    var replies by mutableStateOf(emptyList<Comment>())
    var next by mutableStateOf(thread)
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

    // YouTube sudah menghapus halaman Trending, jadi "populer" diambil lewat pencarian acak
    private suspend fun popular(): List<Video> = (
        if (Region.country == "ID") listOf("trending indonesia", "musik indonesia terbaru", "berita indonesia hari ini", "game indonesia", "komedi indonesia", "viral hari ini")
        else listOf("trending", "viral", "music", "news", "funny").map { "$it ${Region.name}" }
        ).shuffled().take(3).flatMap { search(it) }.distinctBy { it.url }.shuffled()

    private suspend fun <T> gather(items: List<T>, load: suspend (T) -> List<Video>): List<Video> = coroutineScope {
        items.map { async { runCatching { load(it) }.getOrDefault(emptyList()) } }.awaitAll().flatten()
    }

    private fun StreamInfoItem.isShort() = isShortFormContent || duration in 1L..62L

    private suspend fun related(url: String): List<Video> =
        info(url).relatedItems.filterIsInstance<StreamInfoItem>().filterNot { it.isShort() }.map { it.video() }

    private suspend fun findShorts(query: String): List<Video> = io { find(query).filter { it.isShort() }.map { it.video() } }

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

    /** Terutama video serupa dari riwayat, suka, dan langganan; disaring sesuai negara. */
    suspend fun feed(subs: List<String>, liked: List<Video>): List<Video> {
        val watched = Region.watched()
        val mine = gather(subs.shuffled().take(2)) { channel(it).take(2) }.shuffled()
        val seeds = (watched.take(5) + liked.shuffled().take(4) + mine.take(3)).distinctBy { it.url }.shuffled().take(8)
        val similar = gather(seeds) { related(it.url) } +
            gather(seeds.take(4)) { seed -> search(keywords(seed.title)).filter { it.duration !in 1L..62L } }
        val old = watched.map { Cloud.key(it.url) }.toSet()
        var extra = discover(similar, subs, liked).filter { Cloud.key(it.url) !in old }
        extra = (extra.take(40) + popular()).distinctBy { Cloud.key(it.url) }.shuffled()
        return Region.unseen(mix(mine, Region.rank(extra))).take(60).also { Region.markSeen(it) }
    }

    suspend fun shorts(subs: List<String>, liked: List<Video>): List<Video> {
        val mine = gather(subs.shuffled().take(2)) { channel(it, ChannelTabs.SHORTS).take(1) }.shuffled()
        val seeds = (Region.watched().take(4) + liked.shuffled().take(3) + gather(subs.shuffled().take(2)) { channel(it).take(2) })
            .distinctBy { it.url }.shuffled().take(6)
        var extra = discover(gather(seeds) { findShorts("${keywords(it.title)} #shorts").take(10) }, subs, liked)
        if (extra.size < 16) {
            val topics = if (Region.country == "ID") listOf("lucu", "viral", "game", "masak", "kucing", "musik")
            else listOf("funny", "viral", "game", "cooking", "cat", "music")
            val random = topics.shuffled().take(3).map { "#shorts $it ${Region.name}" }
            extra = (extra + discover(gather(random) { findShorts(it) }, subs, liked)).distinctBy { it.url }
        }
        return Region.unseen(mix(mine, Region.rank(extra))).also { Region.markSeen(it.take(12)) }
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
