package de.buchradar.app.network

import org.junit.Assert.assertEquals
import org.junit.Test

class BuonoTest {
    private val isbn = "9783551354013"
    private val page = javaClass.classLoader!!.getResource("buono-book-sample.html")!!.readText()

    @Test fun bookPageOffersLikeTheCapturedPage() {
        val offers = Buono.page(page, isbn)
        assertEquals(listOf(346 to true, 859 to true, 1130 to false), offers.map { it.cents to it.used })
        val encoded = Buono.encode(offers)
        assertEquals("2|346|Label Emmaüs, medimops DE", encoded)
        assertEquals("Bei BUONO 2 gebrauchte Angebote ab 3,46 € (Label Emmaüs, medimops DE) (Angebotspreise).", Buono.detail(encoded))
    }

    @Test fun otherBookOrEmptyPageGivesNoOffers() {
        assertEquals(emptyList<Buono.Offer>(), Buono.page(page, "9780140328721"))
        assertEquals(emptyList<Buono.Offer>(), Buono.page("", isbn))
        assertEquals("Bei BUONO derzeit keine gebrauchten Angebote.", Buono.detail(Buono.encode(emptyList())))
    }

    @Test fun formerSearchAnswerStillReadable() {
        val body = """{"results":[{"isbn":"$isbn","offers":[{"retailer":"Shop A","price":3.46,"currency":"EUR","eur":3.46,"condition":"used"},
            {"retailer":"Shop B","price":6.99,"currency":"EUR","eur":6.99,"condition":"new"}]},{"isbn":"9780140328721","offers":[{"retailer":"X","eur":1.0,"condition":"used"}]}]}"""
        assertEquals(listOf(346 to true, 699 to false), Buono.search(body, isbn).map { it.cents to it.used })
        val vinted = Buono.vinted("""{"offer":{"retailer":"Vinted (P2P)","price":2.28,"currency":"EUR","eur":2.28,"url":"u","condition":"used"}}""")!!
        assertEquals(228 to true, vinted.cents to vinted.used)
        assertEquals(null, Buono.vinted("{}"))
    }

    @Test fun searchIsTriedOnlyAfterADayOfFailuresAndOncePerDay() {
        val day = Buono.FALLBACK_AFTER
        assertEquals(false, Buono.fallbackDue(null, 0, 10 * day))           // book page works
        assertEquals(false, Buono.fallbackDue(10 * day - 1, 0, 10 * day))   // failing for a moment only
        assertEquals(true, Buono.fallbackDue(9 * day, 0, 10 * day))         // failing for a day
        assertEquals(false, Buono.fallbackDue(5 * day, 10 * day - 60_000, 10 * day)) // tried a minute ago
    }

    @Test fun vintedIsTestedWeeklyAndAskedWhileOpen() {
        val week = Buono.VINTED_TEST_EVERY
        assertEquals(true, Buono.vintedDue(false, 0, 10 * week))
        assertEquals(false, Buono.vintedDue(false, 10 * week - 1_000, 10 * week))
        assertEquals(true, Buono.vintedDue(true, 10 * week - 1_000, 10 * week))
    }
}
