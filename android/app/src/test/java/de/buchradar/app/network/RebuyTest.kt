package de.buchradar.app.network

import de.buchradar.app.domain.Elsewhere
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RebuyTest {
    private fun fixture(name: String) = javaClass.classLoader!!.getResource(name)!!.readText()

    @Test fun bulkAnswerPerIsbn() {
        val requested = listOf("9783551354013", "9783423214124", "9780140328721", "9783161484100")
        val offers = Rebuy.parse(fixture("rebuy-bulk-sample.json"), requested)!!
        assertEquals(Rebuy.Offer(Rebuy.Status.BUYS, 211), offers["9783551354013"])
        assertEquals(Rebuy.Offer(Rebuy.Status.BUYS, 55), offers["9783423214124"])
        assertEquals(Rebuy.Status.NOT_BUYING, offers["9780140328721"]!!.status)
        assertEquals(Rebuy.Status.UNKNOWN, offers["9783161484100"]!!.status)
    }

    @Test fun matchesIsbn10OnlyAnswersAndIgnoresUnrequested() {
        val body = """{"purchasable":[{"price":300,"accepted":true,"product":{"identifiers_isbn":["3551354014"]}},
            {"price":999,"accepted":true,"product":{"identifiers_ean":["9783423214124"]}}],"nonPurchasable":[]}"""
        assertEquals(mapOf("9783551354013" to Rebuy.Offer(Rebuy.Status.BUYS, 300)), Rebuy.parse(body, listOf("9783551354013")))
    }

    @Test fun notAcceptedOrStoppedIsNotBuying() {
        val body = """{"purchasable":[{"price":300,"accepted":false,"product":{"identifiers_ean":["9783551354013"]}}]}"""
        assertEquals(Rebuy.Status.NOT_BUYING, Rebuy.parse(body, listOf("9783551354013"))!!["9783551354013"]!!.status)
    }

    @Test fun blockPagesAreRecognised() {
        assertTrue(Rebuy.looksLikeBlockPage("text/html", "<html>Captcha</html>"))
        assertTrue(Rebuy.looksLikeBlockPage("application/json", "{\"captcha\":true}"))
        assertFalse(Rebuy.looksLikeBlockPage("application/json; charset=utf-8", fixture("rebuy-bulk-sample.json")))
        assertNull(Rebuy.parse("{\"error\":1}", listOf("9783551354013")))
    }

    @Test fun listHint() {
        val day = 24 * 3_600_000L
        val now = 10 * day
        val rebuy = listOf(Elsewhere.BuyBack("rebuy", 400, now - 1_000))
        assertEquals(Elsewhere.Note("Mehr bei ", "rebuy", sure = true), Elsewhere.note(250, now - 1_000, rebuy, false, now))
        assertNull(Elsewhere.note(350, now - 1_000, rebuy, false, now))
        // 0,15 € vs 0,55 €: 25 % rule met but under 0,50 € gap → no hint; 0,15 € vs 0,70 € → hint.
        assertNull(Elsewhere.note(15, now - 1_000, listOf(Elsewhere.BuyBack("Resell-Radar", 55, now - 1_000)), false, now))
        assertEquals("Mehr bei Resell-Radar", Elsewhere.note(15, now - 1_000, listOf(Elsewhere.BuyBack("Resell-Radar", 70, now - 1_000)), false, now)!!.text)
        assertNull(Elsewhere.note(400, now - 1_000, listOf(Elsewhere.BuyBack("x", 460, now - 1_000)), false, now))  // +0,60 € but only 15 %
        assertNull(Elsewhere.note(250, now - 2 * day, rebuy, false, now))
        assertEquals(Elsewhere.Note("Ankauf bei ", "rebuy", sure = true), Elsewhere.note(null, now - 1_000, rebuy, true, now))
        assertNull(Elsewhere.note(null, now, listOf(Elsewhere.BuyBack("rebuy", 400, now - 2 * day)), false, now))
        assertEquals(Elsewhere.Note("Anderswo verkäuflich", null, sure = false), Elsewhere.note(null, now, emptyList(), true, now))
        assertEquals("Anderswo evtl. mehr", Elsewhere.note(500, now, emptyList(), true, now)!!.text)
    }
}
