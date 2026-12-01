package de.buchradar.app

import de.buchradar.app.domain.OfferCheck
import de.buchradar.app.domain.OfferCheck.Offer
import de.buchradar.app.domain.OfferCheck.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OfferCheckTest {
    @Test fun farAboveOthersOrAboveMarketIsUnusual() {
        assertTrue(OfferCheck.unusual(2_000, listOf(300, 250)))
        assertFalse(OfferCheck.unusual(800, listOf(300)))     // 2.7× only
        assertTrue(OfferCheck.unusual(700, listOf(150)))      // 4.7× and 5,50 € apart
        assertFalse(OfferCheck.unusual(400, listOf(100)))     // 4× but 3 € apart
        // A marketplace asking price never makes a buyer unusual: it cannot be ignored and is the least certain data.
        assertFalse(OfferCheck.unusual(1_200, listOf(1_000)))
        assertFalse(OfferCheck.unusual(500, emptyList()))
    }

    @Test fun ignoredAndConfirmed() {
        val offers = listOf(Offer("momox", 300), Offer("rebuy", 2_000), Offer("studibuch", 280))
        assertEquals(Status.UNUSUAL, OfferCheck.statuses(offers, emptySet(), emptyMap())["rebuy"])
        assertEquals(Status.OK, OfferCheck.statuses(offers, emptySet(), mapOf("rebuy" to 2_000))["rebuy"])
        assertEquals(Status.UNUSUAL, OfferCheck.statuses(offers, emptySet(), mapOf("rebuy" to 1_900))["rebuy"])
        assertEquals(Status.IGNORED, OfferCheck.statuses(offers, setOf("studibuch"), emptyMap())["studibuch"])
        assertEquals(Status.OK, OfferCheck.statuses(offers, emptySet(), emptyMap())["momox"])
    }
}
