package de.buchradar.app.network

import de.buchradar.app.domain.Staleness
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KleinanzeigenTest {
    private fun fixture(name: String) = javaClass.classLoader!!.getResource(name)!!.readText()
    private val now = java.text.SimpleDateFormat("dd.MM.yyyy HH:mm", java.util.Locale.GERMANY).parse("01.12.2026 12:00")!!.time

    @Test fun readsAdsWithoutPersonalData() {
        val ads = Kleinanzeigen.parse(fixture("kleinanzeigen-search-sample.html"), now)
        assertEquals(4, ads.size)
        assertEquals(listOf(500, 100, 3000, 800), ads.map { it.cents })
        assertTrue(ads[0].vb); assertFalse(ads[3].vb)
        assertTrue(ads.all { it.idHash.length == 16 })
    }

    @Test fun filtersWantedLotsAndOtherTitles() {
        val ads = Kleinanzeigen.parse(fixture("kleinanzeigen-search-sample.html"), now)
        val ok = Kleinanzeigen.usable(ads, "Harry Potter und der Stein der Weisen", "Rowling")
        assertEquals(listOf(500, 800), ok.map { it.cents })
        val summary = Kleinanzeigen.summarize(ok, now)!!
        assertEquals(2, summary.count); assertEquals(500, summary.minCents); assertEquals(1, summary.vbCount)
        assertEquals(1, summary.oldCount)   // 03.09.2026 is more than 60 days back
        assertEquals(summary, Kleinanzeigen.Summary.decode(summary.encode()))
        assertTrue(Kleinanzeigen.detail(summary).contains("2 Anzeigen, ab 5,00"))
    }

    @Test fun hintOnlyWithEnoughAdsClearlyAbove() {
        assertTrue(Kleinanzeigen.clearlyAbove(Kleinanzeigen.Summary(5, 600, 800, 1200, 2, 0), 200))
        assertFalse(Kleinanzeigen.clearlyAbove(Kleinanzeigen.Summary(2, 600, 800, 1200, 0, 0), null))
        assertFalse(Kleinanzeigen.clearlyAbove(Kleinanzeigen.Summary(5, 300, 400, 900, 0, 0), 200))
    }

    @Test fun stalenessTwiceTheIntervalAtLeastThreeDays() {
        val day = 86_400_000L
        assertEquals(3 * day, Staleness.limitMillis(day))
        assertEquals(14 * day, Staleness.limitMillis(7 * day))
        assertFalse(Staleness.stale(10 * day, 12 * day, day))
        assertTrue(Staleness.stale(10 * day, 14 * day, day))
    }
}
