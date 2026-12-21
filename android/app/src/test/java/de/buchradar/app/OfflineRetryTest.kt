package de.buchradar.app

import de.buchradar.app.network.MomoxCheckException
import de.buchradar.app.network.waitsForNetwork
import org.junit.Assert.*
import org.junit.Test
import java.net.UnknownHostException

class OfflineRetryTest {
    private val dns = MomoxCheckException("DNS: Momox-Server nicht erreichbar", UnknownHostException("api"))

    @Test fun networkFailureWithoutInternetWaits() { assertTrue(waitsForNetwork(dns, phoneOnline = false)) }
    @Test fun networkFailureWithInternetCountsAsFailure() { assertFalse(waitsForNetwork(dns, phoneOnline = true)) }
    @Test fun answerFromMomoxNeverWaits() {
        val http = MomoxCheckException("Störung bei Momox (HTTP 503)", null, retryable = true)
        val unreadable = MomoxCheckException("Momox-Antwort nicht lesbar", com.squareup.moshi.JsonEncodingException("x"), retryable = false, unknownFormat = true)
        assertFalse(waitsForNetwork(http, phoneOnline = false))
        assertFalse(waitsForNetwork(unreadable, phoneOnline = false))
        assertFalse(waitsForNetwork(null, phoneOnline = false))
    }

    private fun line(time: String, message: String) = "20.12.2026 $time  $message"

    @Test fun repeatedMessagesAreCounted() {
        var log = listOf(line("16:45:47", "Momox: AVAILABLE"))
        repeat(3) { log = AppLog.append(log, line("16:46:0$it", "Momox: Handy ohne Internet")) }
        assertEquals(listOf(line("16:45:47", "Momox: AVAILABLE"), line("16:46:02", "Momox: Handy ohne Internet (3×)")), log)
    }

    @Test fun differentMessagesStaySeparate() {
        val log = AppLog.append(AppLog.append(emptyList(), line("16:00:00", "a")), line("16:00:01", "b"))
        assertEquals(2, log.size)
    }

    @Test fun logKeepsItsLimit() {
        var log = emptyList<String>()
        repeat(400) { log = AppLog.append(log, line("16:00:00", "Buch $it")) }
        assertEquals(300, log.size)
        assertEquals(line("16:00:00", "Buch 399"), log.last())
    }
}

class MomoxSummaryTest {
    @Test fun summaryCountsStatuses() {
        assertEquals("Momox: 25 Bücher geprüft (10 Ankauf, 13 kein Ankauf, 2 Fehler)",
            MomoxCheckCoordinator.summary(mapOf("AVAILABLE" to 10, "NOT_AVAILABLE" to 13, "ERROR" to 2)))
        assertEquals("Momox: 1 Buch geprüft (1 unbekannt)", MomoxCheckCoordinator.summary(mapOf("UNKNOWN" to 1)))
        assertNull(MomoxCheckCoordinator.summary(emptyMap()))
    }
}
