package de.buchradar.app

import de.buchradar.app.data.CheckHistory
import de.buchradar.app.domain.BestPrice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class HistoryCompactionTest {
    private fun row(at: Long, status: String, cents: Int?, confirmed: Long? = null) =
        CheckHistory(isbn = "9783551354013", checkedAt = at, status = status, priceCents = cents, confirmedAt = confirmed)

    /** The same checks stored one row per check (old) and as changes with confirmation (new). */
    private val everyCheck = listOf(row(1, "AVAILABLE", 300), row(2, "AVAILABLE", 300), row(3, "AVAILABLE", 300),
        row(4, "NOT_AVAILABLE", null), row(5, "AVAILABLE", 250), row(6, "AVAILABLE", 250))
    private val changes = listOf(row(1, "AVAILABLE", 300, 3), row(4, "NOT_AVAILABLE", null), row(5, "AVAILABLE", 250, 6))

    @Test fun bestPriceIsTheSameAfterCompaction() {
        for (current in listOf(null, 250, 300)) assertEquals(BestPrice.of(everyCheck, current), BestPrice.of(changes, current))
        assertEquals(3L, BestPrice.of(changes, 250)!!.bestAt)
    }

    @Test fun oneConfirmedRowStillCountsAsRepeatedOffer() {
        assertNotNull(BestPrice.of(listOf(row(1, "AVAILABLE", 300, 9)), 300))
        assertEquals(null, BestPrice.of(listOf(row(1, "AVAILABLE", 300)), 300))
    }

    @Test fun stepsFollowConfirmations() {
        val points = PriceSteps.momox(changes)
        assertEquals(listOf(1L to 300, 3L to 300, 4L to 0, 5L to 250, 6L to 250), points.map { it.at to it.cents })
    }

    @Test fun bestOtherBuyerOverTime() {
        val rows = listOf(
            CheckHistory(isbn = "x", checkedAt = 1, status = "BUYS", priceCents = 100, source = "rebuy"),
            CheckHistory(isbn = "x", checkedAt = 2, status = "BUYS", priceCents = 280, source = "studibuch"),
            CheckHistory(isbn = "x", checkedAt = 3, status = "NOT_BUYING", priceCents = null, source = "studibuch"))
        assertEquals(listOf(100, 280, 100), PriceSteps.bestOther(rows).map { it.cents })
    }
}
