package com.potatube.app

import android.content.Context
import android.content.SharedPreferences
import android.telephony.TelephonyManager
import java.util.Locale
import kotlin.random.Random

/** Negara pengguna, penyaring video luar, dan riwayat lokal untuk rekomendasi. */
object Region {
    var country = "ID"
        private set
    private var store: SharedPreferences? = null

    fun init(ctx: Context) {
        val phone = ctx.getSystemService(TelephonyManager::class.java)
        country = listOf(phone?.networkCountryIso, phone?.simCountryIso, Locale.getDefault().country)
            .firstOrNull { !it.isNullOrBlank() }?.uppercase() ?: "ID"
        store = ctx.getSharedPreferences("recent", Context.MODE_PRIVATE)
    }

    val language: String get() = if (country == "ID") "id" else Locale.getDefault().language
    val name: String get() = Locale.Builder().setRegion(country).build().getDisplayCountry(Locale.ENGLISH)

    private fun lines() = store?.getString("list", "").orEmpty().split("\n").filter { '\t' in it }

    fun remember(v: Video) {
        val line = v.url + "\t" + v.title.replace('\t', ' ').replace('\n', ' ')
        store?.edit()?.putString("list", (listOf(line) + lines().filterNot { it.startsWith(v.url + "\t") }).take(20).joinToString("\n"))?.apply()
    }

    fun forget() { store?.edit()?.clear()?.apply() }

    /** Riwayat tontonan lokal (dipakai sebagai acuan rekomendasi, bukan penyaring). */
    fun watched(): List<Video> = Cloud.library["history"].orEmpty()
        .ifEmpty { lines().map { Video(it.substringBefore('\t'), it.substringAfter('\t')) } }

    // ---- Heuristik bahasa & lokalitas ----

    private val localWords = ("yang dan ini itu cara bikin buat vlog full podcast ngakak seru di ke dari untuk dengan aku kita saya " +
        "kami banget lagi gak nggak jadi sama bisa tidak ada baru terbaru paling lucu masak kalau sampai udah sudah nih dong aja " +
        "kok bang mau orang anak rumah indonesia indo").split(" ").toSet()
    private val englishWords = "the and of to you is my this with for how what why we are your when from".split(" ").toSet()

    private val scripts = mapOf(
        "JP" to setOf("HAN", "HIRAGANA", "KATAKANA"), "CN" to setOf("HAN"), "TW" to setOf("HAN"), "KR" to setOf("HANGUL"),
        "TH" to setOf("THAI"), "IN" to setOf("DEVANAGARI", "TAMIL", "TELUGU", "BENGALI"), "RU" to setOf("CYRILLIC"),
        "SA" to setOf("ARABIC"), "EG" to setOf("ARABIC"), "AE" to setOf("ARABIC"),
    )

    /** True bila teks memakai aksara non-Latin (Kiril, Hangul, Kanji, Arab, Thai, dll.). */
    fun nonLatin(text: String): Boolean {
        val allowed = scripts[country].orEmpty() + "LATIN" + "COMMON"
        return text.count { it.isLetter() && Character.UnicodeScript.of(it.code).name !in allowed } > 2
    }

    /** Pengguna pernah menyukai channel yang memakai aksara ini (mis. K-pop) -> tidak kena penalti. */
    private fun userLikesScript(v: Video): Boolean {
        val likedChannels = (Cloud.liked.map { Cloud.key(it.channelUrl) } + Cloud.library["subs"].orEmpty().map { Cloud.key(it.channelUrl) })
            .filter { it.isNotEmpty() }.toSet()
        return Cloud.key(v.channelUrl) in likedChannels
    }

    /** Skor bahasa & lokalitas: +40 kata Indonesia, -150 aksara non-Latin (kecuali pengguna menyukainya). */
    fun languageScore(v: Video): Int {
        val text = "${v.title} ${v.channel}"
        var score = 0
        val words = text.lowercase().split(Regex("[^\\p{L}]+"))
        if (words.any { it in localWords }) score += 40
        else if (country == "ID" && words.any { it in englishWords }) score -= 10
        if (nonLatin(text) && !userLikesScript(v)) score -= 150
        return score
    }

    // ---- Skor viral velocity & freshness ----

    private val hour = 3_600_000L

