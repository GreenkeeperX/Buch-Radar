package de.buchradar.app

import de.buchradar.app.data.BookEntity
import de.buchradar.app.data.CheckRun
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MomoxNotificationRulesTest {
    private val now = 1_800_000_000_000L
    private fun book(isbn: String, cents: Int) = BookEntity(isbn = isbn, title = "T", momoxStatus = "AVAILABLE", currentPriceCents = cents, lastCheckedAt = now - 60_000)
    private val books = listOf(book("9780140328721", 350), book("9783125171541", 900))
    private val on = MomoxNotificationRules.Settings(enabled = true, permitted = true, thresholdOn = false, thresholdCents = 1_000, everyResult = false, lastSignature = null)
    private val run = CheckRun(total = 2, completed = 2, finishedAt = now, notify = true)

    @Test fun reportsAFinishedAutomaticRun() {
        val notice = MomoxNotificationRules.decide(run, books, on, now)!!
        assertEquals("Bücher-Radar: Ankaufsergebnis", notice.title)
        assertTrue(notice.text, notice.text.startsWith("2 ankaufbar · 12,50"))
    }
    @Test fun manualRunsAreSilent() = assertNull(MomoxNotificationRules.decide(run.copy(notify = false), books, on, now))
    @Test fun offOrNotPermittedIsSilent() {
        assertNull(MomoxNotificationRules.decide(run, books, on.copy(enabled = false), now))
        assertNull(MomoxNotificationRules.decide(run, books, on.copy(permitted = false), now))
    }
    @Test fun thresholdHoldsBackSmallValues() {
        assertNull(MomoxNotificationRules.decide(run, books, on.copy(thresholdOn = true, thresholdCents = 2_000), now))
        assertNotNull(MomoxNotificationRules.decide(run, books, on.copy(thresholdOn = true, thresholdCents = 1_000), now))
    }
    @Test fun errorsAndPausesAlwaysReport() {
        val paused = MomoxNotificationRules.decide(run.copy(pausedReason = "Momox nicht erreichbar"), books, on.copy(thresholdOn = true, thresholdCents = 99_999), now)!!
        assertEquals("Prüfung braucht Aufmerksamkeit", paused.title)
        assertEquals("Momox nicht erreichbar", paused.text)
        assertTrue(MomoxNotificationRules.decide(run.copy(failed = 1), books, on, now)!!.error)
    }
    @Test fun sameResultOnlyOnceUnlessEveryResult() {
        val first = MomoxNotificationRules.decide(run, books, on, now)!!
        assertNull(MomoxNotificationRules.decide(run, books, on.copy(lastSignature = first.signature), now))
        assertNotNull(MomoxNotificationRules.decide(run, books, on.copy(lastSignature = first.signature, everyResult = true), now))
        assertNotNull(MomoxNotificationRules.decide(run, books + book("9783596905352", 120), on.copy(lastSignature = first.signature), now))
    }
    @Test fun staleOrFailedOffersDoNotCount() {
        val stale = listOf(book("9780140328721", 350).copy(lastCheckedAt = now - 2 * 86_400_000L), book("9783125171541", 900).copy(lastAttemptStatus = "ERROR"))
        assertTrue(MomoxNotificationRules.decide(run, stale, on, now)!!.text.startsWith("0 ankaufbar"))
    }
}
