package de.buchradar.app

import de.buchradar.app.domain.SalesPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SalesPlanTest {
    @Test fun singleBestWhenAllMinimumsAreReached() {
        val offers = mapOf("a" to mapOf("momox" to 600, "x" to 700), "b" to mapOf("momox" to 800))
        val plan = SalesPlan.plan(offers, mapOf("momox" to 500))
        assertEquals("x", plan.assignments["a"]!!.buyer); assertEquals(1500, plan.sumCents)
    }

    @Test fun buyerBelowMinimumLosesItsBooksToTheNextBest() {
        // Buchlando pays more for a and b but only 9 € in total, below its 20 € minimum; Momox then reaches 10 €.
        val offers = mapOf("a" to mapOf("momox" to 400, "buchlando" to 500), "b" to mapOf("momox" to 300, "buchlando" to 400),
            "c" to mapOf("momox" to 300))
        val plan = SalesPlan.plan(offers, mapOf("momox" to 1_000, "buchlando" to 2_000))
        assertTrue(plan.assignments.values.all { it.buyer == "momox" }); assertEquals(1000, plan.sumCents)
        assertTrue(plan.totals.single().reached)
    }

    @Test fun nothingWhenNoMinimumCanBeReached() {
        val plan = SalesPlan.plan(mapOf("a" to mapOf("momox" to 300)), mapOf("momox" to 1_000))
        assertEquals(0, plan.sumCents); assertEquals(listOf("a"), plan.unassigned)
    }

    @Test fun buyersWithoutMinimumKeepSmallAmounts() {
        val plan = SalesPlan.plan(mapOf("a" to mapOf("momox" to 15, "resell" to 55)), mapOf("momox" to 1_000))
        assertEquals("resell", plan.assignments["a"]!!.buyer)
    }
}
