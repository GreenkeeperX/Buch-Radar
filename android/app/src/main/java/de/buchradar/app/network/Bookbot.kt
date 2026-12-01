package de.buchradar.app.network

import android.content.Context
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * Bookbot sells books on commission; its scanner answers whether it wants a book and an expected payout range.
 * Shown only as an estimate ("geschätzt"), never as a fixed buy-back price, not in the sales plan or list hints.
 */
object Bookbot {
    data class Estimate(val want: Boolean, val minCents: Int?, val maxCents: Int?)

    private val adapter = Moshi.Builder().build()
        .adapter<Map<String, Any?>>(Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java))

    fun parse(body: String?): Estimate? {
        val map = runCatching { adapter.fromJson(body.orEmpty()) }.getOrNull() ?: return null
        val want = map["want"] as? Boolean ?: return null
        val range = ((map["infos"] as? List<*>)?.firstOrNull() as? Map<*, *>)?.get("buyBackPriceRange") as? Map<*, *>
            ?: (map["info"] as? Map<*, *>)?.get("expectedPriceRange") as? Map<*, *>
        fun cents(v: Any?) = (v as? Number)?.toDouble()?.times(100)?.roundToInt()?.takeIf { it > 0 }
        val eur = (range?.get("currency") as? String)?.uppercase() == "EUR"
        return Estimate(want, cents(range?.get("min")).takeIf { eur }, cents(range?.get("max")).takeIf { eur })
    }

    fun encode(e: Estimate) = "${if (e.want) 1 else 0}|${e.minCents ?: 0}|${e.maxCents ?: 0}"

    fun detail(encoded: String?): String? {
        val p = encoded?.split('|')?.mapNotNull(String::toIntOrNull)?.takeIf { it.size == 3 } ?: return null
        if (p[0] == 0) return "Bookbot (geschätzt): nimmt dieses Buch derzeit nicht."
        if (p[1] == 0) return "Bookbot (geschätzt): würde das Buch nehmen, Betrag offen."
        return "Bookbot (geschätzt): ${Booklooker.euro(p[1])} bis ${Booklooker.euro(p[2])} nach Verkauf auf Provision."
    }
}

object BookbotSource : BuyerSource {
    override val id = "bookbot"; override val label = "Bookbot (geschätzt)"; override val prefKey = "source_bookbot"; override val batch = 25
    private val http = BuyerHttp(id, maxCalls = 20, gapMillis = 8_000L)
    private val client by lazy { OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(25, TimeUnit.SECONDS).build() }
    private const val UA = "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36"
    override fun pausedUntil(context: Context) = http.pausedUntil(context)
    override suspend fun offers(context: Context, isbns: List<String>): Map<String, Rebuy.Offer>? = null

    suspend fun estimate(context: Context, isbn: String): Bookbot.Estimate? {
        val body = http.call(context, client, Request.Builder().url("https://bookbot.de/adonis/v1/books/do-we-want-this-or-not?isbn=$isbn")
            .header("User-Agent", UA).header("Accept", "application/json").header("Referer", "https://bookbot.de/book-scanner").build()) ?: return null
        val parsed = Bookbot.parse(body) ?: throw http.stop(context, "Antwort nicht lesbar")
        SourceGuard.ok(context, id)
        return parsed
    }
}
