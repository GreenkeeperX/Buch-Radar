package de.buchradar.app

import de.buchradar.app.data.BookEntity
import de.buchradar.app.data.CheckRun
import java.security.MessageDigest
import java.text.NumberFormat
import java.util.Locale

/** Pure decision whether and what a finished Momox check run reports as a notification. */
object MomoxNotificationRules {
    data class Settings(val enabled: Boolean, val permitted: Boolean, val thresholdOn: Boolean, val thresholdCents: Int,
                        val everyResult: Boolean, val lastSignature: String?)

    data class Notice(val title: String, val text: String, val signature: String, val error: Boolean)

    /**
     * Null when nothing is reported: the run was not started with notify, notifications are off or not
     * permitted, the value stays under the threshold (errors and pauses are always reported), or the result
     * equals the last reported one (unless every result is wanted).
     */
    fun decide(run: CheckRun?, books: List<BookEntity>, settings: Settings, now: Long): Notice? {
        if (run == null || !run.notify || !settings.enabled || !settings.permitted) return null
        val available = books.filter { it.momoxStatus == "AVAILABLE" && it.lastAttemptStatus != "ERROR" && now - (it.lastCheckedAt ?: 0) < 86_400_000 }
        val value = available.sumOf { (it.currentPriceCents ?: 0).toLong() }
        val hasError = run.pausedReason != null || run.failed > 0
        if (!hasError && settings.thresholdOn && value < settings.thresholdCents) return null
        val signatureInput = available.sortedBy { it.isbn }.joinToString { "${it.isbn}:${it.currentPriceCents}" } + "|${run.failed}|${run.pausedReason}"
        val signature = MessageDigest.getInstance("SHA-256").digest(signatureInput.toByteArray()).joinToString("") { "%02x".format(it) }
        if (!settings.everyResult && signature == settings.lastSignature) return null
        val valueText = NumberFormat.getCurrencyInstance(Locale.GERMANY).format(value / 100.0)
        val text = run.pausedReason ?: "${available.size} ankaufbar · $valueText aktuell bestätigt${if (run.failed > 0) " · ${run.failed} Fehler" else ""}"
        return Notice(if (hasError) "Prüfung braucht Aufmerksamkeit" else "Bücher-Radar: Ankaufsergebnis", text, signature, hasError)
    }
}
