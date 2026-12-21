package de.buchradar.app

import de.buchradar.app.MomoxNotificationRules.Settings
import de.buchradar.app.MomoxNotificationRules.State
import de.buchradar.app.data.BookEntity
import de.buchradar.app.data.CheckRun
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MomoxNotificationRulesTest {
    private val now = 1_800_000_000_000L
    private fun book(isbn: String, cents: Int) = BookEntity(isbn = isbn, title = "T", momoxStatus = "AVAILABLE", currentPriceCents = cents, lastCheckedAt = now - 60_000)
    private val a = book("9780140328721", 350)
    private val b = book("9783125171541", 900)
    private val c = book("9783596905352", 600)
    private val on = Settings(enabled = true, permitted = true, thresholdOn = false, thresholdCents = 1_000)
    private val run = CheckRun(total = 2, completed = 2, finishedAt = now, notify = true)
    private fun decide(books: List<BookEntity>, state: State = State(), settings: Settings = on, checkRun: CheckRun? = run) =
        MomoxNotificationRules.decide(checkRun, books, settings, state, now)

    @Test fun newlyAcceptedBooksReport() {
        val notice = decide(listOf(a, b)).notice!!
        assertEquals("Bücher-Radar: Momox kauft an", notice.title)
        assertEquals("2 Bücher neu ankaufbar. Momox kauft jetzt 2 Bücher für zusammen 12,50 € an.", notice.text.replace(' ', ' '))
    }
    @Test fun oneNewBookIsSingular() {
        val notice = decide(listOf(a, b), State(knownIsbns = setOf(a.isbn))).notice!!
        assertTrue(notice.text, notice.text.startsWith("1 Buch neu ankaufbar."))
    }
    @Test fun priceChangeAloneIsSilent() =
        assertNull(decide(listOf(a.copy(currentPriceCents = 500), b), State(knownIsbns = setOf(a.isbn, b.isbn), aboveThreshold = true)).notice)
    @Test fun droppedBookIsSilentAndCountsAgainWhenBack() {
        val dropped = decide(listOf(a), State(knownIsbns = setOf(a.isbn, b.isbn)))
        assertNull(dropped.notice)
        assertEquals(setOf(a.isbn), dropped.state.knownIsbns)
        assertNotNull(decide(listOf(a, b), dropped.state).notice)
    }
    @Test fun thresholdReachedFirstTimeReports() {
        val settings = on.copy(thresholdOn = true, thresholdCents = 1_500)
        val notice = decide(listOf(a, b, c), State(knownIsbns = setOf(a.isbn, b.isbn, c.isbn), aboveThreshold = false), settings).notice!!
        assertTrue(notice.text, notice.text.startsWith("Momox kauft jetzt 3 Bücher"))
    }
    @Test fun cheapNewBookBelowMomoxMinimumIsSilent() {
        // 0,15 € for one book: Momox would not take an order this small, so no notice.
        val result = decide(listOf(book("9783596294312", 15)), settings = on.copy(thresholdOn = true, thresholdCents = 1_500))
        assertNull(result.notice)
        assertEquals(setOf("9783596294312"), result.state.knownIsbns)
        assertNull(decide(listOf(a, c)).notice)
    }
    @Test fun reachingMomoxMinimumWithoutThresholdReportsOnce() {
        val first = decide(listOf(a, b), State(knownIsbns = setOf(a.isbn)))
        assertNotNull(first.notice)
        assertNull(decide(listOf(a, b), first.state).notice)
    }
    @Test fun newBookBelowChosenThresholdIsSilent() =
        assertNull(decide(listOf(a, b), settings = on.copy(thresholdOn = true, thresholdCents = 1_500)).notice)
    @Test fun thresholdAlreadyReachedIsSilent() {
        val settings = on.copy(thresholdOn = true, thresholdCents = 1_000)
        assertNull(decide(listOf(a, b), State(knownIsbns = setOf(a.isbn, b.isbn), aboveThreshold = true), settings).notice)
    }
    @Test fun singleFailureIsSilentSecondReportsOnce() {
        val failedRun = run.copy(failed = 2, pausedReason = "Momox nicht erreichbar")
        val first = decide(listOf(a), State(lastSuccessAt = now - 3 * 86_400_000L), checkRun = failedRun)
        assertNull(first.notice)
        val second = decide(listOf(a), first.state, checkRun = failedRun)
        assertEquals("Momox-Prüfung klappt nicht", second.notice!!.title)
        assertTrue(second.notice!!.text, second.notice!!.text.endsWith("ohne Ergebnis. Bitte App öffnen."))
        assertNull(decide(listOf(a), second.state, checkRun = failedRun).notice)
    }
    @Test fun successResetsTheFailureState() {
        val afterError = State(failStreak = 3, errorReported = true)
        val ok = decide(listOf(a), afterError)
        assertEquals(0, ok.state.failStreak)
        assertFalse(ok.state.errorReported)
    }
    @Test fun accessProblemReportsAtOnce() {
        val denied = run.copy(pausedReason = "Momox verweigert die Anfrage (HTTP 401); Schnittstellenzugriff/Header prüfen")
        assertEquals("Momox lehnt den Zugang ab. Bitte App öffnen.", decide(listOf(a), checkRun = denied).notice!!.text)
    }
    @Test fun manualRunsAreSilentAndKeepState() {
        val state = State(knownIsbns = setOf(a.isbn))
        val result = decide(listOf(a, b), state, checkRun = run.copy(notify = false))
        assertNull(result.notice)
        assertEquals(state, result.state)
    }
    @Test fun offOrNotPermittedIsSilent() {
        assertNull(decide(listOf(a, b), settings = on.copy(enabled = false)).notice)
        assertNull(decide(listOf(a, b), settings = on.copy(permitted = false)).notice)
    }
    @Test fun noTitlesInTheText() = assertFalse(decide(listOf(a, b)).notice!!.text.contains("T "))
}
