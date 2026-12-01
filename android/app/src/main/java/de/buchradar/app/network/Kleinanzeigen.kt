package de.buchradar.app.network

import android.content.Context
import de.buchradar.app.SourceHealth
import okhttp3.OkHttpClient
import okhttp3.Request
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Kleinanzeigen search pages read like a browser (no official interface; switch off by default). Only asking prices:
 * a hint, never a buy-back or best price. Nothing personal is kept: no names, places, photos or texts, only price,
 * date, a hash of the ad id and the VB flag.
 */
object Kleinanzeigen {
    data class Ad(val idHash: String, val title: String, val cents: Int?, val vb: Boolean, val postedAt: Long?)
    /** Aggregate for one book: count, cheapest, typical range (lower to upper quartile), VB share, ads older than 60 days. */
    data class Summary(val count: Int, val minCents: Int, val lowCents: Int, val highCents: Int, val vbCount: Int, val oldCount: Int,
                       /** Ads that disappeared since earlier runs (probably sold) and their last asking price, typical value. */
                       val goneCount: Int = 0, val goneCents: Int = 0) {
        fun encode() = "$count|$minCents|$lowCents|$highCents|$vbCount|$oldCount|$goneCount|$goneCents"
        companion object {
            fun decode(text: String?): Summary? = text?.split('|')?.mapNotNull(String::toIntOrNull)?.takeIf { it.size == 6 || it.size == 8 }
                ?.let { Summary(it[0], it[1], it[2], it[3], it[4], it[5], it.getOrElse(6) { 0 }, it.getOrElse(7) { 0 }) }
        }
    }

    /** One ad followed across daily runs: only the id hash, price and when it was first and last seen. */
    data class Seen(val cents: Int, val first: Long, val last: Long)

    /**
     * Follows ads per book: still listed → last seen moves on; listed for the first time → added; missing now but seen
     * within the last two runs' window → counted as probably sold at its last price. Returns the new map and the gone ones.
     */
    fun track(previous: Map<String, Seen>, ads: List<Ad>, now: Long, windowMillis: Long = 10 * 86_400_000L): Pair<Map<String, Seen>, List<Seen>> {
        val current = ads.filter { (it.cents ?: 0) > 0 }.associate { ad ->
            ad.idHash to (previous[ad.idHash]?.copy(cents = ad.cents!!, last = now) ?: Seen(ad.cents!!, ad.postedAt ?: now, now))
        }
        val gone = previous.filterKeys { it !in current }.values.filter { now - it.last <= windowMillis }
        return current to gone
    }

    fun encodeSeen(map: Map<String, Seen>) = map.entries.joinToString(";") { (k, v) -> "$k,${v.cents},${v.first},${v.last}" }
    fun decodeSeen(text: String?): Map<String, Seen> = text.orEmpty().split(';').mapNotNull { e ->
        val p = e.split(','); if (p.size != 4) null else p[0] to Seen(p[1].toIntOrNull() ?: return@mapNotNull null, p[2].toLongOrNull() ?: 0, p[3].toLongOrNull() ?: 0)
    }.toMap()

    const val OLD_DAYS = 60
    private val wanted = Regex("(?i)^\\s*(suche|gesucht|ich suche)\\b")
    private val free = Regex("(?i)verschenken|gratis|umsonst")

    private fun hash(id: String) = MessageDigest.getInstance("SHA-256").digest(("ka:$id").toByteArray()).take(8).joinToString("") { "%02x".format(it) }

