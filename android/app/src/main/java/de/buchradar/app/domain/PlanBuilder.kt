package de.buchradar.app.domain

import de.buchradar.app.data.BookEntity
import de.buchradar.app.data.CheckHistory
import de.buchradar.app.data.OfferMark

/**
 * Sales plan from stored data, shared by the list and the background notification: fresh Momox offers and fresh,
 * not ignored, not unusual buyer offers (one row per buyer after [BuyerMerge]). Marketplaces and estimates never
 * enter. [minCentsOf] gives a minimum read from a buyer's page, if any.
 */
object PlanBuilder {
    data class Result(val plan: SalesPlan.Plan, val labels: Map<String, String>)

    fun build(books: List<BookEntity>, latestBuyerRows: List<CheckHistory>, marks: List<OfferMark>, freshLimit: Long, now: Long,
              minCentsOf: (String) -> Int?, labelOf: (String) -> String): Result {
        val buyersByIsbn = latestBuyerRows.groupBy { it.isbn }.mapValues { (_, rows) ->
            val keep = BuyerMerge.keep(rows.map { BuyerMerge.Row(it.source, it.seenAt, it.source.startsWith("wzm-")) }, now)
            rows.filter { it.source in keep }
        }
        val marksByIsbn = marks.groupBy { it.isbn }
        val labels = mutableMapOf("momox" to "Momox")
        val offers = books.filter { it.soldAt == null && it.isbn.isNotBlank() }.associate { book ->
            val momox = BookListQuery.offeredCents(book)?.takeIf { book.lastCheckedAt != null && now - book.lastCheckedAt <= freshLimit }
            val bought = buyersByIsbn[book.isbn].orEmpty().filter { it.status == "BUYS" && it.priceCents != null && now - it.seenAt <= freshLimit }
            val bookMarks = marksByIsbn[book.isbn].orEmpty()
            val checked = OfferCheck.statuses(
                listOf(OfferCheck.Offer("momox", momox)) + bought.map { OfferCheck.Offer(it.source, it.priceCents) },
                bookMarks.filter { it.mark == OfferMark.IGNORE }.map { it.source }.toSet(),
                bookMarks.filter { it.mark == OfferMark.CONFIRM }.associate { it.source to it.priceCents })
            val map = mutableMapOf<String, Int>()
            if (momox != null && checked["momox"] == OfferCheck.Status.OK) map["momox"] = momox
            bought.filter { checked[it.source] == OfferCheck.Status.OK }.forEach {
                map[it.source] = it.priceCents!!; labels[it.source] = it.buyer ?: labelOf(it.source)
            }
            book.id to map
        }.filterValues { it.isNotEmpty() }
        val sources = offers.values.flatMap { it.keys }.distinct()
        val read = sources.mapNotNull { src -> minCentsOf(src)?.let { src to it } }.toMap()
        val minimums = sources.mapNotNull { src -> SalesPlan.minimumOf(src, read)?.let { src to it } }.toMap()
        val shipping = sources.filter { it !in read }.mapNotNull { src -> SalesPlan.shippingOf(src)?.let { src to it } }.toMap()
        return Result(SalesPlan.plan(offers, minimums.filterKeys { it !in shipping }, shipping), labels)
    }
}
