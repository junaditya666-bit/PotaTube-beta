package com.potatube.app

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.concurrent.ConcurrentHashMap

/**
 * Profil minat pengguna + memori sesi untuk FYP.
 *
 * - Sinyal interaksi (retensi tonton, like, subscribe, share, pencarian) dicatat lokal
 *   (SharedPreferences, cepat) dan ke Firestore bila login (lihat Cloud.signal).
 * - `seen` menyimpan videoId yang sudah ditonton maupun yang sudah tampil (impression)
 *   selama [SEEN_TTL_MS] agar feed tidak pernah mengulang video yang sama.
 * - `rank()` menilai kandidat: lokalitas, viral velocity, kecocokan topik, lalu diacak
 *   sedikit (dynamic shuffle) setiap kali feed dimuat.
 */
object Taste {
    private var store: SharedPreferences? = null
    /** Umur maksimal catatan "sudah pernah tampil/ditonton" = 5 hari. */
    const val SEEN_TTL_MS = 5 * 86_400_000L

    // ---- Bobot sinyal ----
    /** Ditonton >70% (atau looping Shorts >100%) = poin minat tinggi. */
    const val POINT_WATCHED = 30
    /** Di-skip cepat (<10%) = penalti agar topik/channel serupa dikurangi. */
    const val POINT_SKIPPED = -20
    /** Like / subscribe / share = sinyal kuat. */
    const val POINT_LIKE = 40
    const val POINT_SUBSCRIBE = 50
    const val POINT_SHARE = 35
    /** Poin topik yang berasal dari judul video yang ditonton selesai. */
    const val POINT_TOPIC = 12

    private const val SEEN_MAX = 2000
    private const val SIGNAL_MIN_GAP_MS = 30_000L

    private val stop = setOf(
        "yang", "dan", "di", "ke", "dari", "untuk", "dengan", "ini", "itu", "aku", "kita", "saya", "kami",
        "bikin", "buat", "cara", "banget", "nggak", "gak", "jadi", "sama", "bisa", "tidak", "ada", "baru",
        "terbaru", "paling", "kalau", "sampai", "udah", "sudah", "nih", "dong", "aja", "apa",
        "kok", "bang", "mau", "orang", "anak", "rumah", "indonesia", "indonesia", "indo", "video", "shorts", "fyp", "viral",
        "episode", "eps", "part", "bonus", "official", "lyric", "lyrics", "mv", "hd", "4k",
        "the", "and", "of", "to", "you", "is", "my", "this", "with", "for", "how", "what", "why", "we",
        "are", "your", "when", "from", "new", "best", "top", "vs", "ft", "feat",
    )

