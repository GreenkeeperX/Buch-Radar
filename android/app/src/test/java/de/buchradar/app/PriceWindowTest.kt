package de.buchradar.app

import org.junit.Assert.assertEquals
import org.junit.Test

class PriceWindowTest {
    private fun p(at: Long, cents: Int) = PriceSteps.Point(at, cents)

    @Test fun lastValueBeforeTheWindowStartsIt() {
        val points = listOf(p(10, 100), p(20, 200), p(40, 300))
        assertEquals(listOf(p(30, 200), p(40, 300)), PriceWindow.from(points, 30))
    }

    @Test fun nothingBeforeTheWindowKeepsThePoints() {
        val points = listOf(p(40, 300), p(50, 0))
        assertEquals(points, PriceWindow.from(points, 30))
    }
}
