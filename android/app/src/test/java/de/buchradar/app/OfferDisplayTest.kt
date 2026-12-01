package de.buchradar.app

import de.buchradar.app.domain.HistoryGroups
import de.buchradar.app.domain.OfferRating
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OfferDisplayTest {
    @Test fun trafficLight() {
        assertEquals(OfferRating.Level.GOOD, OfferRating.rate(281, 281))
        assertEquals(OfferRating.Level.GOOD, OfferRating.rate(255, 281))
        assertEquals(OfferRating.Level.OKAY, OfferRating.rate(100, 281))
        assertEquals(OfferRating.Level.NONE, OfferRating.rate(null, 281))
        assertEquals(OfferRating.Level.NONE, OfferRating.rate(0, 281))
        assertEquals(OfferRating.Level.GOOD, OfferRating.rate(50, null))
    }

    @Test fun equalResultsInARowBecomeOneLine() {
        val checks = listOf(Triple("AVAILABLE", 120, 50L), Triple("AVAILABLE", 120, 40L), Triple("AVAILABLE", 120, 30L),
            Triple("NOT_AVAILABLE", null, 20L), Triple("AVAILABLE", 120, 10L))
        val groups = HistoryGroups.of(checks)
        assertEquals(listOf(3, 1, 1), groups.map { it.count })
        assertEquals(30L to 50L, groups[0].firstAt to groups[0].lastAt)
    }

    @Test fun errorsWithDifferentTextsStayApart() {
        val checks = listOf(Triple("ERROR", null, 2L), Triple("ERROR", null, 1L))
        assertEquals(2, HistoryGroups.of(checks, listOf("Timeout", "HTTP 503")).size)
        assertEquals(1, HistoryGroups.of(checks, listOf("Timeout", "Timeout")).size)
    }

    @Test fun problemLines() {
        assertTrue(SourceHealth.isProblem("01.12.2026 04:20:00  rebuy: zu viele Anfragen (HTTP 429); Pause"))
        assertTrue(SourceHealth.isProblem("Momox-Prüfung pausiert: x"))
        assertFalse(SourceHealth.isProblem("01.12.2026 04:20:00  Studibuch: 16 Bücher abgefragt"))
    }
}
