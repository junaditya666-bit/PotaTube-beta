package com.potatube.app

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

fun StreamInfoItem.video(channelName: String = "", channelLink: String = "", channelAvatar: String? = null) = Video(
    url, name,
    uploaderName?.takeIf { it.isNotEmpty() } ?: channelName,
    uploaderUrl?.takeIf { it.isNotEmpty() } ?: channelLink,
    thumbnails.best(), duration, uploaderAvatars.best() ?: channelAvatar,
)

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
    private suspend fun popular(): List<Video> =
        listOf("trending indonesia", "musik terbaru", "berita hari ini", "game populer", "komedi indonesia", "teknologi terbaru")
            .shuffled().take(2).flatMap { search(it) }.distinctBy { it.url }.shuffled()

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

    /** Selang-seling: satu dari langganan, satu rekomendasi. */
    private fun mix(mine: List<Video>, extra: List<Video>) =
        (0 until maxOf(mine.size, extra.size)).flatMap { listOfNotNull(mine.getOrNull(it), extra.getOrNull(it)) }
            .distinctBy { it.url }

    /** Langganan dicampur video serupa dari channel lain; tanpa acuan (atau gagal), video populer. */
    suspend fun feed(subs: List<String>, liked: List<Video>): List<Video> {
        val mine = gather(subs.shuffled().take(8)) { channel(it).take(6) }.shuffled()
        val seeds = liked.shuffled().take(4) + mine.take(3)
        val extra = discover(gather(seeds) { related(it.url) }, subs, liked)
        return mix(mine.take(30), extra.take(30)).ifEmpty { popular() }
    }

    suspend fun shorts(subs: List<String>, liked: List<Video>): List<Video> {
        val mine = gather(subs.shuffled().take(2)) { channel(it, ChannelTabs.SHORTS).take(5) }.shuffled()
        // Shorts serupa dicari dari kata kunci judul video yang disukai dan milik langganan
        val seeds = liked.shuffled().take(3) + gather(subs.shuffled().take(2)) { channel(it).take(2) }
        var extra = discover(gather(seeds) { findShorts("${keywords(it.title)} #shorts").take(8) }, subs, liked)
        if (extra.size < 8) {
            val random = listOf("#shorts lucu", "#shorts indonesia", "#shorts viral", "#shorts game", "#shorts masak", "#shorts kucing")
                .shuffled().take(2)
            extra = extra + discover(gather(random) { findShorts(it) }, subs, liked)
        }
        return mix(mine, extra)
    }

    private val infoCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, StreamInfo>>()

    // Cache 10 menit agar Shorts berikutnya bisa disiapkan lebih dulu
    suspend fun info(url: String): StreamInfo =
        infoCache[url]?.takeIf { System.currentTimeMillis() - it.first < 600_000 }?.second
            ?: io { StreamInfo.getInfo(yt, url) }.also { infoCache[url] = System.currentTimeMillis() to it }

    /** Komentar YouTube (hanya baca) sebagai pasangan nama dan isi. */
    suspend fun comments(url: String): List<Pair<String, String>> = io {
        CommentsInfo.getInfo(yt, url)?.relatedItems
            ?.map { it.uploaderName.orEmpty() to it.commentText.content.orEmpty() }.orEmpty()
    }
}
