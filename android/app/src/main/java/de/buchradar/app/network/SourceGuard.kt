package de.buchradar.app.network

import android.content.Context
import de.buchradar.app.SourceHealth
import de.buchradar.app.domain.SourceBackoff

/** Pause bookkeeping for every price source (see [SourceBackoff]); state lives with the diagnostics. */
object SourceGuard {
    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("buchradar_diagnostics", Context.MODE_PRIVATE)

    fun state(context: Context, id: String) = SourceBackoff.decode(prefs(context).getString("${id}_backoff", null))
    fun pausedUntil(context: Context, id: String) = state(context, id).pausedUntil

    /** Pause state changes one at a time, so concurrent answers of one source never overwrite each other's pause. */
    private val lock = Any()

    fun ok(context: Context, id: String) {
        synchronized(lock) { prefs(context).edit().remove("${id}_backoff").apply() }
        SourceHealth.success(context, id)
    }

    /** Success of a request that may have been under way while another one set a pause: that pause stays. */
    fun okUnlessPaused(context: Context, id: String) {
        val lifted = synchronized(lock) {
            if (pausedUntil(context, id) > System.currentTimeMillis()) false
            else { prefs(context).edit().remove("${id}_backoff").apply(); true }
        }
        if (lifted) SourceHealth.success(context, id)
    }

    /** Records the failure and returns the exception that ends this source's current run. */
    fun fail(context: Context, id: String, kind: SourceBackoff.Kind, text: String, retryAfterSeconds: Long? = null): SourceStop {
        val next = synchronized(lock) {
            SourceBackoff.failure(state(context, id), kind, System.currentTimeMillis(), retryAfterSeconds, Math.random())
                .also { prefs(context).edit().putString("${id}_backoff", SourceBackoff.encode(it)).apply() }
        }
        SourceHealth.failure(context, id, if (kind == SourceBackoff.Kind.FORMAT) "Format geändert ($text)" else text)
        return SourceStop("$id: $text", (next.pausedUntil - System.currentTimeMillis()).coerceAtLeast(0))
    }

    /** "Jetzt erneut versuchen": lifts the pause, keeps the step so a repeated failure waits longer again. */
    fun resume(context: Context, id: String) {
        synchronized(lock) {
            val s = state(context, id)
            prefs(context).edit().putString("${id}_backoff", SourceBackoff.encode(s.copy(pausedUntil = 0))).apply()
        }
    }

    /** A changed answer format usually needs a new app version: after an update such pauses end at once. */
    /** Returns true when a pause was lifted. */
    fun liftFormatPausesAfterUpdate(context: Context, sources: List<String>): Boolean = synchronized(lock) {
        val installed = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime }.getOrDefault(0L)
        val p = prefs(context)
        if (p.getLong("format_pause_build", 0L) == installed) return@synchronized false
        var lifted = false
        sources.forEach { id ->
            val s = state(context, id)
            if (s.kind == SourceBackoff.Kind.FORMAT && s.pausedUntil > 0) { p.edit().putString("${id}_backoff", SourceBackoff.encode(s.copy(pausedUntil = 0))).apply(); lifted = true }
        }
        p.edit().putLong("format_pause_build", installed).apply()
        lifted
    }

    fun kindOfHttp(code: Int): SourceBackoff.Kind = when (code) {
        429 -> SourceBackoff.Kind.RATE_LIMIT
        401, 403 -> SourceBackoff.Kind.ACCESS
        else -> SourceBackoff.Kind.TRANSIENT
    }
}
