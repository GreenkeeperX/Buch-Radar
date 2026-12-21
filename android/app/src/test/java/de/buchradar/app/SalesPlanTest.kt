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

    @Test fun keepingBooksBeatsForcingAMinimum() {
        // Buchlando would need all three books to reach 20 €, which costs more at rebuy than it gains: the plan keeps
        // rebuy for a and b and does not force Buchlando; book c (only Buchlando) stays unsold.
        val offers = mapOf("a" to mapOf("rebuy" to 900, "buchlando" to 950), "b" to mapOf("rebuy" to 800, "buchlando" to 600),
            "c" to mapOf("buchlando" to 300))
        val plan = SalesPlan.plan(offers, mapOf("buchlando" to 2_000))
        assertEquals(1700, plan.sumCents)
        assertEquals(listOf("c"), plan.unassigned)
        assertTrue(plan.assignments.values.all { it.buyer == "rebuy" })
    }

    @Test fun shippingFeeInsteadOfHardMinimum() {
        // Studibuch pays 7 € in total (below its 10 € free label, fee 5,90 €): net 1,10 € beats Momox' 0 (minimum 10 €).
        val offers = mapOf("a" to mapOf("momox" to 300, "studibuch" to 400), "b" to mapOf("studibuch" to 300))
        val plan = SalesPlan.plan(offers, mapOf("momox" to 1_000), mapOf("studibuch" to (1_000 to 590)))
        assertTrue(plan.assignments.values.all { it.buyer == "studibuch" })
        assertEquals(110, plan.netCents)
        assertEquals(590, plan.totals.single().shippingCents)
    }

    @Test fun feeLargerThanPayoutMeansKeepingTheBooks() {
        val plan = SalesPlan.plan(mapOf("a" to mapOf("zoxs" to 300)), emptyMap(), mapOf("zoxs" to (5_000 to 495)))
        assertEquals(listOf("a"), plan.unassigned)
    }

    @Test fun medifantenNeedsFiveItemsForItsFreeLabel() {
        // 21.12.2026: "Paket lohnt sich" came for medifanten at 0,02 €; free label only from 5 items and 20 €.
        val four = (1..4).associate { "b$it" to mapOf("wzm-medifanten" to 600) }
        val tooFew = SalesPlan.plan(four, mapOf("wzm-medifanten" to 2_000))
        assertTrue(tooFew.assignments.isEmpty())
        val five = (1..5).associate { "b$it" to mapOf("wzm-medifanten" to 600) }
        val plan = SalesPlan.plan(five, mapOf("wzm-medifanten" to 2_000))
        assertEquals(5, plan.assignments.size); assertTrue(plan.totals.single().reached)
        assertEquals(2_000, SalesPlan.minimumOf("wzm-medifanten", emptyMap()))
    }
}
