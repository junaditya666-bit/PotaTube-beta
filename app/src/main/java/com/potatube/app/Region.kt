package com.potatube.app

import android.content.Context
import android.content.SharedPreferences
import android.telephony.TelephonyManager
import java.util.Locale
import kotlin.math.ln
import kotlin.random.Random

/** Negara pengguna, penyaring lokalitas, anti-duplikat 4 hari, dan mesin ranking FYP. */
object Region {
    var country = "ID"
        private set
    private var store: SharedPreferences? = null
    private const val SEEN_TTL_MS = 4L * 24 * 60 * 60 * 1000 // 4 hari (rentang 3–5 hari)

    fun init(ctx: Context) {
        val phone = ctx.getSystemService(TelephonyManager::class.java)
        val detected = listOf(phone?.networkCountryIso, phone?.simCountryIso, Locale.getDefault().country)
            .firstOrNull { !it.isNullOrBlank() }?.uppercase()
        country = detected ?: "ID"
        store = ctx.getSharedPreferences("recent", Context.MODE_PRIVATE)
    }

    val language: String get() = if (country == "ID") "id" else Locale.getDefault().language
    val name: String get() = Locale.Builder().setRegion(country).build().getDisplayCountry(Locale.ENGLISH)

    private fun lines() = store?.getString("list", "").orEmpty().split("\n").filter { '\t' in it }

    fun remember(v: Video) {
        val line = v.url + "\t" + v.title.replace('\t', ' ').replace('\n', ' ')
        store?.edit()?.putString("list", (listOf(line) + lines().filterNot { it.startsWith(v.url + "\t") }).take(30).joinToString("\n"))?.apply()
        markSeen(listOf(v))
    }

    /** Memuat peta videoId -> timestampMs yang masih aktif dalam jendela 4 hari terakhir. */
    private fun seenMap(): MutableMap<String, Long> {
        val now = System.currentTimeMillis()
        val raw = store?.getString("seen_ts", "").orEmpty()
        val map = LinkedHashMap<String, Long>()
        if (raw.isNotEmpty()) {
            raw.split("\n").forEach { line ->
                val parts = line.split("\t")
                if (parts.size == 2) {
                    val ts = parts[1].toLongOrNull() ?: 0L
                    if (now - ts <= SEEN_TTL_MS) map[parts[0]] = ts
                }
            }
        }
        // Migrasi halus dari format lama ("seen") bila ada
        val legacy = store?.getString("seen", "").orEmpty()
        if (legacy.isNotEmpty()) {
            legacy.split("\n").filter { it.isNotBlank() }.forEach { id ->
                map.putIfAbsent(id, now)
            }
            store?.edit()?.remove("seen")?.apply()
        }
        return map
    }

    fun seenIds(): Set<String> = seenMap().keys

    fun mergeSeen(ids: Collection<String>) {
        if (ids.isEmpty()) return
        val now = System.currentTimeMillis()
        val map = seenMap()
        ids.forEach { if (it.isNotBlank()) map.putIfAbsent(it, now) }
        saveSeen(map)
    }

    private fun saveSeen(map: Map<String, Long>) {
        val serialized = map.entries
            .sortedByDescending { it.value }
            .take(3000)
            .joinToString("\n") { "${it.key}\t${it.value}" }
        store?.edit()?.putString("seen_ts", serialized)?.apply()
    }

    // Judul sama = unggahan ulang video yang sama
    private fun normalizedTitle(v: Video) = v.title.lowercase().filter { it.isLetterOrDigit() }.ifEmpty { v.url }

    /** Saring ketat: buang semua video yang sudah pernah tampil/ditonton dan cegah duplikasi dalam satu list. */
    fun unseen(list: List<Video>, extraExclude: Set<String> = emptySet()): List<Video> {
        val old = seenIds() + extraExclude
        val unique = list.distinctBy { Cloud.key(it.url) }.distinctBy { normalizedTitle(it) }
        val fresh = unique.filter { Cloud.key(it.url) !in old }
        return if (fresh.isNotEmpty()) fresh else unique.shuffled().take(8)
    }

    fun markSeen(list: List<Video>) {
        if (list.isEmpty()) return
        val now = System.currentTimeMillis()
        val map = seenMap()
        val newIds = ArrayList<String>(list.size)
        list.forEach { v ->
            val id = Cloud.key(v.url)
            if (id.isNotBlank()) {
                map[id] = now
                newIds.add(id)
            }
        }
        saveSeen(map)
        Cloud.syncSeen(newIds)
    }

