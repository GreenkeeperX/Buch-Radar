package de.buchradar.app

import de.buchradar.app.data.CheckHistory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EbaySeriesTest {
    @Test fun ebayIsADashedMarketplaceLine() {
        val rows = listOf(
            CheckHistory(isbn = "9783125171541", checkedAt = 1_000, status = "OFFERS", priceCents = 900, offers = 6, source = CheckHistory.SOURCE_EBAY),
            CheckHistory(isbn = "9783125171541", checkedAt = 2_000, status = "NO_OFFERS", priceCents = null, offers = 0, source = CheckHistory.SOURCE_EBAY))
        val ebay = priceSeries(emptyList(), rows).single { it.id == "ebay" }
        assertEquals("eBay", ebay.label)
        assertTrue(ebay.dashed)
        assertEquals(listOf(900, 0), ebay.points.map { it.cents })
    }
}

class BuyerSeriesMergeTest {
    @Test fun directAndComparisonValuesOfOneBuyerAreOneSeries() {
        val day = 86_400_000L
        val rows = listOf(
            CheckHistory(isbn = "9783125171541", checkedAt = 10 * day, status = "BUYS", priceCents = 200, source = "rebuy", buyer = "rebuy"),
            CheckHistory(isbn = "9783125171541", checkedAt = 10 * day + 3_600_000, status = "BUYS", priceCents = 150, source = "wzm-rebuy", buyer = "rebuy"),
            CheckHistory(isbn = "9783125171541", checkedAt = 20 * day, status = "BUYS", priceCents = 180, source = "wzm-rebuy", buyer = "rebuy"),
            CheckHistory(isbn = "9783125171541", checkedAt = 20 * day, status = "BUYS", priceCents = 90, source = "wzm-zoxs", buyer = "ZOXS"))
        val series = priceSeries(emptyList(), rows).drop(1)
        assertEquals(listOf("rebuy", "wzm-zoxs"), series.map { it.id }.sorted())
        // The comparison value an hour after the direct one is dropped; the later one fills the gap.
        assertEquals(listOf(200, 180), series.single { it.id == "rebuy" }.points.map { it.cents })
    }
}
