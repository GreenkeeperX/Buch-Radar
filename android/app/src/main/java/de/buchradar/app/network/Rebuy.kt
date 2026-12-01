package de.buchradar.app.network

import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import de.buchradar.app.domain.BookIdentity
import kotlin.math.roundToInt

/**
 * Pure rules for rebuy's bulk ISBN answer (the form behind rebuy.de/verkaufen, no official API).
 * Prices are cash buy-back offers in cent.
 */
object Rebuy {
    enum class Status { BUYS, NOT_BUYING, UNKNOWN }
    data class Offer(val status: Status, val priceCents: Int?)

    /** Books per request; small batches keep each request light. */
    const val BATCH = 10

    private val adapter = Moshi.Builder().build()
        .adapter<Map<String, Any?>>(Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java))

    private fun ids(product: Map<*, *>?): Set<String> =
        listOf("identifiers_ean", "identifiers_isbn").flatMap { (product?.get(it) as? List<*>).orEmpty() }
            .mapNotNull { BookIdentity.canonicalIsbn(it?.toString()) }.toSet()

    private fun cents(value: Any?): Int? = (value as? Number)?.toDouble()?.roundToInt()?.takeIf { it > 0 }

    /** Offer per requested ISBN-13; null when the answer is not the expected JSON. */
    fun parse(body: String?, requested: List<String>): Map<String, Offer>? {
        val map = runCatching { adapter.fromJson(body.orEmpty()) }.getOrNull() ?: return null
        if (map["purchasable"] !is List<*> && map["nonPurchasable"] !is List<*>) return null
        val wanted = requested.mapNotNull(BookIdentity::canonicalIsbn).toSet()
        val result = mutableMapOf<String, Offer>()
        (map["nonPurchasable"] as? List<*>).orEmpty().mapNotNull { it as? Map<*, *> }.forEach { row ->
            ids(row["product"] as? Map<*, *>).filter { it in wanted }.forEach { result[it] = Offer(Status.NOT_BUYING, null) }
        }
        (map["purchasable"] as? List<*>).orEmpty().mapNotNull { it as? Map<*, *> }.forEach { row ->
            val product = row["product"] as? Map<*, *>
            val price = cents(row["price"]) ?: cents(product?.get("price_purchase"))
            val accepted = row["accepted"] != false && product?.get("purchase_stop") != true
            ids(product).filter { it in wanted }.forEach { isbn ->
                result[isbn] = if (accepted && price != null) Offer(Status.BUYS, price) else Offer(Status.NOT_BUYING, null)
            }
        }
        wanted.filter { it !in result }.forEach { result[it] = Offer(Status.UNKNOWN, null) }
        return result
    }

    /** A JSON body is required; HTML (captcha, block page) means stop. */
    fun looksLikeBlockPage(contentType: String?, body: String?): Boolean =
        contentType?.contains("json", ignoreCase = true) != true ||
            body.orEmpty().trimStart().startsWith("<") ||
            body.orEmpty().contains("captcha", ignoreCase = true)
}
