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
     * confirmed); Buchmaxe 15 € (comparison page). medifanten and Resell-Radar: none known.
     * Werzahltmehr buyers ("wzm-<slug>") use the same values as the direct buyer.
     */
    val DEFAULT_MINIMUMS = mapOf("momox" to 1_000, "rebuy" to 1_000, "1000books" to 1_500, "zoxs" to 5_000, "buchmaxe" to 1_500)

    /** Minimum for a source; values read from the buyer itself (e.g. Buchlando 20 €) win over [DEFAULT_MINIMUMS]. */
    fun minimumOf(source: String, read: Map<String, Int>): Int? = read[source] ?: DEFAULT_MINIMUMS[source.removePrefix("wzm-")]

    data class Assignment(val buyer: String, val cents: Int)
    data class BuyerTotal(val buyer: String, val count: Int, val sumCents: Int, val minCents: Int?, val reached: Boolean)
    data class Plan(val assignments: Map<String, Assignment>, val totals: List<BuyerTotal>, val unassigned: List<String>) {
        val sumCents get() = assignments.values.sumOf { it.cents }
    }

    /** [offers]: book id → buyer → cents (only valid, current offers). [minimums]: buyer → minimum in cent. */
    fun plan(offers: Map<String, Map<String, Int>>, minimums: Map<String, Int>): Plan {
        val buyers = offers.values.flatMap { it.keys }.distinct().sorted()
        val chosen = if (buyers.size <= EXACT_BUYERS) exact(offers, buyers, minimums) else greedy(offers, buyers, minimums)
        val assignments = assign(offers, chosen)
        val totals = assignments.values.groupBy { it.buyer }.map { (buyer, list) ->
            val sum = list.sumOf { it.cents }; val min = minimums[buyer]
            BuyerTotal(buyer, list.size, sum, min, min == null || sum >= min)
        }.sortedByDescending { it.sumCents }
        return Plan(assignments, totals, offers.keys.filter { it !in assignments })
    }

    private fun assign(offers: Map<String, Map<String, Int>>, allowed: Set<String>): Map<String, Assignment> =
        offers.mapNotNull { (book, byBuyer) ->
            byBuyer.filterKeys { it in allowed }.maxWithOrNull(compareBy<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
                ?.let { book to Assignment(it.key, it.value) }
        }.toMap()

    private fun valid(assignments: Map<String, Assignment>, minimums: Map<String, Int>): Boolean =
        assignments.values.groupBy { it.buyer }.all { (buyer, list) -> list.sumOf { it.cents } >= (minimums[buyer] ?: 0) }

    private fun exact(offers: Map<String, Map<String, Int>>, buyers: List<String>, minimums: Map<String, Int>): Set<String> {
        var best = emptySet<String>(); var bestSum = -1
        for (mask in 0 until (1 shl buyers.size)) {
            val set = buyers.filterIndexed { i, _ -> mask and (1 shl i) != 0 }.toSet()
            val a = assign(offers, set)
            if (!valid(a, minimums)) continue
            val sum = a.values.sumOf { it.cents }
            if (sum > bestSum) { bestSum = sum; best = set }
        }
        return best
    }

    private fun greedy(offers: Map<String, Map<String, Int>>, buyers: List<String>, minimums: Map<String, Int>): Set<String> {
        val set = buyers.toMutableSet()
        while (true) {
            val a = assign(offers, set)
            val failing = a.values.groupBy { it.buyer }.filter { (b, l) -> l.sumOf { it.cents } < (minimums[b] ?: 0) }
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
