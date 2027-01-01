package com.potatube.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder

/** Satu format dari /player. [height] mengikuti label YouTube ("720p"), juga untuk video tegak. */
class Stream(
    val url: String, val mime: String, val codecs: String, val height: Int, val width: Int, val pixelHeight: Int,
    val fps: Int, val bitrate: Int, val init: String?, val index: String?, val sampleRate: Int, val channels: Int,
    val original: Boolean,
)

class StreamInfo(
    val name: String, val uploaderName: String, val uploaderUrl: String, val uploaderAvatar: String?,
    val thumbnail: String?, val duration: Long, val views: Long, val likes: String, val uploaded: String,
    val description: String, val related: List<Video>, val comments: String?,
    val muxed: List<Stream>, val video: List<Stream>, val audio: List<Stream>, val hls: String?, val live: Boolean,
)

/**
 * URL stream dari InnerTube /player. Memakai client VISIONOS: URL-nya langsung bisa diputar (tanpa
 * cipher dan poToken) dan tanpa iklan. Client ini tidak menerima cookie, jadi riwayat, suka, dan
 * subscribe dikirim terpisah lewat client WEB yang login (YtAccount).
 */
object YtStream {
    // Host sama seperti NewPipe: visitorData dari situs utama, player dari googleapis
    private const val SITE = "https://www.youtube.com/youtubei/v1/"
    private const val API = "https://youtubei.googleapis.com/youtubei/v1/"

    private class Client(val agent: String, val context: Map<String, String>)

    // shortcut: versi client ditulis tetap; naikkan di sini bila YouTube mulai menolak (403 / UNPLAYABLE)
    private val vision = Client(
        "com.google.visionos.youtube/1.04(RealityDevice17,1; U; CPU visionOS 26_6_0 like Mac OS X; ${Region.country})",
        mapOf(
            "clientName" to "VISIONOS", "clientVersion" to "1.04", "clientScreen" to "WATCH", "platform" to "MOBILE",
            "deviceMake" to "Apple", "deviceModel" to "RealityDevice17,1", "osName" to "visionOS", "osVersion" to "26.6.0.23O770",
        ),
    )

    // Cadangan untuk video "dibuat untuk anak-anak", yang tidak dilayani VISIONOS
    private val producer = Client(
        "com.google.ios.youtubeproducer/0.147.945 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
        mapOf(
            "clientName" to "IOS_PRODUCER", "clientVersion" to "0.147.945", "deviceMake" to "Apple",
            "deviceModel" to "iPhone16,2", "osName" to "iPhone", "osVersion" to "18.3.2.22D82",
        ),
    )

    @Volatile
    private var visitor: String? = null

    private fun nonce(length: Int): String {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        return String(CharArray(length) { alphabet.random() })
    }

    private fun context(client: Client, country: String, visitorData: String?): JSONObject {
        val info = JSONObject()
        client.context.forEach { (key, value) -> info.put(key, value) }
        info.put("hl", Region.language).put("gl", country).put("utcOffsetMinutes", 0)
        if (visitorData != null) info.put("visitorData", visitorData)
        return JSONObject().put("client", info)
            .put("request", JSONObject().put("internalExperimentFlags", JSONArray()).put("useSsl", true))
            .put("user", JSONObject().put("lockedSafetyMode", false))
    }

    private fun post(client: Client, url: String, body: JSONObject): JSONObject {
        val http = URL(url).openConnection() as HttpURLConnection
        http.connectTimeout = 20_000
        http.readTimeout = 30_000
        http.doOutput = true
        http.setRequestProperty("Content-Type", "application/json")
        http.setRequestProperty("User-Agent", client.agent)
        http.setRequestProperty("X-Goog-Api-Format-Version", "2")
        http.outputStream.use { it.write(body.toString().toByteArray()) }
        val code = http.responseCode
        check(code == 200) { "YouTube menjawab $code" }
        return JSONObject(http.inputStream.bufferedReader().use { it.readText() })
    }

