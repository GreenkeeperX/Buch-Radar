package de.buchradar.app.network

import android.content.Context
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import de.buchradar.app.domain.BookIdentity
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * BUONO compares shop and marketplace offers for an ISBN. Since December 2026 its search only answers the web page
 * itself; the public book page /b/<isbn> is open to automated readers (robots.txt, about one request per second)
 * and carries the offers as schema.org data. Asking prices only, shown with the marketplaces.
 */
object Buono {
    data class Offer(val retailer: String, val cents: Int, val used: Boolean)

    private val adapter = Moshi.Builder().build()
        .adapter<Map<String, Any?>>(Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java))
    private val ldJson = Regex("<script[^>]*type=\"application/ld\\+json\"[^>]*>(.*?)</script>", RegexOption.DOT_MATCHES_ALL)

    /**
     * Offers of the book page for exactly this ISBN-13 (empty when the book has none); null when the page carries no
     * Book entry for this ISBN (maintenance page, changed format, other book), which is a failure, not "no offers".
     */
    fun page(html: String?, isbn: String): List<Offer>? {
        val books = ldJson.findAll(html.orEmpty()).mapNotNull { runCatching { adapter.fromJson(it.groupValues[1]) }.getOrNull() }
            .filter { isBook(it["@type"]) && BookIdentity.canonicalIsbn((it["isbn"] ?: it["gtin13"])?.toString()) == isbn }.toList()
        if (books.isEmpty()) return null
        val offers = mutableListOf<Offer>()
        for (book in books) {
            val container = book["offers"] ?: continue // a book without offers
            val aggregate = container as? Map<*, *> ?: return null
            val list = aggregate["offers"]
            val count = (aggregate["offerCount"] as? Number)?.toInt() ?: 0
            if (list == null) { if (count > 0) return null else continue }
            if (list !is List<*> || list.any { it !is Map<*, *> || !validPrice((it as Map<*, *>)["price"]) }) return null
            if (count > 0 && list.isEmpty()) return null
            offers += list.mapNotNull { (it as Map<*, *>).let(::offer) }
        }
        return offers
    }

    /** A listed price must be a readable amount between 0 and 100 000; otherwise the answer is unreadable. */
    private fun validPrice(value: Any?): Boolean =
        value?.toString()?.toBigDecimalOrNull()?.let { it.signum() >= 0 && it <= java.math.BigDecimal(100_000) } == true

    private fun isBook(type: Any?): Boolean = type == "Book" || (type as? List<*>)?.contains("Book") == true

    private fun offer(m: Map<*, *>): Offer? {
        if ((m["priceCurrency"] as? String)?.uppercase() != "EUR") return null
        val cents = m["price"]?.toString()?.toBigDecimalOrNull()?.movePointRight(2)?.toDouble()?.roundToInt()?.takeIf { it > 0 } ?: return null
        val seller = ((m["seller"] as? Map<*, *>)?.get("name") as? String)?.take(40) ?: "?"
        return Offer(seller, cents, (m["itemCondition"] as? String)?.contains("UsedCondition") == true)
    }

    /** Offers of the former /search answer for exactly this ISBN-13; null when the body is no search answer. */
    fun search(body: String?, isbn: String): List<Offer>? {
        val results = runCatching { adapter.fromJson(body.orEmpty()) }.getOrNull()?.get("results") as? List<*> ?: return null
        if (results.any { it !is Map<*, *> || (it as Map<*, *>)["isbn"] == null }) return null
        val mine = results.map { it as Map<*, *> }.filter { BookIdentity.canonicalIsbn(it["isbn"]?.toString()) == isbn }
        if (mine.any { it["offers"] != null && (it["offers"] !is List<*> || (it["offers"] as List<*>).any { o -> o !is Map<*, *> || !validPrice(o["eur"] ?: o["price"]) }) }) return null
        return mine.flatMap { (it["offers"] as? List<*>).orEmpty().mapNotNull { o -> (o as Map<*, *>).let(::searchOffer) } }
    }

    private fun searchOffer(m: Map<*, *>): Offer? {
        val cents = ((m["eur"] ?: m["price"]) as? Number)?.toDouble()?.times(100)?.roundToInt()?.takeIf { it > 0 } ?: return null
        if (m["eur"] == null && (m["currency"] as? String)?.uppercase() != "EUR") return null
        return Offer((m["retailer"] as? String)?.take(40) ?: "?", cents, (m["condition"] as? String)?.lowercase()?.contains("used") == true)
    }

    /** Answer of the former /search/vinted query: null when the body is none, else its offer (which may be absent). */
    class VintedAnswer(val offer: Offer?)
    fun vinted(body: String?): VintedAnswer? {
        val json = runCatching { adapter.fromJson(body.orEmpty()) }.getOrNull() ?: return null
        if (!json.containsKey("offer")) return null
        val offer = json["offer"]
        if (offer != null && (offer !is Map<*, *> || !validPrice(offer["eur"] ?: offer["price"]))) return null
        return VintedAnswer((offer as? Map<*, *>)?.let(::searchOffer))
    }

    /** The search is tried only after the book page has failed for [FALLBACK_AFTER], and then at most once per [FALLBACK_AFTER]. */
    const val FALLBACK_AFTER = 24 * 60 * 60 * 1000L
    fun fallbackDue(failingSince: Long?, lastTry: Long, now: Long) =
        failingSince != null && now - failingSince >= FALLBACK_AFTER && now - lastTry >= FALLBACK_AFTER

    /** While the book page works, the Vinted part of the former search is tested once a week; while it answers, it is asked per book. */
    const val VINTED_TEST_EVERY = 7 * 24 * 60 * 60 * 1000L
    fun vintedDue(open: Boolean, lastTest: Long, now: Long) = open || now - lastTest >= VINTED_TEST_EVERY

    /** "count|minUsedCents|retailers" for the details line. */
    fun encode(offers: List<Offer>): String = "${offers.count { it.used }}|${offers.filter { it.used }.minOfOrNull { it.cents } ?: 0}|" +
        offers.filter { it.used }.map { it.retailer.substringBefore(" (") }.distinct().take(3).joinToString(", ")

    fun detail(encoded: String?): String? {
        val p = encoded?.split('|', limit = 3)?.takeIf { it.size == 3 } ?: return null
        val count = p[0].toIntOrNull() ?: 0
        if (count == 0) return "Bei BUONO derzeit keine gebrauchten Angebote."
        return "Bei BUONO ${if (count == 1) "1 gebrauchtes Angebot" else "$count gebrauchte Angebote"} ab ${Booklooker.euro(p[1].toIntOrNull() ?: 0)}" +
            (if (p[2].isNotBlank()) " (${p[2]})" else "") + " (Angebotspreise)."
    }
}

