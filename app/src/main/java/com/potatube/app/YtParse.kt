package com.potatube.app

import org.json.JSONArray
import org.json.JSONObject

/** Pembaca respons InnerTube. Susunannya sering berubah, jadi dicari di seluruh pohon JSON, bukan lewat jalur tetap. */
object YtParse {
    // Kunjungi semua objek berurutan; [visit] mengembalikan true bila objek sudah dipakai. Iklan dilewati.
    private fun walk(node: Any?, visit: (String, JSONObject) -> Boolean) {
        when (node) {
            is JSONObject -> node.keys().forEach { key ->
                val child = node.opt(key)
                if (key != "adSlotRenderer" && (child !is JSONObject || !visit(key, child))) walk(child, visit)
            }
            is JSONArray -> for (i in 0 until node.length()) walk(node.opt(i), visit)
        }
    }

    /** Nilai pertama bernama [name] di mana pun di dalam pohon. */
    fun find(node: Any?, name: String): Any? {
        when (node) {
            is JSONObject -> {
                node.opt(name)?.let { return it }
                node.keys().forEach { key -> find(node.opt(key), name)?.let { return it } }
            }
            is JSONArray -> for (i in 0 until node.length()) find(node.opt(i), name)?.let { return it }
        }
        return null
    }

    fun text(node: Any?): String {
        val o = node as? JSONObject ?: return ""
        val runs = o.optJSONArray("runs")
        return if (runs != null) (0 until runs.length()).joinToString("") { runs.optJSONObject(it)?.optString("text").orEmpty() }
        else o.optString("simpleText", o.optString("content"))
    }

    // Daftar gambar berurutan dari kecil ke besar: ambil yang terakhir
    private fun image(node: Any?): String? {
        val list = (find(node, "thumbnails") ?: find(node, "sources")) as? JSONArray ?: return null
        val url = list.optJSONObject(list.length() - 1)?.optString("url").orEmpty()
        return if (url.startsWith("//")) "https:$url" else url.ifEmpty { null }
    }

    private val clockText = Regex("(\\d+:)?\\d{1,2}:\\d{2}")

    private fun seconds(value: String): Long =
        if (clockText.matches(value)) value.split(":").fold(0L) { sum, part -> sum * 60 + part.toLong() } else 0L

    private fun channelUrl(id: String) = "https://www.youtube.com/channel/$id"

    private fun video(id: String, title: String, channel: String, channelId: String?, thumb: String?, length: Long = 0, avatar: String? = null) = Video(
        "https://www.youtube.com/watch?v=$id", title, channel,
        channelId?.takeIf { it.startsWith("UC") }?.let { channelUrl(it) }.orEmpty(),
        thumb ?: "https://i.ytimg.com/vi/$id/hqdefault.jpg", length, avatar,
    )

    // Susunan lama: videoRenderer dan saudaranya
    private fun renderer(r: JSONObject): Video? {
        val id = r.optString("videoId").ifEmpty { return null }
        val by = r.optJSONObject("longBylineText") ?: r.optJSONObject("ownerText") ?: r.optJSONObject("shortBylineText")
        val time = text(r.opt("lengthText")).ifEmpty { text(find(find(r, "thumbnailOverlayTimeStatusRenderer"), "text")) }
        return video(
            id, text(r.opt("title") ?: r.opt("headline")), text(by), find(by, "browseId") as? String,
            image(r.opt("thumbnail")), seconds(time), image(r.opt("channelThumbnailSupportedRenderers")),
        )
    }

    // Susunan baru: lockupViewModel
    private fun lockup(r: JSONObject): Video? {
        val id = r.optString("contentId")
        if (id.isEmpty() || r.optString("contentType") != "LOCKUP_CONTENT_TYPE_VIDEO") return null
        val meta = find(r, "lockupMetadataViewModel") as? JSONObject
        val rows = find(meta, "metadataRows")
        var length = 0L
        walk(r.opt("contentImage")) { key, badge ->
            if (key == "thumbnailBadgeViewModel" && length == 0L) length = seconds(badge.optString("text"))
            false
        }
        return video(
            id, text(meta?.opt("title")), text(find(rows, "text")),
            (find(meta?.opt("image"), "browseId") ?: find(rows, "browseId")) as? String,
            image(r.opt("contentImage")), length, image(meta?.opt("image")),
        )
    }

    private fun short(r: JSONObject): Video? {
        val id = find(r, "videoId") as? String ?: return null
        return video(id, text(find(r, "primaryText") ?: r.opt("headline")), "", null, image(r))
    }

    private fun collect(root: JSONObject, pick: (String, JSONObject) -> Video?): List<Video> {
        val found = LinkedHashMap<String, Video>()
        walk(root) { key, r -> pick(key, r)?.let { found.getOrPut(it.url) { it }; true } ?: false }
        return found.values.toList()
    }

    /** Video biasa (bukan Shorts), berurutan seperti di YouTube. */
    fun videos(root: JSONObject): List<Video> = collect(root) { key, r ->
        when (key) {
            "videoRenderer", "gridVideoRenderer", "compactVideoRenderer", "playlistVideoRenderer", "videoWithContextRenderer" -> renderer(r)
            "lockupViewModel" -> lockup(r)
            else -> null
        }
    }

    fun shorts(root: JSONObject): List<Video> = collect(root) { key, r ->
        when (key) {
            "shortsLockupViewModel", "reelItemRenderer", "reelWatchEndpoint" -> short(r)
            else -> null
        }
    }

    /** Channel yang disubscribe; url = URL channel. */
    fun channels(root: JSONObject): List<Video> = collect(root) { key, r ->
        val id = when (key) {
            "channelRenderer", "gridChannelRenderer" -> r.optString("channelId")
            "lockupViewModel" -> r.optString("contentId").takeIf { r.optString("contentType") == "LOCKUP_CONTENT_TYPE_CHANNEL" }.orEmpty()
            else -> ""
        }
        if (id.isEmpty()) null else {
            val name = text(r.opt("title") ?: find(r, "title"))
            Video(channelUrl(id), name, name, channelUrl(id), image(r.opt("thumbnail") ?: r.opt("contentImage")))
        }
    }

    /** Token halaman berikutnya (yang paling bawah). */
    fun next(root: JSONObject): String? {
        var token: String? = null
        walk(root) { key, r ->
            if (key != "continuationItemRenderer") return@walk false
            (find(r, "token") as? String)?.let { token = it }
            true
        }
        return token
    }
}
