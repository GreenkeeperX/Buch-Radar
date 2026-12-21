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
        assertEquals(OfferRating.Level.OKAY, OfferRating.rate(150, 281))
        assertEquals(OfferRating.Level.LOW, OfferRating.rate(100, 281))
        assertEquals(OfferRating.Level.NONE, OfferRating.rate(null, 281))
        assertEquals(OfferRating.Level.NONE, OfferRating.rate(0, 281))
        assertEquals(OfferRating.Level.GOOD, OfferRating.rate(50, null))
    }

    @Test fun equalResultsInARowBecomeOneLine() {
        val rows = listOf(HistoryGroups.Span("AVAILABLE", 120, 40, 50), HistoryGroups.Span("AVAILABLE", 120, 30, 30),
            HistoryGroups.Span("NOT_AVAILABLE", null, 20, 20), HistoryGroups.Span("AVAILABLE", 120, 10, 10))
        val groups = HistoryGroups.of(rows)
        assertEquals(3, groups.size)
        assertEquals(30L to 50L, groups[0].firstAt to groups[0].lastAt)
        assertTrue(groups[2].single)
    }

    @Test fun errorsWithDifferentTextsStayApart() {
        assertEquals(2, HistoryGroups.of(listOf(HistoryGroups.Span("ERROR", null, 2, 2, "Timeout"), HistoryGroups.Span("ERROR", null, 1, 1, "HTTP 503"))).size)
        assertEquals(1, HistoryGroups.of(listOf(HistoryGroups.Span("ERROR", null, 2, 2, "Timeout"), HistoryGroups.Span("ERROR", null, 1, 1, "Timeout"))).size)
    }

    @Test fun problemLines() {
        assertTrue(SourceHealth.isProblem("01.12.2026 04:20:00  rebuy: zu viele Anfragen (HTTP 429); Pause"))
        assertTrue(SourceHealth.isProblem("Momox-Prüfung pausiert: x"))
        assertFalse(SourceHealth.isProblem("01.12.2026 04:20:00  Studibuch: 16 Bücher abgefragt"))
        // A first failure ends the run without a pause; its error kind alone must mark it.
        listOf("studibuch: Zeitüberschreitung", "rebuy: keine Verbindung", "buchmaxe: Verbindung abgebrochen", "buchlando: Störung beim Anbieter (HTTP 503)",
            "werzahltmehr: Lauf abgebrochen (x)", "BUONO: Buchseite gestört, Ausweich-Suche ebenfalls nicht verfügbar", "Foto-Auswertung: zu wenig Speicher",
            "Kamerastart: CameraAccessException", "booklooker-Suche: Antwort ohne Trefferliste (x), als keine Treffer gewertet", "Zugang eBay App ID: Test abgelehnt",
            "Zugang Momox-Token: Test Antwort unklar", "Werzahltmehr: 3 von 5 Büchern mit Antwort", "rebuy: Format geändert (x)")
            .forEach { assertTrue(it, SourceHealth.isProblem("21.12.2026 17:00:00  $it")) }
        listOf("Werzahltmehr: 5 von 5 Büchern mit Antwort", "Momox: Handy ohne Internet, Prüfung wartet auf Verbindung",
            "studibuch: Handy ohne Internet (Verbindung abgebrochen), zählt nicht als Störung", "Zugang eBay App ID: Test funktioniert",
            "BUONO: Vinted-Abfrage antwortet wieder", "Momox: 25 Bücher geprüft (10 Ankauf, 15 kein Ankauf)")
            .forEach { assertFalse(it, SourceHealth.isProblem("21.12.2026 17:00:00  $it")) }
    }
}
