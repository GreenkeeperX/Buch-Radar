package de.buchradar.app.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BuonoTest {
    private val isbn = "9783551354013"

    @Test fun searchAndVintedLikeTheCapturedAnswers() {
        val body = """{"results":[{"isbn":"$isbn","title":"T","offers":[{"retailer":"Label Emmaüs","price":3.46,"currency":"EUR","url":"u","eur":3.46,"condition":"used"},
            {"retailer":"Shop DE","price":6.99,"currency":"EUR","url":"u","eur":6.99,"condition":"new"}]},{"isbn":"9780140328721","offers":[{"retailer":"X","eur":1.0,"condition":"used"}]}]}"""
        val offers = Buono.search(body, isbn)
        assertEquals(listOf(346 to true, 699 to false), offers.map { it.cents to it.used })
        val vinted = Buono.vinted("""{"offer":{"retailer":"Vinted (P2P)","price":2.28,"currency":"EUR","eur":2.28,"url":"u","condition":"used"}}""")!!
        assertEquals(228, vinted.cents)
        val encoded = Buono.encode(offers + vinted)
        assertEquals("2|228|Label Emmaüs, Vinted", encoded)
        assertEquals("Bei BUONO 2 gebrauchte Angebote ab 2,28\u00A0€ (Label Emmaüs, Vinted) (Angebotspreise).", Buono.detail(encoded))
        assertNull(Buono.vinted("{}"))
        assertEquals(emptyList<Buono.Offer>(), Buono.search("""{"results":[]}""", isbn))
    }
}
