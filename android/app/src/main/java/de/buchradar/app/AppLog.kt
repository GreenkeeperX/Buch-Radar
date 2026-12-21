package de.buchradar.app

import android.content.Context
import android.util.Log
import de.buchradar.app.access.AccessKeys
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object AppLog {
    private const val PREFS = "buchradar_diagnostics"
    private const val KEY = "entries"
    private const val TAG = "BuchRadar.App"

    /** Synchronized: sources run in parallel and must not overwrite each other's lines. */
    @Synchronized
    fun add(context: Context, rawMessage: String, error: Throwable? = null) {
        val message = AccessKeys.redact(rawMessage)
        val line = "${SimpleDateFormat("dd.MM.yyyy HH:mm:ss", Locale.GERMANY).format(Date())}  ${message.take(500)}"
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val entries = append(prefs.getString(KEY, "").orEmpty().lines().filter(String::isNotBlank), line)
        prefs.edit().putString(KEY, entries.joinToString("\n")).apply()
        if (error == null) Log.i(TAG, message) else Log.e(TAG, "$message: ${error.javaClass.simpleName}")
    }

    private const val LIMIT = 300
    private val repeated = Regex(""" \((\d+)×\)$""")

    /**
     * Adds [line] ("dd.MM.yyyy HH:mm:ss  message"). The same message right after itself only updates the time and a
     * counter, so a burst of identical lines (e.g. retries in a dead spot) cannot push everything else out of the log.
     */
    internal fun append(entries: List<String>, line: String): List<String> {
        val last = entries.lastOrNull()
        val message = line.substringAfter("  ")
        if (last != null) {
            val lastMessage = last.substringAfter("  ")
            val count = repeated.find(lastMessage)?.groupValues?.get(1)?.toIntOrNull()
            if (lastMessage.replace(repeated, "") == message) {
                val stamp = line.substringBefore("  ")
                return entries.dropLast(1) + "$stamp  $message (${(count ?: 1) + 1}×)"
            }
        }
        return (entries + line).takeLast(LIMIT)
    }

    fun read(context: Context): List<String> = context.applicationContext
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        .getString(KEY, "").orEmpty().lines().filter(String::isNotBlank).asReversed()

    @Synchronized
    fun clear(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY).apply()
    }
}
