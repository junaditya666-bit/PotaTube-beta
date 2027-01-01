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
    fun image(node: Any?): String? {
        val list = (find(node, "thumbnails") ?: find(node, "sources")) as? JSONArray ?: return null
        val url = list.optJSONObject(list.length() - 1)?.optString("url").orEmpty()
        return if (url.startsWith("//")) "https:$url" else url.ifEmpty { null }
    }

    private val clockText = Regex("(\\d+:)?\\d{1,2}:\\d{2}")

    private fun seconds(value: String): Long =
        if (clockText.matches(value)) value.split(":").fold(0L) { sum, part -> sum * 60 + part.toLong() } else 0L

    /** Angka penuh di awal teks ("1.234 x ditonton"); angka singkat ("1,2 jt") atau tanpa angka = -1. */
    fun count(value: String): Long =
        if (Regex("\\d\\s*(rb|jt|[KMB])\\b").containsMatchIn(value)) -1
        else value.trim().takeWhile { it.isDigit() || it == '.' || it == ',' }.filter { it.isDigit() }.toLongOrNull() ?: -1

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
        ).copy(views = count(text(r.opt("viewCountText"))), short = find(r.opt("navigationEndpoint"), "reelWatchEndpoint") != null)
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

    /** Hasil pencarian: video biasa dan rak Shorts. */
    fun search(root: JSONObject): List<Video> {
        val tiles = collect(root) { key, r ->
            if (key == "shortsLockupViewModel" || key == "reelItemRenderer") short(r) else null
        }.map { it.copy(short = true) }
        return (videos(root) + tiles).distinctBy { it.url }
    }

    /** Isi tab channel yang sedang terpilih, hanya bila alamatnya berakhiran [suffix]. */
    fun tab(root: JSONObject, suffix: String): JSONObject? {
        var content: JSONObject? = null
        walk(root) { key, r ->
            if (key != "tabRenderer") return@walk false
            if (r.optBoolean("selected") && (find(r.opt("endpoint"), "url") as? String)?.endsWith(suffix) == true) {
                content = r.optJSONObject("content")
            }
            true
        }
        return content
    }

    fun channel(root: JSONObject): ChannelInfo {
        val meta = find(root, "channelMetadataRenderer") as? JSONObject
        val header = root.optJSONObject("header")
        var subscribers = text(find(header, "subscriberCountText"))
        walk(header) { _, r ->
            val value = r.optJSONObject("text")?.optString("content").orEmpty()
            if (value.contains("subscriber", true)) subscribers = value
            false
        }
        walkArrays(header) { value -> if (value.contains("subscriber", true)) subscribers = value }
        return ChannelInfo(
            meta?.optString("title").orEmpty(), image(meta?.opt("avatar")), image(find(header, "banner")),
            subscribers, meta?.optString("description").orEmpty(),
        )
    }

    // metadataParts berupa array objek tanpa nama kunci: dibaca satu per satu
    private fun walkArrays(node: Any?, visit: (String) -> Unit) {
        when (node) {
            is JSONObject -> node.keys().forEach { walkArrays(node.opt(it), visit) }
            is JSONArray -> for (i in 0 until node.length()) {
                val item = node.opt(i)
                (item as? JSONObject)?.optJSONObject("text")?.let { visit(text(it)) }
                walkArrays(item, visit)
            }
        }
    }

    fun playlists(root: JSONObject): List<Video> = collect(root) { key, r ->
        val id = when (key) {
            "playlistRenderer", "gridPlaylistRenderer" -> r.optString("playlistId")
            "lockupViewModel" -> r.optString("contentId").takeIf { r.optString("contentType") == "LOCKUP_CONTENT_TYPE_PLAYLIST" }.orEmpty()
            else -> ""
        }
        if (id.isEmpty()) null else {
            val title = (find(r, "lockupMetadataViewModel") as? JSONObject)?.opt("title") ?: r.opt("title")
            Video("https://www.youtube.com/playlist?list=$id", text(title), thumb = image(r.opt("thumbnail") ?: r.opt("contentImage")))
        }
    }

    class Watch(
        val title: String, val channel: String, val channelId: String?, val avatar: String?, val likes: String,
        val date: String, val related: List<Video>, val comments: String?,
    )

    /** Respons /next sebuah video. */
    fun watch(root: JSONObject): Watch {
        val primary = find(root, "videoPrimaryInfoRenderer") as? JSONObject
        val owner = find(root, "videoOwnerRenderer") as? JSONObject
        val likes = find(find(find(primary, "likeButtonViewModel"), "defaultButtonViewModel"), "title") as? String
        var comments: String? = null
        walk(root) { key, r ->
            if (key != "itemSectionRenderer" || r.optString("sectionIdentifier") != "comment-item-section") return@walk false
            comments = find(r, "token") as? String
            true
        }
        val related = (find(root, "secondaryResults") as? JSONObject)?.let { videos(it) }.orEmpty()
        return Watch(
            text(primary?.opt("title")), text(owner?.opt("title")), find(owner, "browseId") as? String,
            image(owner?.opt("thumbnail")), likes?.takeIf { text -> text.any { it.isDigit() } } ?: "0",
            text(primary?.opt("dateText")), related, comments,
        )
    }

    // Teks komentar polos dijadikan HTML karena layar menampilkannya lewat Html.fromHtml
    private fun html(value: String) =
        value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\n", "<br>")

    private fun comment(entity: JSONObject?, replies: String?): Comment? {
        val author = entity?.optJSONObject("author") ?: return null
        val id = author.optString("channelId")
        return Comment(
            author.optString("displayName"),
            html(entity.optJSONObject("properties")?.optJSONObject("content")?.optString("content").orEmpty()),
            author.optString("avatarThumbnailUrl").ifEmpty { null }, replies,
            entity.optJSONObject("toolbar")?.optString("replyCount")?.toIntOrNull() ?: 0,
            if (id.isEmpty()) null else channelUrl(id),
        )
    }

    /** Komentar (atau balasan) dan token halaman balasan berikutnya. */
    fun comments(root: JSONObject): Pair<List<Comment>, String?> {
        val entities = HashMap<String, JSONObject>()
        walk(root.opt("frameworkUpdates")) { key, r ->
            if (key == "commentEntityPayload") entities[r.optString("key")] = r
            false
        }
        val list = ArrayList<Comment>()
        var next: String? = null
        walk(root.opt("onResponseReceivedEndpoints")) { key, r ->
            when {
                key == "commentThreadRenderer" -> {
                    val replies = find(find(r, "commentRepliesRenderer"), "token") as? String
                    comment(entities[find(r, "commentKey")], replies)?.let { list += it }
                    true
                }
                key == "commentViewModel" && r.has("commentKey") -> {
                    comment(entities[r.optString("commentKey")], null)?.let { list += it }
                    true
                }
                key == "continuationItemRenderer" -> {
                    (find(r, "token") as? String)?.let { next = it }
                    true
                }
                else -> false
            }
        }
        return list to next
    }

    fun commentCount(root: JSONObject): Int =
        count(text(find(find(root, "commentsHeaderRenderer"), "countText"))).toInt()

    /** ID channel pertama di dalam pohon (dipakai untuk menu akun: "Channel Anda"). */
    fun ownChannel(node: Any?): String? {
        when (node) {
            is JSONObject -> {
                node.optString("browseId").takeIf { it.startsWith("UC") }?.let { return it }
                node.keys().forEach { key -> ownChannel(node.opt(key))?.let { return it } }
            }
            is JSONArray -> for (i in 0 until node.length()) ownChannel(node.opt(i))?.let { return it }
        }
        return null
    }
}
