package de.buchradar.app.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BooklookerTest {
    private fun fixture(name: String) = javaClass.classLoader!!.getResource(name)!!.readText()

    @Test fun priceOverviewFromOfficialExample() {
        val answer = Booklooker.parseOverview(fixture("booklooker-price-overview.json"))
        assertNull(answer.failure)
        // The new copy (15 €) is not a used offer; the cheapest used one costs 1 €.
        assertEquals(Booklooker.Overview(total = 4, usedCount = 3, usedMinCents = 100), answer.value)
    }

    @Test fun documentedFailures() {
        assertEquals(Booklooker.Failure.TOKEN, Booklooker.parseOverview("""{"status":"NOK","returnValue":"TOKEN_EXPIRED"}""").failure)
        assertEquals(Booklooker.Failure.QUOTA, Booklooker.parseOverview("""{"status":"NOK","returnValue":"QUOTA_EXCEEDED"}""").failure)
        assertEquals(Booklooker.Failure.BLOCKED, Booklooker.parseSearch("""{"status":"NOK","returnValue":"TEMPORARILY_BLOCKED"}""").failure)
        assertEquals(Booklooker.Failure.INVALID, Booklooker.parseOverview("""{"status":"NOK","returnValue":"INVALID_PARAMETERS","errors":["isbn"]}""").failure)
        assertEquals(Booklooker.Failure.UNREADABLE, Booklooker.parseOverview("<html>").failure)
        assertEquals("t0k", Booklooker.parseToken("""{"status":"OK","returnValue":"t0k"}""").value)
        assertEquals(Booklooker.Failure.TOKEN, Booklooker.parseToken("""{"status":"NOK","returnValue":"AUTHENTICATION_FAILED"}""").failure)
    }

    @Test fun searchHitsAreReadTolerantly() {
        val body = """{"status":"OK","returnValue":[
            {"Title":"Der Steppenwolf","Author":"Hesse, Hermann","Price":"4.50"},
            {"title":"Steppenwolf. Roman","author":"Hermann Hesse","price":3},
            {"Title":"Ohne Preis","Author":"Hesse"}]}"""
        val hits = Booklooker.parseSearch(body).value!!
        assertEquals(listOf(450, 300), hits.map { it.priceCents })
        assertEquals(emptyList<Booklooker.Hit>(), Booklooker.parseSearch("""{"status":"OK","returnValue":""}""").value)
        // A text instead of a list is "no hits" with its shape noted, never a stop of the source.
        val text = Booklooker.parseSearch("""{"status":"OK","returnValue":"NO_RESULTS"}""")
        assertNull(text.failure); assertEquals(emptyList<Booklooker.Hit>(), text.value); assertEquals("Text: NO_RESULTS", text.code)
        // Real shape: the hit list as JSON inside the returnValue text.
        assertEquals(listOf(1290), Booklooker.parseSearch("""{"status":"OK","returnValue":"{\"Book\":[{\"Author\":\"Hesse, Hermann\",\"Title\":\"Steppenwolf\",\"Price\":\"12.90\"}]}"}""").value!!.map { it.priceCents })
        assertEquals(listOf(450), Booklooker.parseSearch("{\"status\":\"OK\",\"returnValue\":\"[{\\\"title\\\":\\\"A\\\",\\\"price\\\":4.5}]\"}").value!!.map { it.priceCents })
    }

    @Test fun similarNeedsTitleWordsAndAuthorSurname() {
        val hits = listOf(
            Booklooker.Hit("Der Steppenwolf", "Hesse, Hermann", 450),
            Booklooker.Hit("Steppenwolf. Roman", "Hermann Hesse", 300),
            Booklooker.Hit("Steppenwolf und Siddhartha", "Unbekannt", 100),
            Booklooker.Hit("Narziß und Goldmund", "Hermann Hesse", 200))
        assertEquals(listOf(450, 300), Booklooker.similar("Steppenwolf", "Hermann Hesse", hits).map { it.priceCents })
        assertEquals(listOf(450, 300), Booklooker.similar("Steppenwolf", "Hesse, Hermann", hits).map { it.priceCents })
        assertEquals(emptyList<Booklooker.Hit>(), Booklooker.similar("Steppenwolf", null, hits))
        assertTrue(Booklooker.similarDetail(Booklooker.similar("Steppenwolf", "Hesse", hits))!!.contains("Ausgabe nicht sicher gleich"))
        assertEquals("Bei booklooker 2 ähnliche Angebote 3,00\u00A0€ bis 4,50\u00A0€ (Angebotspreise; Ausgabe nicht sicher gleich).",
            Booklooker.similarDetail(Booklooker.similar("Steppenwolf", "Hesse", hits)))
        assertEquals("book:abc", Booklooker.bookKey("abc"))
        assertNull(Booklooker.similarDetail(emptyList()))
    }

    @Test fun clearlyAboveOnlyWithEnoughOffersAndGap() {
        val many = Booklooker.Overview(8, 8, 1_200)
        assertTrue(Booklooker.clearlyAbove(many, 500))
        assertFalse(Booklooker.clearlyAbove(many, 800))
        assertTrue(Booklooker.clearlyAbove(many, null))
        assertFalse(Booklooker.clearlyAbove(Booklooker.Overview(4, 4, 5_000), null))
        assertFalse(Booklooker.clearlyAbove(8 * 86_400_000L, 8, 1_200, null, now = 12 * 86_400_000L))
        assertTrue(Booklooker.clearlyAbove(11 * 86_400_000L, 8, 1_200, null, now = 12 * 86_400_000L))
    }

    @Test fun detailTexts() {
        assertEquals("Bei booklooker derzeit keine gebrauchten Angebote.", Booklooker.detail(Booklooker.Overview(1, 0, null)))
        assertEquals("Bei booklooker 3 Angebote gebraucht ab 1,00\u00A0€ (Angebotspreise ohne Versand).", Booklooker.detail(Booklooker.Overview(4, 3, 100)))
    }

    @Test fun dueOncePerDayForUnsoldBooksWithIsbn() {
        val day = 86_400_000L
        val books = listOf("A" to null, "B" to null, "" to null, "C" to 5L, "A" to null)
        assertEquals(listOf("A", "B"), Booklooker.due(books, mapOf("B" to 0L), now = day))
        assertEquals(listOf("A"), Booklooker.due(books, mapOf("B" to 1L), now = day))
    }

    @Test fun limiterKeepsGapAndWindow() {
        val limiter = CallLimiter(maxCalls = 3, windowMillis = 600_000, gapMillis = 3_000)
        assertEquals(0L, limiter.waitMillis(0)); limiter.record(0)
        assertEquals(3_000L, limiter.waitMillis(0))
        limiter.record(3_000); limiter.record(6_000)
        assertEquals(594_000L, limiter.waitMillis(6_000))
        assertEquals(0L, limiter.waitMillis(600_000))
    }
}
