package de.buchradar.app.network

import java.text.NumberFormat
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Pure evaluation of eBay asking prices (used books, one ISBN) into a calm hint. Asking prices are not sale
 * prices, so the hint only says that offering the book elsewhere might be worth it.
 */
object EbayPriceHint {
    const val MIN_COMPARABLE = 3
    /** Momox pays clearly less when its offer is below this share of the eBay median. */
    const val MOMOX_SHARE = 0.30

    data class Summary(val count: Int, val lowCents: Int, val highCents: Int, val medianCents: Int)

    /** Quartiles and median after removing outliers (1.5 × IQR); null without prices. */
    fun summarize(pricesCents: List<Int>): Summary? {
        val sorted = pricesCents.filter { it > 0 }.sorted()
        if (sorted.isEmpty()) return null
        if (sorted.size < MIN_COMPARABLE) return Summary(sorted.size, sorted.first(), sorted.last(), median(sorted))
        val q1 = quantile(sorted, 0.25); val q3 = quantile(sorted, 0.75); val iqr = q3 - q1
        val kept = sorted.filter { it >= q1 - 1.5 * iqr && it <= q3 + 1.5 * iqr }
        return Summary(kept.size, quantile(kept, 0.25).roundToInt(), quantile(kept, 0.75).roundToInt(), median(kept))
    }

    /** Text for the book details, or null when nothing is worth saying. */
    fun hint(summary: Summary?, momoxOfferCents: Int?): String? {
        if (summary == null) return null
        if (momoxOfferCents != null && momoxOfferCents >= summary.medianCents * MOMOX_SHARE) return null
        if (summary.count < MIN_COMPARABLE) return "Bei eBay vereinzelt angeboten."
        // Whole euros, rounded outwards so the range never claims more precision than asking prices have.
        val low = euro(summary.lowCents / 100 * 100); val high = euro((summary.highCents + 99) / 100 * 100)
        val range = if (low == high) "meist $low" else "meist $low bis $high"
        return "Bei eBay gebraucht ${summary.count} Angebote, $range (Angebotspreise). Woanders anbieten lohnt sich vielleicht."
    }

    /** Ask eBay only for books with an ISBN that Momox does not buy or pays little for (below 3 €). */
    fun worthAsking(hasIsbn: Boolean, momoxOfferCents: Int?): Boolean = hasIsbn && (momoxOfferCents == null || momoxOfferCents < 300)

    private fun median(sorted: List<Int>) = quantile(sorted, 0.5).roundToInt()

    private fun quantile(sorted: List<Int>, q: Double): Double {
        val position = (sorted.size - 1) * q
        val lower = sorted[position.toInt()]; val upper = sorted[minOf(sorted.size - 1, position.toInt() + 1)]
        return lower + (upper - lower) * (position - position.toInt())
    }

    private fun euro(cents: Int) = NumberFormat.getCurrencyInstance(Locale.GERMANY).apply { maximumFractionDigits = 0 }
        .format(cents / 100.0).replace(' ', ' ')
}