    private fun request(client: Client, country: String, id: String): Pair<JSONObject, String> {
        val data = visitor ?: post(client, "${SITE}visitor_id?prettyPrint=false", JSONObject().put("context", context(client, country, null)))
            .getJSONObject("responseContext").getString("visitorData").also { visitor = it }
        val cpn = nonce(16)
        val body = JSONObject().put("context", context(client, country, data))
            .put("videoId", id).put("cpn", cpn).put("contentCheckOk", true).put("racyCheckOk", true)
        val response = post(client, "${API}player?prettyPrint=false&t=${nonce(12)}&id=$id", body)
        val status = response.optJSONObject("playabilityStatus")
        if (status?.optString("status") != "OK") {
            throw ContentNotAvailableException(status?.optString("reason").orEmpty().ifEmpty { "Video tidak tersedia" })
        }
        // YouTube kadang menukar jawaban dengan video lain ("perbarui aplikasi")
        if (response.optJSONObject("videoDetails")?.optString("videoId") != id) {
            throw ContentNotAvailableException("Jawaban player tidak cocok")
        }
        return response to cpn
    }

    // Tiap percobaan berikutnya memakai visitorData baru (mengatasi "confirm you're not a bot")
    private fun player(id: String): Pair<JSONObject, String> {
        var failure: Exception? = null
        val attempts = listOf(vision to Region.country, vision to Region.country, producer to Region.country, vision to "US")
        for ((client, country) in attempts) {
            try {
                return request(client, country, id)
            } catch (e: Exception) {
                failure = e
                visitor = null
            }
        }
        throw failure!!
    }

    fun formats(data: JSONObject?, key: String, cpn: String): List<Stream> {
        val list = data?.optJSONArray(key) ?: return emptyList()
        return (0 until list.length()).mapNotNull { i ->
            val f = list.getJSONObject(i)
            val url = f.optString("url")
            // Tanpa URL langsung (cipher/SABR), DRM, atau OTF: tidak bisa diputar
            if (url.isEmpty() || f.has("drmFamilies") || f.optString("type") == "FORMAT_STREAM_TYPE_OTF") return@mapNotNull null
            val mime = f.optString("mimeType")
            fun range(name: String) = f.optJSONObject(name)?.let { "${it.optString("start")}-${it.optString("end")}" }
            val tags = URLDecoder.decode(url.substringAfter("xtags=", "").substringBefore('&'), "UTF-8")
            Stream(
                "$url&cpn=$cpn", mime.substringBefore(';'), mime.substringAfter("codecs=\"", "").substringBefore('"'),
                f.optString("qualityLabel").substringBefore('p').toIntOrNull() ?: f.optInt("height"),
                f.optInt("width"), f.optInt("height"), f.optInt("fps"), f.optInt("bitrate"),
                range("initRange"), range("indexRange"),
                f.optString("audioSampleRate").toIntOrNull() ?: 0, f.optInt("audioChannels"),
                !f.optBoolean("isDrc") && listOf("dubbed", "descriptive", "secondary").none { "acont=$it" in tags },
            )
        }
    }

    suspend fun load(url: String): StreamInfo = coroutineScope {
        val id = Cloud.key(url).substringBefore('?')
        // Judul, channel, suka, komentar, dan video terkait; bila gagal video tetap diputar
        val next = async {
            val body = JSONObject().put("videoId", id).put("contentCheckOk", true).put("racyCheckOk", true)
            runCatching { YtParse.watch(YtAccount.data("next", body)) }.getOrNull()
        }
        val (response, cpn) = withContext(Dispatchers.IO) { player(id) }
        val details = response.getJSONObject("videoDetails")
        val streaming = response.optJSONObject("streamingData")
        val watch = next.await()
        val adaptive = formats(streaming, "adaptiveFormats", cpn)
        val channelId = watch?.channelId ?: details.optString("channelId")
        StreamInfo(
            name = watch?.title?.ifEmpty { null } ?: details.optString("title"),
            uploaderName = watch?.channel?.ifEmpty { null } ?: details.optString("author"),
            uploaderUrl = if (channelId.isEmpty()) "" else "https://www.youtube.com/channel/$channelId",
            uploaderAvatar = watch?.avatar,
            thumbnail = YtParse.image(details.opt("thumbnail")) ?: "https://i.ytimg.com/vi/$id/hqdefault.jpg",
            duration = details.optString("lengthSeconds").toLongOrNull() ?: 0L,
            views = details.optString("viewCount").toLongOrNull() ?: 0L,
            likes = watch?.likes ?: "0",
            uploaded = watch?.date.orEmpty(),
            description = details.optString("shortDescription"),
            related = watch?.related.orEmpty(),
            comments = watch?.comments,
            muxed = formats(streaming, "formats", cpn),
            video = adaptive.filter { it.mime.startsWith("video/") },
            audio = adaptive.filter { it.mime.startsWith("audio/") },
            hls = streaming?.optString("hlsManifestUrl")?.ifEmpty { null },
            live = details.optBoolean("isLive"),
        )
    }
}
