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

    /** Offers of the book page for exactly this ISBN-13; empty without a matching Book entry. */
    fun page(html: String?, isbn: String): List<Offer> = ldJson.findAll(html.orEmpty())
        .mapNotNull { runCatching { adapter.fromJson(it.groupValues[1]) }.getOrNull() }
        .filter { BookIdentity.canonicalIsbn((it["isbn"] ?: it["gtin13"])?.toString()) == isbn }
        .flatMap { book -> ((book["offers"] as? Map<*, *>)?.get("offers") as? List<*>).orEmpty().asSequence() }
        .mapNotNull { (it as? Map<*, *>)?.let(::offer) }.toList()

    private fun offer(m: Map<*, *>): Offer? {
        if ((m["priceCurrency"] as? String)?.uppercase() != "EUR") return null
        val cents = m["price"]?.toString()?.toBigDecimalOrNull()?.movePointRight(2)?.toDouble()?.roundToInt()?.takeIf { it > 0 } ?: return null
        val seller = ((m["seller"] as? Map<*, *>)?.get("name") as? String)?.take(40) ?: "?"
        return Offer(seller, cents, (m["itemCondition"] as? String)?.contains("UsedCondition") == true)
    }

    /** Offers of the former /search answer for exactly this ISBN-13 (only the rare fallback test asks it). */
    fun search(body: String?, isbn: String): List<Offer> {
        val results = runCatching { adapter.fromJson(body.orEmpty()) }.getOrNull()?.get("results") as? List<*> ?: return emptyList()
        return results.mapNotNull { it as? Map<*, *> }.filter { BookIdentity.canonicalIsbn(it["isbn"]?.toString()) == isbn }
            .flatMap { (it["offers"] as? List<*>).orEmpty().mapNotNull { o -> (o as? Map<*, *>)?.let(::searchOffer) } }
    }

    private fun searchOffer(m: Map<*, *>): Offer? {
        val cents = ((m["eur"] ?: m["price"]) as? Number)?.toDouble()?.times(100)?.roundToInt()?.takeIf { it > 0 } ?: return null
        if (m["eur"] == null && (m["currency"] as? String)?.uppercase() != "EUR") return null
        return Offer((m["retailer"] as? String)?.take(40) ?: "?", cents, (m["condition"] as? String)?.lowercase()?.contains("used") == true)
    }

    /** The single Vinted offer of the former /search/vinted answer. */
    fun vinted(body: String?): Offer? = (runCatching { adapter.fromJson(body.orEmpty()) }.getOrNull()?.get("offer") as? Map<*, *>)?.let(::searchOffer)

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

    /**
     * All offers of the book page for one ISBN (empty when BUONO does not know the book); null when paused or busy.
     * When the book page has failed for a day, the former search is tried once a day as a test; its failure counts
     * toward no pause, so it never slows the book page down. While the book page works, Vinted is added when its
     * former query answers again (tested weekly).
     */
    suspend fun lookup(context: Context, isbn: String): List<Buono.Offer>? {
        val request = Request.Builder().url("https://getbuono.com/b/$isbn").header("User-Agent", UA).header("Accept", "text/html").build()
        val page = try { http.call(context, client, request, missingCodes = setOf(404)) } catch (stop: SourceStop) {
            val p = prefs(context); val now = System.currentTimeMillis()
            if (!p.contains("buono_page_failing_since")) p.edit().putLong("buono_page_failing_since", now).apply()
            val since = p.getLong("buono_page_failing_since", now)
            if (Buono.fallbackDue(since, p.getLong("buono_search_try", 0L), now)) {
                p.edit().putLong("buono_search_try", now).apply()
                searchFallback(context, isbn)?.let { return it }
            }
            throw stop
        } ?: return null
        prefs(context).edit().remove("buono_page_failing_since").apply()
        SourceGuard.ok(context, id)
        return Buono.page(page, isbn) + listOfNotNull(vintedExtra(context, isbn))
    }

    /** Vinted offer from the former search while it answers again; tested once a week otherwise. Never pauses BUONO. */
    private suspend fun vintedExtra(context: Context, isbn: String): Buono.Offer? {
        val p = prefs(context); val now = System.currentTimeMillis(); val open = p.getBoolean("buono_vinted_open", false)
        if (!Buono.vintedDue(open, p.getLong("buono_vinted_test", 0L), now)) return null
        val body = fetch("https://getbuono.com/search/vinted/$isbn")?.takeIf { "\"offer\"" in it }
        p.edit().putLong("buono_vinted_test", now).putBoolean("buono_vinted_open", body != null).apply()
        if (body != null && !open) de.buchradar.app.AppLog.add(context, "BUONO: Vinted-Abfrage antwortet wieder")
        if (body == null && open) de.buchradar.app.AppLog.add(context, "BUONO: Vinted-Abfrage wieder gesperrt; nächster Test in einer Woche")
        return body?.let(Buono::vinted)
    }

    private suspend fun fetch(url: String): String? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        try {
            client.newCall(Request.Builder().url(url).header("User-Agent", UA).header("Accept", "application/json").build()).execute()
                .use { if (it.isSuccessful) it.body?.string() else null }
        } catch (_: java.io.IOException) { null }
    }

    /** Honest requests to the former search and its Vinted part; null when neither answers. Failures are only logged. */
    private suspend fun searchFallback(context: Context, isbn: String): List<Buono.Offer>? {
        val shops = fetch("https://getbuono.com/search?q=$isbn")?.takeIf { "\"results\"" in it }?.let { Buono.search(it, isbn) }
        val vinted = fetch("https://getbuono.com/search/vinted/$isbn")?.let(Buono::vinted)
        val offers = if (shops == null && vinted == null) null else shops.orEmpty() + listOfNotNull(vinted)
        de.buchradar.app.AppLog.add(context, if (offers != null) "BUONO: Buchseite gestört, Suche antwortet als Ausweichweg" else "BUONO: Buchseite gestört, Ausweich-Suche ebenfalls nicht verfügbar")
        return offers
    }
}
