package de.buchradar.app.domain

/**
 * The one short list hint behind the price. Which source, how much and when is shown only in the book details.
 * A confirmed buy-back price names the buyer ([Note.sure]); marketplace asking prices only say "evtl." – the
 * wording differs, so the colour is never the only signal.
 */
object Elsewhere {
    const val MAYBE_MORE = "Anderswo evtl. mehr"
    const val SELLABLE = "Anderswo verkäuflich"
    /** Books without ISBN: similar marketplace offers by title and author, edition not certain. */
    const val MAYBE_SELLABLE = "Anderswo evtl. verkäuflich"
    const val FRESH_MILLIS = 24 * 3_600_000L
    /** Another buyer must pay at least this much more than Momox, and at least [MIN_BUYBACK_SHARE] more. */
    const val MIN_BUYBACK_GAP_CENTS = 1
    const val MIN_BUYBACK_SHARE = 1.0

    /** A cash buy-back offer of another buyer, e.g. rebuy. */
    data class BuyBack(val buyer: String, val cents: Int, val at: Long)

    /** [prefix] in normal type, then [buyer] emphasised; [sure] = confirmed buy-back price (green), else amber. */
    /** [gainCents]: "+0,40 € bei X" (amount emphasised); without it "Ankauf bei X" (buyer emphasised). */
    data class Note(val prefix: String, val buyer: String?, val sure: Boolean, val gainCents: Int? = null) {
        val text get() = if (gainCents != null) "+${euro(gainCents)} bei ${buyer.orEmpty()}" else prefix + buyer.orEmpty()
    }

    fun euro(cents: Int): String = java.text.NumberFormat.getCurrencyInstance(java.util.Locale.GERMANY).format(cents / 100.0).replace('\u00A0', ' ')

    /**
     * One hint per book (only a hint, never part of the best price or the plan). [marketplaceAbove] must already be
     * measured against the best confirmed buyer (not only Momox): a marketplace clearly above every buy-back offer
     * wins; otherwise a buyer paying more than Momox does.
     */
    fun note(momoxOfferCents: Int?, momoxCheckedAt: Long?, buyBacks: List<BuyBack>, marketplaceAbove: Boolean, now: Long, freshMillis: Long = FRESH_MILLIS): Note? {
        if (marketplaceAbove) return Note(if (momoxOfferCents == null && buyBacks.none { now - it.at <= freshMillis }) SELLABLE else MAYBE_MORE, null, sure = false)
        val best = buyBacks.filter { now - it.at <= freshMillis && it.cents > 0 }.maxByOrNull { it.cents }
        if (momoxOfferCents == null && best != null) return Note("Ankauf bei ", best.buyer, sure = true)
        val momoxFresh = momoxCheckedAt != null && now - momoxCheckedAt <= freshMillis
        if (momoxOfferCents != null && momoxFresh && best != null && best.cents >= momoxOfferCents + MIN_BUYBACK_GAP_CENTS && best.cents >= momoxOfferCents * MIN_BUYBACK_SHARE)
            return Note("", best.buyer, sure = true, gainCents = best.cents - momoxOfferCents)
        return null
    }
}

/**
 * Traffic-light rating of buy-back offers within one book: green = best or at least 90 % of the best,
 * amber = at least half of the best, red = less than half or does not buy.
 */
object OfferRating {
    enum class Level { GOOD, OKAY, LOW, NONE }
    const val GOOD_SHARE = 0.9
    const val OKAY_SHARE = 0.5

    fun rate(cents: Int?, bestCents: Int?): Level = when {
        cents == null || cents <= 0 -> Level.NONE
        bestCents == null || cents >= bestCents * GOOD_SHARE -> Level.GOOD
        cents >= bestCents * OKAY_SHARE -> Level.OKAY
        else -> Level.LOW
    }
}

/** Consecutive checks with the same result, shown as one line with the period it held ("12.11.–14.11.2026"). */
object HistoryGroups {
    /** One stored row: result first seen at [from], last confirmed at [to]. */
    data class Span(val status: String, val priceCents: Int?, val from: Long, val to: Long, val error: String? = null, val source: String = "momox")
    data class Group(val status: String, val priceCents: Int?, val firstAt: Long, val lastAt: Long, val error: String?, val source: String = "momox") {
        val single get() = firstAt == lastAt
    }

    /** [newestFirst] rows → groups, newest first; equal neighbours (also from older builds) merge. */
    fun of(newestFirst: List<Span>): List<Group> =
        newestFirst.groupBy { it.source }.values.flatMap { spans ->
            val out = mutableListOf<Group>()
            spans.sortedByDescending { it.to }.forEach { span ->
                val last = out.lastOrNull()
                if (last != null && last.status == span.status && last.priceCents == span.priceCents && last.error == span.error) {
                    out[out.lastIndex] = last.copy(firstAt = minOf(last.firstAt, span.from))
                } else out += Group(span.status, span.priceCents, span.from, span.to, span.error, span.source)
            }
            out
        }.sortedByDescending { it.lastAt }
}