object BuonoSource : BuyerSource {
    override val id = "buono"; override val label = "BUONO (Angebotspreise)"; override val prefKey = "source_buono"; override val batch = 25
    private val http = BuyerHttp(id, maxCalls = 30, gapMillis = 5_000L)
    private val client by lazy { OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build() }
    /** Honest identification: BUONO welcomes named readers on its book pages and refuses disguised browsers. */
    private val UA = "BuecherRadar/${de.buchradar.app.BuildConfig.VERSION_NAME} (private Buecherliste)"
    override fun pausedUntil(context: Context) = http.pausedUntil(context)
    override suspend fun offers(context: Context, isbns: List<String>): Map<String, Rebuy.Offer>? = null

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("buchradar_diagnostics", Context.MODE_PRIVATE)

    /** While the book page is paused, BUONO still runs when the former search is due for its test or answers. */
    fun fallbackUsable(context: Context, now: Long = System.currentTimeMillis()): Boolean {
        val p = prefs(context)
        return p.getBoolean("buono_search_open", false) ||
            Buono.fallbackDue(p.getLong("buono_page_failing_since", 0L).takeIf { it > 0 }, p.getLong("buono_search_try", 0L), now)
    }

    /**
     * All offers of the book page for one ISBN (empty when BUONO does not know the book or has no offers); null when
     * paused or busy. Unreadable pages are format failures, never "no offers". After a day of book-page failures the
     * former search is tried once a day; while it answers it stands in for the page. Its failures add to no pause.
     * While the book page works, Vinted is added when its former query answers again (tested weekly).
     */
    suspend fun lookup(context: Context, isbn: String): List<Buono.Offer>? {
        val p = prefs(context); val now = System.currentTimeMillis()
        if (now < pausedUntil(context)) return if (fallbackUsable(context, now)) searchFallback(context, isbn) else null
        val request = Request.Builder().url("https://getbuono.com/b/$isbn").header("User-Agent", UA).header("Accept", "text/html").build()
        val page = try { http.call(context, client, request, missingCodes = setOf(404)) } catch (stop: SourceStop) {
            pageFailed(p, now)
            if (fallbackUsable(context, now)) searchFallback(context, isbn)?.let { return it }
            throw stop
        } ?: return null
        // 404: BUONO does not know the book. No Vinted question for it either.
        val missing = page == BuyerHttp.MISSING
        val offers = if (missing) emptyList() else Buono.page(page, isbn) ?: run {
            pageFailed(p, now)
            val stop = http.stop(context, "Buchseite unlesbar")
            if (fallbackUsable(context, now)) searchFallback(context, isbn)?.let { return it }
            throw stop
        }
        p.edit().remove("buono_page_failing_since").putBoolean("buono_search_open", false).apply()
        SourceGuard.ok(context, id)
        if (missing) return offers
        return offers + listOfNotNull(vintedExtra(context, isbn))
    }

