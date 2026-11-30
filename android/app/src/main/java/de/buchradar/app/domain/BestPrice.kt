package de.buchradar.app.domain

import de.buchradar.app.data.CheckHistory

/**
 * The best Momox offer for one book from the stored check history (selling: the highest offer is best). A
 * current offer within 2 % of the best counts as "at the best price". Failed or empty checks never count.
 */
object BestPrice {
    data class Status(val bestCents: Int, val bestAt: Long, val atBest: Boolean, val belowCents: Int)

    /** Null with fewer than two successful offers: a single price is trivially its own best. */
    fun of(history: List<CheckHistory>, currentOfferCents: Int?): Status? {
        val offers = history.filter { it.status == "AVAILABLE" && (it.priceCents ?: 0) > 0 }
        if (offers.size < 2) return null
        val best = offers.maxOf { it.priceCents!! }
        val bestAt = offers.filter { it.priceCents!! >= best * 0.98 }.maxOf { it.checkedAt }
        val current = currentOfferCents ?: 0
        val atBest = current > 0 && current >= best * 0.98
        return Status(best, bestAt, atBest, if (atBest) 0 else best - current)
    }
}
