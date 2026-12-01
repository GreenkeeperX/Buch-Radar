package de.buchradar.app.network

import java.text.NumberFormat
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Pure evaluation of eBay asking prices (used books, one ISBN) into a calm hint. Asking prices are not sale
 * prices, so the hint only says that offering the book elsewhere might be worth it.
 */
object EbayPriceHint {
    /** A price is named only from this many comparable used offers of the exact ISBN. */
    const val MIN_COMPARABLE = 5
    /** The lower quartile must be at least this much above the Momox offer (or above 0 without offer). */
    const val MIN_GAP_CENTS = 500

    private val lotWords = Regex("(?i)konvolut|\\bpaket\\b|sammlung|\\bset\\b|\\d+\\s*(x\\s*)?bücher|bücherpaket|\\blot\\b")

    /** Lots and bundles are not comparable with one book. */
    fun isLot(title: String?): Boolean = title != null && lotWords.containsMatchIn(title)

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

    /**
     * Text for the book details, or null when nothing is worth saying. With enough offers it names the lower
     * quartile ("ab etwa"), and only when that is clearly above what Momox pays.
     */
    fun hint(summary: Summary?, momoxOfferCents: Int?): String? {
        if (summary == null) return null
        if (summary.count < MIN_COMPARABLE) return if (momoxOfferCents == null) "Bei eBay vereinzelt angeboten." else null
        if (summary.lowCents < (momoxOfferCents ?: 0) + MIN_GAP_CENTS) return null
        return "Bei eBay gebraucht ${summary.count} Angebote ab etwa ${euro(summary.lowCents / 100 * 100)} (Angebotspreise). Woanders anbieten lohnt sich vielleicht."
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
