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
    val viewCount: Long = -1L,
    val uploadedAtMs: Long = 0L,
)

fun List<Image>.best(): String? = maxByOrNull { it.height }?.url

fun List<Image>.medium(): String? = filter { it.height >= 180 }.minByOrNull { it.height }?.url ?: best()

fun StreamInfoItem.video(channelName: String = "", channelLink: String = "", channelAvatar: String? = null) = Video(
    url, name,
    uploaderName?.takeIf { it.isNotEmpty() } ?: channelName,
    uploaderUrl?.takeIf { it.isNotEmpty() } ?: channelLink,
    thumbnails.medium(), duration, uploaderAvatars.best() ?: channelAvatar,
    viewCount,
    runCatching { uploadDate?.offsetDateTime()?.toInstant()?.toEpochMilli() ?: 0L }.getOrDefault(0L),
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
    @Volatile
    private var rotationRound = 0

    fun rotateQueries() { rotationRound++ }

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }

    private fun countryCode() = Region.country.ifBlank { "ID" }
    private fun langCode() = Region.language.ifBlank { "id" }

    private fun find(query: String): List<StreamInfoItem> {
        val extractor = yt.getSearchExtractor(query).apply {
            forceContentCountry(ContentCountry(countryCode()))
            forceLocalization(Localization(langCode(), countryCode()))
            fetchPage()
        }
        return extractor.initialPage.items.filterIsInstance<StreamInfoItem>()
    }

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

    private val coldStartSeeds = listOf(
        "podcast indonesia", "gaming indonesia", "vlog terbaru", "musik indo", "viral hari ini",
        "kuliner indonesia", "komedi indonesia", "berita viral indonesia", "horor indonesia", "timnas indonesia",
    )

    private val trendTriggers = listOf("viral", "terbaru", "hari ini", "minggu ini")

    /** Filter video yang diunggah dalam rentang [maxDays] hari terakhir bila tanggal unggah tersedia. */
    private fun List<Video>.preferRecent(maxDays: Long = 7L): List<Video> {
        val cutoff = System.currentTimeMillis() - maxDays * 24 * 60 * 60 * 1000
        val recent = filter { it.uploadedAtMs == 0L || it.uploadedAtMs >= cutoff }
        return if (recent.size >= 4) recent else this
    }

    /** 30% Trending Lokal Nasional (kiosk mostPopular region ID + kueri viral nasional). */
    private suspend fun trendingLocal(): List<Video> {
        val fromKiosk = runCatching {
            io {
                val kiosk = yt.kioskList.defaultKioskExtractor.apply {
                    forceContentCountry(ContentCountry(countryCode()))
                    forceLocalization(Localization(langCode(), countryCode()))
                    fetchPage()
                }
                kiosk.initialPage.items.filterIsInstance<StreamInfoItem>()
                    .filter { !it.isShort() }
                    .map { it.video() }
            }
        }.getOrDefault(emptyList())

        val nationalQueries = if (countryCode() == "ID") {
            listOf(
                "viral indonesia hari ini", "trending indonesia terbaru", "berita viral indonesia",
                "hiburan indonesia terbaru", "podcast indonesia terbaru", "musik indonesia terbaru",
                "komedi indonesia ngakak", "kuliner viral indonesia",
            )
        } else {
            listOf("viral today", "trending", "news", "comedy", "music", "podcast").map { "$it ${Region.name}" }
        }
        val offset = (rotationRound * 3) % nationalQueries.size
        val picked = List(3) { i -> nationalQueries[(offset + i) % nationalQueries.size] }
        val fromSearch = gather(picked) { query ->
            io {
                find(query)
                    .filter { !it.isShort() && (it.viewCount < 0 || it.viewCount >= 10_000) }
                    .map { it.video() }
            }.preferRecent(7L).take(10)
        }
        return (fromKiosk + fromSearch).distinctBy { Cloud.key(it.url) }
    }

    /** 50% Viral Sesuai Minat (Personalized Real-Time Viral) dengan query rotation & Cold Start. */
    private suspend fun personalizedViral(watched: List<Video>, liked: List<Video>): List<Video> {
        val userTopics = Cloud.topUserTopics(6)
        val trigger = trendTriggers[rotationRound % trendTriggers.size]

        val queries = if (userTopics.isNotEmpty()) {
            val rotated = userTopics.drop(rotationRound % userTopics.size) + userTopics.take(rotationRound % userTopics.size)
            rotated.take(4).mapIndexed { idx, topic ->
                val t = trendTriggers[(rotationRound + idx) % trendTriggers.size]
                if ("indonesia" in topic.lowercase() || "indo" in topic.lowercase()) "$topic $t"
                else "$topic $t indonesia"
            }
        } else {
            // Cold Start: pengguna baru tanpa riwayat
            val offset = (rotationRound * 4) % coldStartSeeds.size
            List(4) { i ->
                val seed = coldStartSeeds[(offset + i) % coldStartSeeds.size]
                "$seed $trigger"
            }
        }

        val fromTopics = gather(queries) { query ->
            io {
                find(query)
                    .filter { !it.isShort() }
                    .map { it.video() }
            }.preferRecent(7L).take(10)
        }

        // Tambah sedikit video terkait dari riwayat/like terbaru
        val seeds = (watched.take(4) + liked.shuffled().take(2)).distinctBy { it.url }.shuffled().take(2)
        val fromRelated = gather(seeds) { related(it.url).take(8) }

        return (fromTopics + fromRelated).distinctBy { Cloud.key(it.url) }
    }

    private suspend fun <T> gather(items: List<T>, load: suspend (T) -> List<Video>): List<Video> = coroutineScope {
        items.map { async { runCatching { load(it) }.getOrDefault(emptyList()) } }.awaitAll().flatten()
    }

    private fun StreamInfoItem.isShort() = isShortFormContent || duration in 1L..62L

    private suspend fun related(url: String): List<Video> =
        info(url).relatedItems.filterIsInstance<StreamInfoItem>().filterNot { it.isShort() }.map { it.video() }

    private suspend fun findShorts(query: String): List<Video> = io {
        find(query).filter { it.isShort() }.map { it.video() }
    }.preferRecent(7L)

    private fun keywords(title: String) = title.lowercase().split(Regex("[^\\p{L}\\p{N}]+"))
        .filter { it.length > 3 && it != "shorts" && it != "video" }.take(3).joinToString(" ")

    /** Saring kandidat discovery: tidak mengulang channel langganan agar komposisi 80:20 terjaga. */
    private fun discover(found: List<Video>, subs: List<String>, liked: List<Video>): List<Video> {
        val followed = subs.filter { it.isNotEmpty() }.map { Cloud.key(it) }.toSet()
        val likedIds = liked.map { Cloud.key(it.url) }.toSet()
        return found.filter { Cloud.key(it.channelUrl) !in followed && Cloud.key(it.url) !in likedIds }
            .distinctBy { Cloud.key(it.url) }
    }

    /** Sisipkan maksimal 1–2 video langganan (maks 20%) di sela-sela 80% discovery. */
    private fun mix(mine: List<Video>, discovery: List<Video>): List<Video> {
        if (mine.isEmpty()) return discovery
        val own = mine.iterator()
        val mixed = discovery.chunked(6).flatMap { chunk ->
            if (own.hasNext()) chunk + own.next() else chunk
        }
        return (mixed + own.asSequence()).distinctBy { Cloud.key(it.url) }
    }

    /**
     * Feed FYP utama (80% Discovery : 20% Subscriptions):
     * - 50% Viral sesuai minat (personalized real-time viral + cold start)
     * - 30% Trending lokal nasional (region ID)
     * - 20% Subscriptions (dibatasi maks 1–2 video terbaru)
     */
    suspend fun feed(subs: List<String>, liked: List<Video>, excludeIds: Set<String> = emptySet()): List<Video> {
        val watched = Region.watched()
        val oldWatched = watched.map { Cloud.key(it.url) }.toSet()
        val excluded = excludeIds + oldWatched

        // 20% Subscriptions: dibatasi maksimal 2 video terbaru dari channel yang di-subscribe
        val subVideos = gather(subs.shuffled().take(2)) { channel(it).take(1) }
            .let { Region.unseen(it, excluded) }
            .take(2)

        // 50% Personalized Real-Time Viral
        val personal = discover(personalizedViral(watched, liked), subs, liked)
            .let { Region.unseen(Region.rank(it), excluded) }
            .take(20)

        // 30% Trending Lokal Nasional
        val personalIds = personal.map { Cloud.key(it.url) }.toSet()
        val trending = discover(trendingLocal(), subs, liked)
            .let { Region.unseen(Region.rank(it), excluded + personalIds) }
            .take(12)

        val discovery = Region.rank(personal + trending)
        val combined = Region.unseen(mix(subVideos, discovery), excluded).take(36)
        Region.markSeen(combined)
        return combined
    }

    /** Muat halaman berikutnya untuk infinite scroll HomeScreen dengan rotasi kueri otomatis. */
    suspend fun feedMore(subs: List<String>, liked: List<Video>, alreadyShown: Set<String>): List<Video> {
        rotateQueries()
        return feed(subs, liked, excludeIds = alreadyShown)
    }

    /**
     * Feed Shorts FYP:
     * - Menggabungkan "#shorts indonesia", "shorts viral", dan "[topUserTopic] #shorts"
     * - Filter waktu 7 hari terakhir + ranking lokalitas + anti-duplikat ketat
     */
    suspend fun shorts(subs: List<String>, liked: List<Video>, excludeIds: Set<String> = emptySet()): List<Video> {
        rotateQueries()
        val mine = gather(subs.shuffled().take(1)) { channel(it, ChannelTabs.SHORTS).take(1) }.take(1)
        val userTopics = Cloud.topUserTopics(4)
        val seeds = (Region.watched().take(3) + liked.shuffled().take(2)).distinctBy { it.url }.shuffled().take(2)

        val baseQueries = if (countryCode() == "ID") {
            listOf("#shorts indonesia", "shorts viral hari ini", "shorts lucu indonesia", "shorts fyp indonesia")
        } else {
            listOf("#shorts ${Region.name}", "shorts viral today", "shorts funny ${Region.name}")
        }
        val topicQueries = if (userTopics.isNotEmpty()) {
            userTopics.shuffled().take(3).map { "$it #shorts" }
        } else {
            coldStartSeeds.shuffled().take(3).map { "$it #shorts" }
        }
        val seedQueries = seeds.mapNotNull { s -> keywords(s.title).takeIf { it.isNotBlank() }?.let { "$it #shorts" } }

        val queries = (baseQueries.shuffled().take(2) + topicQueries + seedQueries).distinct().take(5)
        val extra = discover(gather(queries) { findShorts(it).take(10) }, subs, liked)
        val ranked = Region.rank(extra)
        val result = Region.unseen(mix(mine, ranked), excludeIds).take(24)
        Region.markSeen(result)
        return result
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
