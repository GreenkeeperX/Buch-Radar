package de.buchradar.app.domain

/**
 * The one short list hint behind the price. Which source, how much and when is shown only in the book details.
 * A confirmed buy-back price names the buyer ([Note.sure]); marketplace asking prices only say "evtl." – the
 * wording differs, so the colour is never the only signal.
 */
object Elsewhere {
    const val MAYBE_MORE = "Anderswo evtl. mehr"
    const val SELLABLE = "Anderswo verkäuflich"
    const val FRESH_MILLIS = 24 * 3_600_000L
    /** Another buyer must pay at least this much more than Momox. */
    const val MIN_BUYBACK_GAP_CENTS = 100

    /** A cash buy-back offer of another buyer, e.g. rebuy. */
    data class BuyBack(val buyer: String, val cents: Int, val at: Long)

    /** [prefix] in normal type, then [buyer] emphasised; [sure] = confirmed buy-back price (green), else amber. */
    data class Note(val prefix: String, val buyer: String?, val sure: Boolean) {
        val text get() = prefix + buyer.orEmpty()
    }

    fun note(momoxOfferCents: Int?, momoxCheckedAt: Long?, buyBacks: List<BuyBack>, marketplaceAbove: Boolean, now: Long): Note? {
        val best = buyBacks.filter { now - it.at <= FRESH_MILLIS && it.cents > 0 }.maxByOrNull { it.cents }
        if (momoxOfferCents == null && best != null) return Note("Ankauf bei ", best.buyer, sure = true)
        val momoxFresh = momoxCheckedAt != null && now - momoxCheckedAt <= FRESH_MILLIS
        if (momoxOfferCents != null && momoxFresh && best != null && best.cents >= momoxOfferCents + MIN_BUYBACK_GAP_CENTS)
            return Note("Mehr bei ", best.buyer, sure = true)
        if (!marketplaceAbove) return null
        return Note(if (momoxOfferCents == null) SELLABLE else MAYBE_MORE, null, sure = false)
    }
}

/**
 * Traffic-light rating of buy-back offers within one book: green = best or at least 90 % of the best,
 * amber = buys but clearly less, red = does not buy.
 */
object OfferRating {
    enum class Level { GOOD, OKAY, NONE }
    const val GOOD_SHARE = 0.9

    fun rate(cents: Int?, bestCents: Int?): Level = when {
        cents == null || cents <= 0 -> Level.NONE
        bestCents == null || cents >= bestCents * GOOD_SHARE -> Level.GOOD
        else -> Level.OKAY
    }
}

/** Consecutive checks with the same result, shown as one line ("3× 1,20 €, 12.–14.11."). */
object HistoryGroups {
    data class Group(val status: String, val priceCents: Int?, val count: Int, val firstAt: Long, val lastAt: Long, val error: String?)

    /** [newestFirst] checks → groups, newest first. Errors are never merged with each other's texts. */
    fun of(newestFirst: List<Triple<String, Int?, Long>>, errors: List<String?> = List(newestFirst.size) { null }): List<Group> {
        val out = mutableListOf<Group>()
        newestFirst.forEachIndexed { i, (status, price, at) ->
            val last = out.lastOrNull()
            if (last != null && last.status == status && last.priceCents == price && last.error == errors[i]) {
                out[out.lastIndex] = last.copy(count = last.count + 1, firstAt = at)
            } else out += Group(status, price, 1, at, at, errors[i])
        }
        return out
    }
}
