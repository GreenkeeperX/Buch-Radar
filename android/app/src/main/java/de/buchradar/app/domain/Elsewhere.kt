package de.buchradar.app.domain

/**
 * The one short list hint behind the price. Which source, how much and when is shown only in the book details.
 */
object Elsewhere {
    const val MORE = "Anderswo mehr"
    const val SELLABLE = "Anderswo verkäuflich"
    const val FRESH_MILLIS = 24 * 3_600_000L
    /** Another buyer must pay at least this much more than Momox. */
    const val MIN_BUYBACK_GAP_CENTS = 100

    /** A cash buy-back offer of another buyer, e.g. rebuy. */
    data class BuyBack(val buyer: String, val cents: Int, val at: Long)

    fun ankaufBei(buyer: String) = "Ankauf bei $buyer"

    /**
     * [momoxOfferCents] is null when Momox does not buy. A fresh buy-back offer beats Momox by at least 1 € → "Anderswo mehr";
     * without a Momox offer the best fresh buyer is named. [marketplaceAbove] (booklooker/eBay asking prices) only
     * counts when no buy-back offer applies.
     */
    fun note(momoxOfferCents: Int?, momoxCheckedAt: Long?, buyBacks: List<BuyBack>, marketplaceAbove: Boolean, now: Long): String? {
        val best = buyBacks.filter { now - it.at <= FRESH_MILLIS && it.cents > 0 }.maxByOrNull { it.cents }
        if (momoxOfferCents == null && best != null) return ankaufBei(best.buyer)
        val momoxFresh = momoxCheckedAt != null && now - momoxCheckedAt <= FRESH_MILLIS
        if (momoxOfferCents != null && momoxFresh && best != null && best.cents >= momoxOfferCents + MIN_BUYBACK_GAP_CENTS) return MORE
        if (!marketplaceAbove) return null
        return if (momoxOfferCents == null) SELLABLE else MORE
    }
}