/**
 * Guards against lasting wrong prices. An offer is unusual when it is more than three times the next-best buy-back
 * offer and over 5 € above it, or above the cheapest marketplace asking price. Ignored or unconfirmed unusual
 * offers count nowhere (best price, list hint, plan).
 */
object OfferCheck {
    enum class Status { OK, IGNORED, UNUSUAL }
    data class Offer(val source: String, val cents: Int?)

    /**
     * Judged only against other buy-back offers. Marketplace asking prices are the least certain data and cannot be
     * ignored by the user, so they never decide whether a buyer counts.
     */
    fun unusual(cents: Int, othersCents: List<Int>): Boolean {
        val second = othersCents.filter { it > 0 }.maxOrNull()
        return second != null && cents > second * 3 && cents - second > 500
    }

    /** [ignored] sources; [confirmed] source → price the user accepted. Momox is never judged here. */
    fun statuses(offers: List<Offer>, ignored: Set<String>, confirmed: Map<String, Int?>): Map<String, Status> =
        offers.associate { offer ->
            val cents = offer.cents
            offer.source to when {
                offer.source in ignored -> Status.IGNORED
                offer.source == "momox" || cents == null || cents <= 0 -> Status.OK
                confirmed[offer.source] == cents -> Status.OK
                unusual(cents, offers.filter { it.source != offer.source && it.source !in ignored }.mapNotNull { it.cents }) -> Status.UNUSUAL
                else -> Status.OK
            }
        }
}


/**
 * One row per buyer: a buyer queried directly and through Werzahltmehr ("wzm-<slug>") is shown once. The direct value
 * wins while it is at most two days old; otherwise the Werzahltmehr value stands in and is marked as such.
 */
object BuyerMerge {
    const val MAX_DIRECT_AGE = 2 * 86_400_000L
    data class Row(val source: String, val seenAt: Long, val viaComparison: Boolean)

    fun directOf(source: String): String? = source.removePrefix("wzm-").takeIf { source.startsWith("wzm-") }

    /** Sources to keep among the latest rows of one book. */
    fun keep(rows: List<Row>, now: Long): Set<String> {
        val bySource = rows.associateBy { it.source }
        return rows.filter { row ->
            val direct = directOf(row.source)
            if (direct == null) {
                val fallback = bySource["wzm-${row.source}"]
                fallback == null || now - row.seenAt <= MAX_DIRECT_AGE
            } else {
                val d = bySource[direct]
                d == null || now - d.seenAt > MAX_DIRECT_AGE
            }
        }.map { it.source }.toSet()
    }

    /** Same-day direct and comparison values that differ by more than half and more than 1 €. */
    fun disagree(directCents: Int, viaCents: Int): Boolean {
        val diff = kotlin.math.abs(directCents - viaCents)
        return diff > 100 && diff > maxOf(directCents, viaCents) * 0.5
    }
}


/** List sections "Nach Ankäufer": each book under its best confirmed buyer, then marketplace-only, then no purchase. */
object BuyerGroups {
    const val MARKET = "__market"
    const val NONE = "__none"
    data class Best(val source: String, val label: String, val cents: Int)
    data class Group<T>(val key: String, val label: String, val items: List<T>, val sumCents: Int)

    fun <T> of(items: List<T>, best: (T) -> Best?, marketplace: (T) -> Boolean): List<Group<T>> {
        val withBest = items.map { it to best(it) }
        val buyers = withBest.filter { it.second != null }.groupBy { it.second!!.source }.map { (source, rows) ->
            Group(source, rows.first().second!!.label, rows.sortedByDescending { it.second!!.cents }.map { it.first }, rows.sumOf { it.second!!.cents })
        }.sortedWith(compareByDescending<Group<T>> { it.sumCents }.thenBy { it.label.lowercase() })
        val rest = withBest.filter { it.second == null }.map { it.first }
        val market = rest.filter(marketplace)
        val none = rest.filterNot(marketplace)
        return buyers + listOfNotNull(
            market.takeIf { it.isNotEmpty() }?.let { Group(MARKET, "Nur Marktplätze", it, 0) },
            none.takeIf { it.isNotEmpty() }?.let { Group(NONE, "Kein Ankauf", it, 0) })
    }
}


/** When a stored price counts as outdated: older than twice the check interval, at least three days. */
object Staleness {
    fun limitMillis(intervalMillis: Long): Long = maxOf(3 * 86_400_000L, 2 * intervalMillis)
    fun stale(at: Long?, now: Long, intervalMillis: Long): Boolean = at == null || now - at > limitMillis(intervalMillis)
}