    /** Kata kunci utama judul; dipakai untuk topik minat dan query pencarian. */
    fun words(title: String): List<String> = title.lowercase().replace('#', ' ')
        .split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 4 && it !in stop }.distinct().take(6)

    // ---- Persistensi ----

    fun init(ctx: Context) {
        store = ctx.getSharedPreferences("taste", Context.MODE_PRIVATE)
        loadTopics()
        loadSearches()
        loadSeen()
    }

    private fun edit(block: SharedPreferences.Editor.() -> Unit) {
        store?.edit()?.apply(block)?.apply()
    }

    // ---- Skor topik & channel ----

    /** Skor minat per topik (kata kunci) dan per channel; >0 disukai, <0 dihindari. */
    private val topicScore = mutableStateMapOf<String, Int>()
    private val channelScore = mutableStateMapOf<String, Int>()

    /** Topik dengan skor positif tertinggi, untuk query pencarian. */
    fun topUserTopics(limit: Int = 6): List<String> = topicScore.entries.filter { it.value > 0 }
        .sortedByDescending { it.value }.take(limit).map { it.key }

    /** Kosong = cold start (pengguna baru). */
    val hasTopics: Boolean get() = topicScore.any { it.value > 0 }

    fun channelAffinity(channelKey: String): Int = channelScore[channelKey] ?: 0

    /** Skor minat sebuah kata (topik); negatif = topik yang di-skip pengguna. */
    fun topicAffinity(word: String): Int = topicScore[word] ?: 0

    private fun loadTopics() {
        topicScore.clear()
        store?.getString("topics", "").orEmpty().split("\n").forEach { line ->
            val i = line.lastIndexOf('\t')
            if (i > 0) line.substring(0, i).toIntOrNull()?.let { topicScore[line.substring(i + 1)] = it }
        }
        channelScore.clear()
        store?.getString("channels", "").orEmpty().split("\n").forEach { line ->
            val i = line.lastIndexOf('\t')
            if (i > 0) line.substring(0, i).toIntOrNull()?.let { channelScore[line.substring(i + 1)] = it }
        }
    }

    private fun saveTopics() {
        edit {
            putString("topics", topicScore.entries.joinToString("\n") { "${it.value}\t${it.key}" })
            putString("channels", channelScore.entries.joinToString("\n") { "${it.value}\t${it.key}" })
        }
    }

    private fun bumpTopic(word: String, by: Int) {
        if (word.isBlank()) return
        topicScore[word] = ((topicScore[word] ?: 0) + by).coerceIn(-100, 300)
    }

    private fun bumpChannel(channelKey: String, by: Int) {
        if (channelKey.isBlank()) return
        channelScore[channelKey] = ((channelScore[channelKey] ?: 0) + by).coerceIn(-100, 300)
    }

    /** Topik pengguna yang cocok dengan judul kandidat. */
    fun matchingTopics(title: String): List<String> {
        val w = words(title).toSet()
        return topicScore.filter { it.value > 0 && it.key in w }.map { it.key }
    }

    // ---- Seen / impression (memori sesi anti-duplikat) ----

    private val seenTimes = ConcurrentHashMap<String, Long>()

    private fun loadSeen() {
        seenTimes.clear()
        val now = System.currentTimeMillis()
        store?.getString("seen", "").orEmpty().split("\n").forEach { line ->
            val i = line.lastIndexOf('\t')
            if (i > 0) {
                val ts = line.substring(i + 1).toLongOrNull() ?: return@forEach
                if (now - ts < SEEN_TTL_MS) seenTimes[line.substring(0, i)] = ts
            }
        }
    }

    fun hasSeen(videoId: String): Boolean =
        seenTimes[videoId]?.let { System.currentTimeMillis() - it < SEEN_TTL_MS } == true

    /** Catat video sebagai sudah tampil (impression) atau ditonton. */
    fun markSeen(vararg videoIds: String) {
        if (videoIds.isEmpty()) return
        val now = System.currentTimeMillis()
        videoIds.forEach { seenTimes[it] = now }
        persistSeen()
    }

    private fun persistSeen() {
        val now = System.currentTimeMillis()
        val alive = seenTimes.filterValues { now - it < SEEN_TTL_MS }.toList()
            .sortedByDescending { it.second }.take(SEEN_MAX)
        edit { putString("seen", alive.joinToString("\n") { "${it.first}\t${it.second}" }) }
    }

    /** Buang kandidat yang sudah pernah tampil/ditonton dan duplikat dalam satu list. */
    fun fresh(list: List<Video>): List<Video> {
        val out = ArrayList<Video>(list.size)
        val dup = HashSet<String>()
        list.forEach { v ->
            val id = Cloud.key(v.url)
            if (id.isNotEmpty() && id !in dup && !hasSeen(id)) { dup.add(id); out.add(v) }
        }
        return out
    }

    fun forgetSeen() {
        seenTimes.clear()
        edit { remove("seen") }
    }

    // ---- Pencarian ----

    /** Riwayat pencarian terbaru. */
    var searches by mutableStateOf(emptyList<String>())
        private set

    fun rememberSearch(text: String) {
        val term = text.trim()
        if (term.length < 2) return
        searches = (listOf(term) + searches.filterNot { it.equals(term, true) }).take(30)
        edit { putString("searches", searches.joinToString("\n")) }
    }

    private fun loadSearches() {
        searches = store?.getString("searches", "").orEmpty().split("\n").filter { it.isNotBlank() }
    }

    // ---- Pencatatan sinyal (dipanggil dari Player/Shorts/Cloud) ----

    /** Sinyal per video hanya dicatat satu kali per 30 detik (polling posisi berjalan tiap 250ms). */
    private val lastSignal = ConcurrentHashMap<String, Long>()

    /** Sinyal retensi tonton: persentase durasi yang ditonton & apakah Shorts looping. */
    fun watched(video: Video, percent: Int, short: Boolean, looped: Boolean) {
        val id = Cloud.key(video.url)
        if (id.isEmpty()) return
        val positive = percent >= 70 || (short && looped)
        val negative = percent in 1..9
        if (!positive && !negative) return
        val now = System.currentTimeMillis()
        val last = lastSignal[id]
        if (last != null && now - last < SIGNAL_MIN_GAP_MS) return
        lastSignal[id] = now
        if (positive) {
            bumpChannel(Cloud.key(video.channelUrl), POINT_WATCHED)
            words(video.title).forEach { bumpTopic(it, POINT_TOPIC) }
        } else {
            bumpChannel(Cloud.key(video.channelUrl), POINT_SKIPPED)
            words(video.title).forEach { bumpTopic(it, POINT_SKIPPED / 4) }
        }
        saveTopics()
        Cloud.signal(id, mapOf(
            "videoId" to id, "channelId" to Cloud.key(video.channelUrl), "title" to video.title,
            "percentage" to percent, "looped" to looped, "short" to short, "ts" to now,
        ))
    }

    /** Sinyal engagement: like / subscribe / share. */
    fun engaged(kind: String, video: Video) {
        val channelKey = Cloud.key(video.channelUrl)
        val weight = if (kind == "likes") POINT_LIKE else if (kind == "subs") POINT_SUBSCRIBE else POINT_SHARE
        bumpChannel(channelKey, weight)
        words(video.title).forEach { bumpTopic(it, weight / 2) }
        saveTopics()
        Cloud.signal(Cloud.key(video.url), mapOf(
            "videoId" to Cloud.key(video.url), "channelId" to channelKey, "kind" to kind, "ts" to System.currentTimeMillis(),
        ))
    }

    /** Bersihkan cache sinyal (saat aplikasi ditutup) bukan isi profil minat. */
    fun flush() { lastSignal.clear() }
}
