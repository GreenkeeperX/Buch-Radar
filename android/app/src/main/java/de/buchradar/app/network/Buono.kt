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
 * BUONO compares shop and marketplace offers (incl. used offers from Vinted) for an ISBN, the way its web page asks:
 * GET /search?q=<isbn> and /search/vinted/<isbn>. Asking prices only, shown with the marketplaces.
 */
object Buono {
    data class Offer(val retailer: String, val cents: Int, val used: Boolean)

    private val adapter = Moshi.Builder().build()
        .adapter<Map<String, Any?>>(Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java))

    private fun offer(m: Map<*, *>): Offer? {
        val cents = ((m["eur"] ?: m["price"]) as? Number)?.toDouble()?.times(100)?.roundToInt()?.takeIf { it > 0 } ?: return null
        if (m["eur"] == null && (m["currency"] as? String)?.uppercase() != "EUR") return null
        return Offer((m["retailer"] as? String)?.take(40) ?: "?", cents, (m["condition"] as? String)?.lowercase()?.contains("used") == true)
    }

    /** Offers of /search for exactly this ISBN-13. */
    fun search(body: String?, isbn: String): List<Offer> {
        val results = runCatching { adapter.fromJson(body.orEmpty()) }.getOrNull()?.get("results") as? List<*> ?: return emptyList()
        return results.mapNotNull { it as? Map<*, *> }.filter { BookIdentity.canonicalIsbn(it["isbn"]?.toString()) == isbn }
            .flatMap { (it["offers"] as? List<*>).orEmpty().mapNotNull { o -> (o as? Map<*, *>)?.let(::offer) } }
    }

    fun vinted(body: String?): Offer? = (runCatching { adapter.fromJson(body.orEmpty()) }.getOrNull()?.get("offer") as? Map<*, *>)?.let(::offer)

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
    private const val UA = "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36"
    override fun pausedUntil(context: Context) = http.pausedUntil(context)
    override suspend fun offers(context: Context, isbns: List<String>): Map<String, Rebuy.Offer>? = null

    private fun get(url: String) = Request.Builder().url(url).header("User-Agent", UA).header("Accept", "application/json").build()

    /** All offers for one ISBN (shops and Vinted); null when paused or busy. */
    suspend fun lookup(context: Context, isbn: String): List<Buono.Offer>? {
        val main = http.call(context, client, get("https://getbuono.com/search?q=$isbn")) ?: return null
        val vinted = http.call(context, client, get("https://getbuono.com/search/vinted/$isbn"))
        SourceGuard.ok(context, id)
        return Buono.search(main, isbn) + listOfNotNull(Buono.vinted(vinted))
    }
}