    fun forget() { store?.edit()?.clear()?.apply() }

    fun watched(): List<Video> = Cloud.library["history"].orEmpty()
        .ifEmpty { lines().map { Video(it.substringBefore('\t'), it.substringAfter('\t')) } }

    private val localWords = (
        "yang di ke dan ini itu aku kita cara buat bikin banget lagi dari untuk dengan gak nggak jadi sama " +
            "saya kami bisa tidak ada baru terbaru paling lucu masak kalau sampai udah sudah nih dong aja apa kok bang mau orang anak rumah " +
            "indonesia indo vlog full podcast ngakak seru viral hari ini berita kuliner komedi horor timnas dangdut"
        ).split(" ").toSet()

    private val foreignEnglishWords = "the and of to you is my this with for how what why we are your when from".split(" ").toSet()

    private val allowedLatinScripts = setOf("LATIN", "COMMON", "INHERITED")

    private fun hasNonLatinScript(text: String): Boolean {
        return text.count { it.isLetter() && Character.UnicodeScript.of(it.code).name !in allowedLatinScripts } >= 2
    }

    /**
     * Mesin Heuristic Ranking & Localization Filter:
     * - +40 poin kata umum bahasa Indonesia
     * - -150 poin aksara non-Latin (kecuali user punya riwayat minat aksara tersebut)
     * - Bonus freshness (24–72 jam) & viral velocity (views / umur jam)
     * - Skor kecocokan minat topik & channel pengguna
     * - Dynamic shuffle 0..15 poin agar susunan organik tiap refresh
     * - Diversitas ketat: maksimal 2 video per channel
     */
    fun rank(list: List<Video>): List<Video> {
        if (list.isEmpty()) return emptyList()
        val now = System.currentTimeMillis()
        val allowNonLatin = Cloud.hasNonLatinAffinity()

        val scored = list.map { v ->
            var score = 0.0
            val text = "${v.title} ${v.channel}"
            val lower = text.lowercase()
            val words = lower.split(Regex("[^\\p{L}]+")).filter { it.isNotEmpty() }

            // 1. Skor Bahasa & Lokalitas
            if (words.any { it in localWords } || "indonesia" in lower || "indo" in lower) {
                score += 40.0
            } else if (words.count { it in foreignEnglishWords } >= 2) {
                score -= 25.0
            }

            if (hasNonLatinScript(v.title) && !allowNonLatin) {
                score -= 150.0
            }

            // 2. Skor Freshness & Viral Velocity
            if (v.uploadedAtMs > 0L) {
                val ageHours = ((now - v.uploadedAtMs).coerceAtLeast(3_600_000L)) / 3_600_000.0
                score += when {
                    ageHours <= 24.0 -> 35.0
                    ageHours <= 72.0 -> 25.0
                    ageHours <= 168.0 -> 12.0
                    else -> 0.0
                }
                if (v.viewCount > 0L) {
                    val velocity = v.viewCount.toDouble() / ageHours
                    score += (ln(velocity + 1.0) * 3.0).coerceAtMost(30.0)
                }
            } else if (v.viewCount >= 50_000L) {
                score += (ln(v.viewCount.toDouble() / 1000.0 + 1.0) * 2.5).coerceAtMost(18.0)
            }

            // 3. Skor Kecocokan Minat Pengguna
            val channelKey = Cloud.key(v.channelUrl).ifEmpty { v.channel.lowercase() }
            score += (Cloud.topicScore(v.title) + Cloud.channelScore(channelKey)).coerceIn(-60.0, 80.0)

            // 4. Dynamic Shuffle (0..15 poin)
            score += Random.nextDouble(0.0, 15.0)

            v to score
        }.sortedByDescending { it.second }

        // 5. Diversitas: maksimal 2 video dari channel yang sama dalam satu muat halaman
        val perChannel = HashMap<String, Int>()
        val result = ArrayList<Video>(scored.size)
        for ((v, _) in scored) {
            val ch = Cloud.key(v.channelUrl).ifEmpty { v.channel.lowercase().ifEmpty { v.url } }
            val count = perChannel.getOrDefault(ch, 0)
            if (count < 2) {
                perChannel[ch] = count + 1
                result.add(v)
            }
        }
        return result
    }
}
