package de.buchradar.app.domain

/**
 * Sales plan: which buyer gets which book so that the total payout is highest while every buyer that is used
 * reaches its minimum value. For up to [EXACT_BUYERS] buyers every set of buyers is tried (each book goes to its
 * best buyer in the set; sets where a used buyer misses its minimum are skipped); with more buyers, buyers below
 * their minimum are dropped one by one, the smallest first.
 */
object SalesPlan {
    const val EXACT_BUYERS = 14
    /**
     * Known minimum values (or free-shipping thresholds that act like one) in cent, as of 01.12.2026:
     * Momox 10 € (Ankaufsbedingungen); rebuy free shipping from 10 € (rebuy.de/verkaufen/buecher); 1000Books free
     * shipping from 15 € (their cart answer "freeShippingAt": 15); ZOXS free shipping from 50 € (trusted.de, to be
     * confirmed); Buchmaxe 15 € (comparison page); medifanten free parcel label from 20 € and 5 items, below that the
     * seller pays postage (medifanten.de FAQ, 21.12.2026). Resell-Radar: free label for every sale, no minimum known.
     * Werzahltmehr buyers ("wzm-<slug>") use the same values as the direct buyer.
     */
    val DEFAULT_MINIMUMS = mapOf("momox" to 1_000, "rebuy" to 1_000, "1000books" to 1_500, "buchmaxe" to 1_500, "medifanten" to 2_000)

    /** Minimum number of items for free shipping, where a buyer has one besides the value. */
    val MIN_ITEMS = mapOf("medifanten" to 5)
    private fun minItems(buyer: String) = MIN_ITEMS[buyer.removePrefix("wzm-")] ?: 0

    /**
     * Buyers that also buy below their free-shipping limit and charge a known shipping fee instead (cent): the plan
     * counts the payout minus the fee there instead of a hard minimum. Studibuch: shipping label 5,90 € below 10 €
     * (their settings); ZOXS: 4,95 € below 50 € (trusted.de, 01.12.2026).
     */
    val SHIPPING = mapOf("studibuch" to (1_000 to 590), "zoxs" to (5_000 to 495))

    /** Free-shipping limit and fee of a source, null when the limit is a hard minimum or unknown. */
    fun shippingOf(source: String): Pair<Int, Int>? = SHIPPING[source.removePrefix("wzm-")]

    /** Minimum for a source; values read from the buyer itself (e.g. Buchlando 20 €) win over [DEFAULT_MINIMUMS]. */
    fun minimumOf(source: String, read: Map<String, Int>): Int? = read[source] ?: DEFAULT_MINIMUMS[source.removePrefix("wzm-")]

    data class Assignment(val buyer: String, val cents: Int)
    /** [shippingCents]: fee deducted because the sum stays below the free-shipping limit. */
    data class BuyerTotal(val buyer: String, val count: Int, val sumCents: Int, val minCents: Int?, val reached: Boolean, val shippingCents: Int = 0)
    data class Plan(val assignments: Map<String, Assignment>, val totals: List<BuyerTotal>, val unassigned: List<String>) {
        val sumCents get() = assignments.values.sumOf { it.cents }
        /** Payout after shipping fees. */
        val netCents get() = sumCents - totals.sumOf { it.shippingCents }
    }

    /** [offers]: book id → buyer → cents (only valid, current offers). [minimums]: buyer → minimum in cent. */
    fun plan(offers: Map<String, Map<String, Int>>, minimums: Map<String, Int>, shipping: Map<String, Pair<Int, Int>> = emptyMap()): Plan {
        val buyers = offers.values.flatMap { it.keys }.distinct().sorted()
        val chosen = if (buyers.size <= EXACT_BUYERS) exact(offers, buyers, minimums, shipping) else greedy(offers, buyers, minimums)
        val assignments = assign(offers, chosen)
        val totals = assignments.values.groupBy { it.buyer }.map { (buyer, list) ->
            val sum = list.sumOf { it.cents }; val min = minimums[buyer]; val ship = shipping[buyer]
            BuyerTotal(buyer, list.size, sum, min ?: ship?.first, (min == null || sum >= min) && list.size >= minItems(buyer), fee(sum, ship))
        }.sortedByDescending { it.sumCents }
        return Plan(assignments, totals, offers.keys.filter { it !in assignments })
    }

    private fun assign(offers: Map<String, Map<String, Int>>, allowed: Set<String>): Map<String, Assignment> =
        offers.mapNotNull { (book, byBuyer) ->
            byBuyer.filterKeys { it in allowed }.maxWithOrNull(compareBy<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
                ?.let { book to Assignment(it.key, it.value) }
        }.toMap()

    private fun fee(sum: Int, ship: Pair<Int, Int>?): Int = if (ship != null && sum < ship.first) ship.second else 0

    private fun valid(assignments: Map<String, Assignment>, minimums: Map<String, Int>): Boolean =
        assignments.values.groupBy { it.buyer }.all { (buyer, list) -> list.sumOf { it.cents } >= (minimums[buyer] ?: 0) && list.size >= minItems(buyer) }

    /** Highest payout after shipping fees; a buyer whose fee eats its payout is simply not used. */
    private fun exact(offers: Map<String, Map<String, Int>>, buyers: List<String>, minimums: Map<String, Int>,
                      shipping: Map<String, Pair<Int, Int>>): Set<String> {
        var best = emptySet<String>(); var bestSum = -1
        for (mask in 0 until (1 shl buyers.size)) {
            val set = buyers.filterIndexed { i, _ -> mask and (1 shl i) != 0 }.toSet()
            val a = assign(offers, set)
            if (!valid(a, minimums)) continue
            val sum = a.values.groupBy { it.buyer }.values.sumOf { list -> list.sumOf { it.cents } - fee(list.sumOf { it.cents }, shipping[list.first().buyer]) }
            if (sum > bestSum) { bestSum = sum; best = set }
        }
        return best
    }

    private fun greedy(offers: Map<String, Map<String, Int>>, buyers: List<String>, minimums: Map<String, Int>): Set<String> {
        val set = buyers.toMutableSet()
        while (true) {
            val a = assign(offers, set)
            val failing = a.values.groupBy { it.buyer }.filter { (b, l) -> l.sumOf { it.cents } < (minimums[b] ?: 0) || l.size < minItems(b) }
            if (failing.isEmpty()) return set
            set -= failing.minByOrNull { (_, l) -> l.sumOf { it.cents } }!!.key
        }
    }

    /** Short reason when the plan does not use the single best offer of a book. */
    fun reason(bestBuyer: String, bestLabel: String, plan: Plan): String? {
        val total = plan.totals.firstOrNull { it.buyer == bestBuyer }
        return if (total == null) "$bestLabel zahlt mehr, erreicht aber den Mindestwert nicht" else null
    }

    /** Latest plan of the list, for the book details. */
    @Volatile var current: Plan? = null
    @Volatile var labels: Map<String, String> = emptyMap()
}