    /**
     * Skor viral velocity: video yang diunggah 24-72 jam lalu dan punya rasio views tinggi
     * terhadap umurnya. [publishedMs] = waktu unggah (null bila tidak diketahui).
     */
    fun velocityScore(views: Long, publishedMs: Long?): Int {
        if (publishedMs == null || views <= 0) return 0
        val age = System.currentTimeMillis() - publishedMs
        if (age <= 0) return 0
        val ageHours = (age / hour).coerceAtLeast(1L)
        val ratio = views.toDouble() / ageHours // views per jam sejak unggah
        return when {
            age <= 24 * hour -> (ratio / 500).toInt().coerceIn(0, 60)  // <24 jam
            age <= 72 * hour -> (ratio / 1000).toInt().coerceIn(0, 50) // 1-3 hari
            else -> 0
        }
    }

    // ---- Ranking lengkap ----

    /** Skor akhir sebuah video: bahasa, viral velocity, kecocokan topik/channel. */
    fun score(v: Video, views: Long = -1, publishedMs: Long? = null): Int {
        var s = languageScore(v)
        if (views >= 0) s += velocityScore(views, publishedMs)
        s += Taste.matchingTopics(v.title).size * 25
        s += (Taste.channelAffinity(Cloud.key(v.channelUrl)) / 10).coerceIn(-20, 20)
        // Topik yang sering di-skip dikurangi
        Taste.words(v.title).forEach { if (Taste.topicAffinity(it) < 0) s -= 15 }
        return s
    }

    /**
     * Urutkan kandidat berdasarkan skor (dinilai saat feed dimuat, bukan saat recompose):
     * - maksimal 2 video dari channel yang sama dalam satu muatan agar beranda bervariasi;
     * - +0..15 poin acak (dynamic shuffle) tiap refresh agar susunan terasa organik.
     */
    fun rank(list: List<Video>): List<Video> = rank(list, emptyMap(), emptyMap())

    fun rank(list: List<Video>, views: Map<String, Long>, published: Map<String, Long?>): List<Video> {
        if (list.isEmpty()) return list
        val perChannel = HashMap<String, Int>()
        val scored = list.map { v ->
            val id = Cloud.key(v.url)
            v to (score(v, views[id] ?: -1L, published[id]) + Random.nextInt(0, 16))
        }
        // Skor tertinggi lebih dulu; video dari channel yang sudah muncul 2x ditunda ke belakang
        val ordered = scored.sortedByDescending { it.second }.map { it.first }
        val head = ArrayList<Video>(ordered.size)
        val tail = ArrayList<Video>()
        for (v in ordered) {
            val c = v.channel.ifEmpty { Cloud.key(v.channelUrl) }
            if (perChannel.merge(c, 1, Int::plus)!! <= 2) head.add(v) else tail.add(v)
        }
        return head + tail
    }

    private fun title(v: Video) = v.title.lowercase().filter { it.isLetterOrDigit() }.ifEmpty { v.url }

    /** Jejak lama: catat sebagai impression agar tidak muncul lagi di feed. */
    fun markSeen(list: List<Video>) = Taste.markSeen(*list.map { Cloud.key(it.url) }.toTypedArray())

    fun hasSeen(id: String) = Taste.hasSeen(id)

    /** Kosongkan "sudah tampil" saat pengguna menghapus riwayat tontonan. */
    fun forgetSeen() { Taste.forgetSeen() }

    /** Duplikat internal & buang yang sudah tampil, sebelum dikirim ke UI. */
    fun clean(list: List<Video>): List<Video> = Taste.fresh(list).distinctBy { title(it) }

    /**
     * Kandidat yang belum pernah tampil. Bila terlalu sedikit (kandidat habis, bukan karena bug),
     * feed tetap diisi dari sisanya agar beranda tidak kosong — video yang sama tidak berulang dalam satu list.
     */
    fun unseen(list: List<Video>): List<Video> {
        val fresh = clean(list)
        if (fresh.size >= 12) return fresh
        val shown = fresh.map { Cloud.key(it.url) }.toHashSet()
        val filler = list.distinctBy { Cloud.key(it.url) }.filter { Cloud.key(it.url) !in shown }
            .sortedBy { title(it) }.take(12 - fresh.size)
        return fresh + filler
    }
}
