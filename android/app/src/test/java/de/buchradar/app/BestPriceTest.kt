package de.buchradar.app

import de.buchradar.app.data.CheckHistory
import de.buchradar.app.domain.BestPrice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BestPriceTest {
    private fun check(at: Long, cents: Int?, status: String = "AVAILABLE") = CheckHistory(isbn = "9780140328721", checkedAt = at, status = status, priceCents = cents)

    @Test fun onlyOneOfferIsNoMarker() = assertNull(BestPrice.of(listOf(check(1, 300)), 300))

    @Test fun currentOfferAtBest() {
        val best = BestPrice.of(listOf(check(1, 250), check(2, 320), check(3, 318)), 318)!!
        assertTrue(best.atBest) // within 2 %
        assertEquals(320, best.bestCents)
        assertEquals(3, best.bestAt) // last time at (or within 2 % of) the best
    }

    @Test fun belowBestNamesGapAndDate() {
        val best = BestPrice.of(listOf(check(10, 500), check(20, 300)), 300)!!
        assertFalse(best.atBest)
        assertEquals(200, best.belowCents)
        assertEquals(10, best.bestAt)
    }

    @Test fun failedOrEmptyChecksNeverCount() {
        val best = BestPrice.of(listOf(check(1, 300), check(2, 900, "ERROR"), check(3, null, "NOT_AVAILABLE"), check(4, 280)), 280)!!
        assertEquals(300, best.bestCents)
    }

    @Test fun noCurrentOfferIsBelowBest() {
        val best = BestPrice.of(listOf(check(1, 300), check(2, 280)), null)!!
        assertFalse(best.atBest)
        assertEquals(300, best.belowCents)
    }
}
