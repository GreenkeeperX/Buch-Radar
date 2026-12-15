package de.buchradar.app

import de.buchradar.app.domain.SourceBackoff
import de.buchradar.app.domain.SourceBackoff.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceBackoffTest {
    private val day = 86_400_000L
    private val hour = 3_600_000L

    @Test fun accessStepsGrowToThirtyDaysAndNeverStop() {
        var s = SourceBackoff.State()
        val pauses = (1..7).map { s = SourceBackoff.failure(s, Kind.ACCESS, 0, random = 0.5); s.pausedUntil / day }
        assertEquals(listOf(1L, 3L, 7L, 14L, 30L, 30L, 30L), pauses)
    }

    @Test fun spreadStaysWithinTwentyPercent() {
        val low = SourceBackoff.failure(SourceBackoff.State(), Kind.ACCESS, 0, random = 0.0).pausedUntil
        val high = SourceBackoff.failure(SourceBackoff.State(), Kind.ACCESS, 0, random = 1.0).pausedUntil
        assertEquals((0.8 * day).toLong(), low); assertEquals((1.2 * day).toLong(), high)
    }

    @Test fun rateLimitIsHoursOrRetryAfter() {
        val first = SourceBackoff.failure(SourceBackoff.State(), Kind.RATE_LIMIT, 0)
        assertEquals(6 * hour, first.pausedUntil)
        assertEquals(24 * hour, SourceBackoff.failure(first, Kind.RATE_LIMIT, 0).pausedUntil)
        assertEquals(120_000L, SourceBackoff.failure(SourceBackoff.State(), Kind.RATE_LIMIT, 0, retryAfterSeconds = 120).pausedUntil)
    }

    @Test fun shorterPauseNeverReplacesALongerOne() {
        val long = SourceBackoff.failure(SourceBackoff.State(), Kind.RATE_LIMIT, 0, retryAfterSeconds = 86_400)
        val after = SourceBackoff.failure(long, Kind.RATE_LIMIT, 1_000, retryAfterSeconds = 60)
        assertEquals(long.pausedUntil, after.pausedUntil)
        val format = SourceBackoff.failure(SourceBackoff.State(), Kind.FORMAT, 0)
        assertEquals(Kind.FORMAT, SourceBackoff.failure(format, Kind.TRANSIENT, 1_000).kind)
    }

    @Test fun timeoutDoesNotLiftAPauseSetMeanwhile() {
        val paused = SourceBackoff.failure(SourceBackoff.State(), Kind.RATE_LIMIT, 1_000)
        assertEquals(paused.pausedUntil, SourceBackoff.failure(paused, Kind.TRANSIENT, 2_000).pausedUntil)
    }

    @Test fun transientOnlyPausesAfterThreeInARow() {
        var s = SourceBackoff.failure(SourceBackoff.State(), Kind.TRANSIENT, 0)
        assertEquals(0L, s.pausedUntil)
        s = SourceBackoff.failure(s, Kind.TRANSIENT, 0)
        assertEquals(0L, s.pausedUntil)
        s = SourceBackoff.failure(s, Kind.TRANSIENT, 0, random = 0.5)
        assertEquals(day, s.pausedUntil)
    }

    @Test fun formatChangeRetriesWeeklyAndSuccessResets() {
        assertEquals(7 * day, SourceBackoff.failure(SourceBackoff.State(), Kind.FORMAT, 0).pausedUntil)
        assertEquals(SourceBackoff.State(), SourceBackoff.success())
        val s = SourceBackoff.State(5, 2, 1, 1, Kind.ACCESS)
        assertEquals(s, SourceBackoff.decode(SourceBackoff.encode(s)))
        assertTrue(SourceBackoff.decode("kaputt").pausedUntil == 0L)
    }
}
