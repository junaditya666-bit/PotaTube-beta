package com.potatube.app

import android.content.Context
import android.content.SharedPreferences
import android.telephony.TelephonyManager
import java.util.Locale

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

    private fun seen() = store?.getString("seen", "").orEmpty().split("\n")

    // Judul sama = unggahan ulang video yang sama
    private fun title(v: Video) = v.title.lowercase().filter { it.isLetterOrDigit() }.ifEmpty { v.url }

    fun unseen(list: List<Video>): List<Video> {
        val old = seen().toSet()
        val all = list.distinctBy { Cloud.key(it.url) }.distinctBy { title(it) }
        val (fresh, again) = all.partition { Cloud.key(it.url) !in old }
        return fresh + again.shuffled().take((12 - fresh.size).coerceAtLeast(0))
    }

    fun markSeen(list: List<Video>) {
        store?.edit()?.putString("seen", (list.map { Cloud.key(it.url) } + seen()).distinct().take(2000).joinToString("\n"))?.apply()
    }

    fun forget() { store?.edit()?.clear()?.apply() }

    fun watched(): List<Video> = Cloud.library["history"].orEmpty()
        .ifEmpty { lines().map { Video(it.substringBefore('\t'), it.substringAfter('\t')) } }

    private val localWords = ("yang di ke dan ini itu aku kita cara buat bikin banget lagi dari untuk dengan gak nggak jadi sama " +
        "saya kami bisa tidak ada baru terbaru paling lucu masak kalau sampai udah sudah nih dong aja apa kok bang mau orang anak rumah indonesia indo").split(" ").toSet()
    private val englishWords = "the and of to you is my this with for how what why we are your when from".split(" ").toSet()

    private val scripts = mapOf(
        "JP" to setOf("HAN", "HIRAGANA", "KATAKANA"), "CN" to setOf("HAN"), "TW" to setOf("HAN"), "KR" to setOf("HANGUL"),
        "TH" to setOf("THAI"), "IN" to setOf("DEVANAGARI", "TAMIL", "TELUGU", "BENGALI"), "RU" to setOf("CYRILLIC"),
        "SA" to setOf("ARABIC"), "EG" to setOf("ARABIC"), "AE" to setOf("ARABIC"),
    )

    // 2 = jelas lokal, 1 = netral, 0 = kemungkinan video luar
    private fun score(v: Video): Int {
        val text = "${v.title} ${v.channel}"
        val allowed = scripts[country].orEmpty() + "LATIN" + "COMMON"
        if (text.count { it.isLetter() && Character.UnicodeScript.of(it.code).name !in allowed } > 2) return 0
        val words = text.lowercase().split(Regex("[^\\p{L}]+"))
        return when {
            country == "ID" && words.any { it in localWords } -> 2
            name.lowercase() in text.lowercase() -> 2
            country == "ID" && words.any { it in englishWords } -> 0
            else -> 1
        }
    }

    /** Diacak; lokal diutamakan, video luar sangat sedikit. */
    fun rank(list: List<Video>): List<Video> {
        val by = list.groupBy { score(it) }
        val local = by[2].orEmpty()
        // Judul netral bisa saja video luar: dibatasi bila video lokal sudah cukup
        val neutral = by[1].orEmpty().let { if (local.size >= 20) it.take(local.size / 3) else it }
        val near = (local + neutral).shuffled()
        return if (near.isEmpty()) list else near + by[0].orEmpty().take(near.size / 30)
    }
}
