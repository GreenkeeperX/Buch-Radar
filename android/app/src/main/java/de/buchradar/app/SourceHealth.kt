package de.buchradar.app

import android.content.Context
import retrofit2.HttpException
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** Last real request per price source, for the Diagnose page. Stored with the diagnostics (excluded from backups). */
object SourceHealth {
    data class State(val attemptAt: Long?, val successAt: Long?, val failure: String?)

    /** Alphabetical by display name, as shown in "Quellen". */
    val SOURCES = listOf("momox" to "Momox", "ebay" to "eBay", "booklooker" to "booklooker", "rebuy" to "rebuy", "studibuch" to "Studibuch", "buchlando" to "Buchlando", "buchmaxe" to "Buchmaxe", "werzahltmehr" to "Werzahltmehr", "kleinanzeigen" to "Kleinanzeigen", "buono" to "BUONO", "bookbot" to "Bookbot").sortedBy { it.second.lowercase() }
    private const val PREFS = "buchradar_diagnostics"

    /** Short failure kind without any request detail. */
    fun kind(error: Throwable): String = when (error) {
        is HttpException -> kindOfHttp(error.code())
        is SocketTimeoutException -> "Zeitüberschreitung"
        is UnknownHostException -> "keine Verbindung"
        // Reset or broken connection: the network was there, the answer did not arrive (often only once).
        is IOException -> "Verbindung abgebrochen"
        else -> error.message?.take(120) ?: error.javaClass.simpleName
    }

    fun kindOfHttp(code: Int): String = when (code) {
        401, 403 -> "Zugang abgelehnt (HTTP $code)"
        404 -> "nicht gefunden (HTTP 404)"
        429 -> "zu viele Anfragen (HTTP 429)"
        in 500..599 -> "Störung beim Anbieter (HTTP $code)"
        else -> "HTTP $code"
    }

    fun success(context: Context, source: String, at: Long = System.currentTimeMillis()) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong("source_${source}_attempt", at).putLong("source_${source}_success", at)
            .remove("source_${source}_failure").apply()

    fun failure(context: Context, source: String, failure: String, at: Long = System.currentTimeMillis()) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong("source_${source}_attempt", at)
            .putString("source_${source}_failure", de.buchradar.app.access.AccessKeys.redact(failure).take(160)).apply()

    fun read(context: Context, source: String): State {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        fun time(key: String) = prefs.getLong(key, 0L).takeIf { it > 0 }
        return State(time("source_${source}_attempt"), time("source_${source}_success"), prefs.getString("source_${source}_failure", null))
    }

    // Covers every failure text the app logs, including the error kinds from [kind] ("Zeitüberschreitung", "keine Verbindung",
    // "Verbindung abgebrochen", "Störung beim Anbieter", "zu viele Anfragen"), which a first failure logs without a pause.
    private val problemWords = Regex("(?i)fehlgeschlagen|fehler|pausiert|pause|unterbrochen|abgebrochen|abgelehnt|gesperrt|gestört|störung|" +
        "nicht lesbar|nicht gefunden|nicht möglich|nicht verfügbar|nicht eingerichtet|zeitüberschreitung|keine verbindung|zu viele anfragen|" +
        "format geändert|zu wenig speicher|kamerastart|ohne trefferliste|antwort unklar|HTTP [45]\\d\\d")
    /** "Werzahltmehr: 3 von 5 Büchern mit Antwort": some books got no answer. */
    private val partialAnswer = Regex("""(\d+) von (\d+) Büchern mit Antwort""")

    /**
     * Log lines worth a look (failures, pauses, rejections, missing answers). A run that ended because the phone itself
     * had no internet is no failure of the source and stays plain.
     */
    fun isProblem(line: String): Boolean {
        if (line.contains("zählt nicht als Störung") || line.contains("Handy ohne Internet")) return false
        partialAnswer.find(line)?.let { m -> if (m.groupValues[1].toInt() < m.groupValues[2].toInt()) return true }
        return problemWords.containsMatchIn(line)
    }

    /** One line per source, e.g. "Letzter Versuch 30.11. 20:15 · letzter Erfolg 30.11. 20:15". */
    fun describe(state: State, format: (Long) -> String): String = when {
        state.attemptAt == null -> "noch keine Abfrage"
        else -> buildString {
            append("Letzter Versuch ").append(format(state.attemptAt))
            append(" · letzter Erfolg ").append(state.successAt?.let(format) ?: "noch keiner")
            if (state.failure != null) append(" · Fehler: ").append(state.failure)
        }
    }
}
