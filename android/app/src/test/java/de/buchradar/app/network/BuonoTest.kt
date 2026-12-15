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
}