    /** "Heute, 10:00", "Gestern, 22:11" or "12.08.2026". */
    fun date(text: String, now: Long): Long? {
        val t = text.trim()
        val day = Calendar.getInstance().apply { timeInMillis = now; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
        return when {
            t.startsWith("Heute", true) -> day
            t.startsWith("Gestern", true) -> day - 86_400_000L
            else -> runCatching { SimpleDateFormat("dd.MM.yyyy", Locale.GERMANY).parse(t.take(10))?.time }.getOrNull()
        }
    }

    fun parse(html: String, now: Long): List<Ad> =
        Regex("""<li[^>]*class="j-adlistitem[^"]*"[^>]*data-adid="(\d+)"[^>]*>(.*?)</li>""", RegexOption.DOT_MATCHES_ALL).findAll(html).mapNotNull { m ->
            val body = m.groupValues[2]
            val title = Regex("""adlist--item--boldtitle">\s*<a[^>]*>([^<]*)</a>""").find(body)?.groupValues?.get(1)?.trim() ?: return@mapNotNull null
            val priceText = Regex("""adlist--item--price">\s*([^<]*)<""").find(body)?.groupValues?.get(1)?.trim().orEmpty()
            val cents = Regex("""(\d{1,5}(?:[.,]\d{1,2})?)\s*€""").find(priceText)?.groupValues?.get(1)?.replace(".", "")?.replace(',', '.')?.toDoubleOrNull()?.let { (it * 100).toInt() }
            val dateText = Regex("""adlist--item--info--date">\s*([^<]*)<""").find(body)?.groupValues?.get(1).orEmpty()
            Ad(hash(m.groupValues[1]), title, cents, priceText.contains("VB"), date(dateText, now))
        }.toList()

    /** Usable offers: no wanted ads, no lots, nothing free, a real price, and the title must fit when a title is given. */
    fun usable(ads: List<Ad>, title: String?, author: String?): List<Ad> = ads.filter { ad ->
        !wanted.containsMatchIn(ad.title) && !EbayPriceHint.isLot(ad.title) && !free.containsMatchIn(ad.title) && (ad.cents ?: 0) > 0 &&
            (title == null || Booklooker.similar(title, author ?: "", listOf(Booklooker.Hit(ad.title, author, 1))).isNotEmpty() ||
                Booklooker.similar(title, "x", listOf(Booklooker.Hit(ad.title, "x", 1))).isNotEmpty())
    }

    /** [firstSeen] (from tracking) counts too: an ad seen for over 60 days is old even if its date was bumped. */
    fun summarize(ads: List<Ad>, now: Long, firstSeen: Map<String, Long> = emptyMap(), gone: List<Seen> = emptyList()): Summary? {
        val prices = ads.mapNotNull { it.cents }.sorted()
        if (prices.isEmpty() && gone.isEmpty()) return null
        fun q(p: Double) = if (prices.isEmpty()) 0 else prices[((prices.size - 1) * p).toInt()]
        val old = ads.count { ad -> listOfNotNull(ad.postedAt, firstSeen[ad.idHash]).minOrNull()?.let { now - it > OLD_DAYS * 86_400_000L } == true }
        val goneSorted = gone.map { it.cents }.sorted()
        return Summary(prices.size, prices.firstOrNull() ?: 0, q(0.25), q(0.75), ads.count { it.vb }, old,
            goneSorted.size, goneSorted.getOrElse(goneSorted.size / 2) { 0 })
    }

    /** Details line, e.g. "12 Anzeigen, ab 3,00 €, meist 4,00 € bis 6,00 €; 5 davon seit über 2 Monaten (Angebotspreise)." */
    fun detail(s: Summary): String {
        val euro = Booklooker::euro
        val gone = if (s.goneCount > 0) " ${if (s.goneCount == 1) "1 Anzeige" else "${s.goneCount} Anzeigen"} verschwunden, vermutlich verkauft um ${euro(s.goneCents)}." else ""
        if (s.count == 0) return "Bei Kleinanzeigen derzeit keine passenden Anzeigen.$gone"
        return "Bei Kleinanzeigen ${if (s.count == 1) "1 Anzeige" else "${s.count} Anzeigen"}, ab ${euro(s.minCents)}" +
            (if (s.count >= 4 && s.highCents > s.lowCents) ", meist ${euro(s.lowCents)} bis ${euro(s.highCents)}" else "") +
            (if (s.vbCount > 0) ", ${s.vbCount} mit VB" else "") +
            (if (s.oldCount > 0) "; ${s.oldCount} davon seit über 2 Monaten" else "") + " (Angebotspreise)." + gone
    }

    /** List hint threshold like booklooker: at least 3 ads whose lower quartile is 5 € above Momox (or above 5 € without). */
    fun clearlyAbove(s: Summary?, momoxOfferCents: Int?): Boolean =
        s != null && s.count >= 3 && s.lowCents >= (momoxOfferCents ?: 0) + 500
}

/** Client: one search page per book, books category only, 10 s apart, usual back-off on blocks. */
object KleinanzeigenSource : BuyerSource {
    override val id = "kleinanzeigen"; override val label = "Kleinanzeigen (Angebotspreise)"; override val prefKey = "source_kleinanzeigen"; override val batch = 25
    private val http = BuyerHttp(id, maxCalls = 30, gapMillis = 10_000L)
    private val client by lazy { OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(25, TimeUnit.SECONDS).build() }
    private const val UA = "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36"
    override fun pausedUntil(context: Context) = http.pausedUntil(context)
    override suspend fun offers(context: Context, isbns: List<String>): Map<String, Rebuy.Offer>? = null

    private fun slug(text: String) = java.text.Normalizer.normalize(text.lowercase(Locale.GERMANY), java.text.Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "").replace("ß", "ss").replace(Regex("[^a-z0-9]+"), "-").trim('-').take(60)

    /** Ads for one book: by ISBN, and by title (books category) when the ISBN finds nothing or the book has none. */
    suspend fun search(context: Context, key: String, isbn: String?, title: String?, author: String?): Kleinanzeigen.Summary? {
        val now = System.currentTimeMillis()
        suspend fun page(query: String): List<Kleinanzeigen.Ad>? = http.call(context, client,
            Request.Builder().url("https://www.kleinanzeigen.de/s-buecher-zeitschriften/${slug(query)}/k0c76").header("User-Agent", UA).build())
            ?.let { Kleinanzeigen.parse(it, now) }
        // A bare ISBN in the search path is read as an ad number and redirected; ads rarely carry the ISBN anyway,
        // so the ISBN search runs only for books without title (prefixed, which keeps it a search).
        var ads = if (title.isNullOrBlank()) isbn?.let { page("isbn $it") }?.let { Kleinanzeigen.usable(it, null, null) }.orEmpty() else emptyList()
        if (ads.isEmpty() && !title.isNullOrBlank()) ads = page(listOfNotNull(title, author?.substringBefore(',')).joinToString(" "))
            ?.let { Kleinanzeigen.usable(it, title, author) }.orEmpty()
        SourceGuard.ok(context, id)
        // Follow ads across runs (id hash, price, first/last seen only) to spot sold ones and long-standing ones.
        val prefs = context.applicationContext.getSharedPreferences("buchradar_kleinanzeigen", Context.MODE_PRIVATE)
        val (seen, gone) = Kleinanzeigen.track(Kleinanzeigen.decodeSeen(prefs.getString(key, null)), ads, now)
        prefs.edit().putString(key, Kleinanzeigen.encodeSeen(seen)).apply()
        return Kleinanzeigen.summarize(ads, now, seen.mapValues { it.value.first }, gone)
    }
}
