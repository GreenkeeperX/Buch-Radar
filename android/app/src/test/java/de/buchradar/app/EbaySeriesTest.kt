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