    private fun pageFailed(p: android.content.SharedPreferences, now: Long) {
        if (!p.contains("buono_page_failing_since")) p.edit().putLong("buono_page_failing_since", now).apply()
    }

    /** Vinted offer from the former search while it answers again; tested once a week otherwise. Never pauses BUONO. */
    private suspend fun vintedExtra(context: Context, isbn: String): Buono.Offer? {
        val p = prefs(context); val now = System.currentTimeMillis(); val open = p.getBoolean("buono_vinted_open", false)
        if (!Buono.vintedDue(open, p.getLong("buono_vinted_test", 0L), now)) return null
        val answer = Buono.vinted(fetch("https://getbuono.com/search/vinted/$isbn"))
        p.edit().putLong("buono_vinted_test", now).putBoolean("buono_vinted_open", answer != null).apply()
        if (answer != null && !open) de.buchradar.app.AppLog.add(context, "BUONO: Vinted-Abfrage antwortet wieder")
        if (answer == null && open) de.buchradar.app.AppLog.add(context, "BUONO: Vinted-Abfrage wieder gesperrt; nächster Test in einer Woche")
        return answer?.offer
    }

    private suspend fun fetch(url: String): String? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        try {
            client.newCall(Request.Builder().url(url).header("User-Agent", UA).header("Accept", "application/json").build()).execute()
                .use { if (it.isSuccessful) it.body?.string() else null }
        } catch (_: java.io.IOException) { null }
    }

    /**
     * The former search and its Vinted part for one ISBN; null when the search gives no valid answer. Logs only
     * changes, keeps its own once-a-day test and never touches the book page's pause.
     */
    private suspend fun searchFallback(context: Context, isbn: String): List<Buono.Offer>? {
        val p = prefs(context); val wasOpen = p.getBoolean("buono_search_open", false)
        if (wasOpen) kotlinx.coroutines.delay(5_000L) else p.edit().putLong("buono_search_try", System.currentTimeMillis()).apply()
        val shops = Buono.search(fetch("https://getbuono.com/search?q=$isbn"), isbn)
        // Vinted is asked with the daily test and then only while it answers, so a refusing endpoint is not hit per book.
        val askVinted = !wasOpen || !p.getBoolean("buono_search_vinted_off", false)
        val vinted = if (askVinted) Buono.vinted(fetch("https://getbuono.com/search/vinted/$isbn")) else null
        if (askVinted) p.edit().putBoolean("buono_search_vinted_off", vinted == null).apply()
        val offers = shops?.let { it + listOfNotNull(vinted?.offer) }
        p.edit().putBoolean("buono_search_open", offers != null).apply()
        if (offers != null && !wasOpen) de.buchradar.app.AppLog.add(context, "BUONO: Buchseite gestört, Suche antwortet als Ausweichweg")
        if (offers == null) de.buchradar.app.AppLog.add(context, "BUONO: Buchseite gestört, Ausweich-Suche ebenfalls nicht verfügbar")
        return offers
    }
}
