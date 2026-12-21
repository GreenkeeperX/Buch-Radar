package de.buchradar.app

import de.buchradar.app.data.BookEntity
import de.buchradar.app.data.CheckRun
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Pure decision whether a finished automatic Momox check reports a notification. It reports only what is worth
 * acting on: books newly accepted by Momox, the total reaching the threshold for the first time, or a check that
 * keeps failing (an access problem at once, other failures after two automatic runs in a row). Accepted books are
 * reported only once their total reaches [minimumCents]: below Momox's minimum order a sale is not possible anyway.
 */
object MomoxNotificationRules {
    data class Settings(val enabled: Boolean, val permitted: Boolean, val thresholdOn: Boolean, val thresholdCents: Int)

    /** What was last reported, kept in preferences: ISBNs only, never titles. */
    data class State(val knownIsbns: Set<String> = emptySet(), val aboveThreshold: Boolean = false, val failStreak: Int = 0,
                     val errorReported: Boolean = false, val lastSuccessAt: Long? = null)

    /** Momox's minimum order value; a chosen threshold above it wins. */
    const val MOMOX_MINIMUM_CENTS = 1_000
    fun minimumCents(settings: Settings) = if (settings.thresholdOn) maxOf(settings.thresholdCents, MOMOX_MINIMUM_CENTS) else MOMOX_MINIMUM_CENTS

    data class Notice(val title: String, val text: String, val error: Boolean)
    data class Decision(val notice: Notice?, val state: State)

    fun decide(run: CheckRun?, books: List<BookEntity>, settings: Settings, state: State, now: Long): Decision {
        // Manual checks (the user is in the app) never notify and leave the stored state alone.
        if (run == null || !run.notify) return Decision(null, state)
        val failed = run.pausedReason != null || (run.completed > 0 && run.failed >= run.completed)
        if (failed) {
            val streak = state.failStreak + 1
            val accessProblem = isAccessProblem(run.pausedReason)
            val report = (accessProblem || streak >= 2) && !state.errorReported && settings.enabled && settings.permitted
            val next = state.copy(failStreak = streak, errorReported = state.errorReported || report)
            if (!report) return Decision(null, next)
            val since = state.lastSuccessAt?.let { "Seit ${SimpleDateFormat("dd.MM.yyyy", Locale.GERMANY).format(Date(it))} ohne Ergebnis." } ?: "Bisher ohne Ergebnis."
            val text = if (accessProblem) "Momox lehnt den Zugang ab. Bitte App öffnen." else "$since Bitte App öffnen."
            return Decision(Notice("Momox-Prüfung klappt nicht", text, error = true), next)
        }
        val available = books.filter { de.buchradar.app.domain.BookListQuery.momoxEligible(it) && it.soldAt == null && it.momoxStatus == "AVAILABLE" && it.lastAttemptStatus != "ERROR" && now - (it.lastCheckedAt ?: 0) < 86_400_000 }
        val isbns = available.map { it.isbn }.toSet()
        val value = available.sumOf { (it.currentPriceCents ?: 0).toLong() }
        val above = value >= minimumCents(settings)
        // New books below the minimum become known silently; reaching the minimum later reports them all at once.
        val newOnes = if (above) isbns - state.knownIsbns else emptySet()
        val crossed = above && !state.aboveThreshold
        // Disappearing books and price changes update the state silently, so a book that returns counts as new.
        val next = State(knownIsbns = isbns, aboveThreshold = above, failStreak = 0, errorReported = false, lastSuccessAt = now)
        if (!settings.enabled || !settings.permitted || (newOnes.isEmpty() && !crossed)) return Decision(null, next)
        val total = "Momox kauft jetzt ${books(available.size)} für zusammen ${NumberFormat.getCurrencyInstance(Locale.GERMANY).format(value / 100.0)} an."
        val text = if (newOnes.isEmpty()) total else "${books(newOnes.size)} neu ankaufbar. $total"
        return Decision(Notice("Bücher-Radar: Momox kauft an", text, error = false), next)
    }

    private fun books(count: Int) = if (count == 1) "1 Buch" else "$count Bücher"

    /** The stored Momox access is missing or refused: the user has to act, so report at once. */
    fun isAccessProblem(reason: String?): Boolean =
        reason != null && (reason.contains("verweigert") || reason.contains("nicht eingerichtet") || reason.contains("Zugang", ignoreCase = true))
}
