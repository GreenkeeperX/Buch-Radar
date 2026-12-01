package de.buchradar.app

import org.junit.Assert.assertEquals
import org.junit.Test

class SourceHealthTest {
    private val format: (Long) -> String = { "t$it" }

    @Test fun describesNeverQueriedSource() =
        assertEquals("noch keine Abfrage", SourceHealth.describe(SourceHealth.State(null, null, null), format))

    @Test fun describesFailureAfterEarlierSuccess() = assertEquals(
        "Letzter Versuch t20 · letzter Erfolg t10 · Fehler: zu viele Anfragen (HTTP 429)",
        SourceHealth.describe(SourceHealth.State(20, 10, SourceHealth.kindOfHttp(429)), format))

    @Test fun httpKinds() {
        assertEquals("Zugang abgelehnt (HTTP 403)", SourceHealth.kindOfHttp(403))
        assertEquals("Störung beim Anbieter (HTTP 503)", SourceHealth.kindOfHttp(503))
        assertEquals("keine Verbindung", SourceHealth.kind(java.net.UnknownHostException("x")))
    }
}
