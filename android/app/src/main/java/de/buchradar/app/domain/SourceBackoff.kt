package de.buchradar.app.domain

import kotlin.math.roundToLong

/**
 * When a price source may be asked again after a failure, by failure kind:
 * - RATE_LIMIT: Retry-After if given, else 6 h, then 24 h.
 * - TRANSIENT (network, timeout, 5xx): no pause; after 3 failures in a row the ACCESS steps apply.
 * - ACCESS (401/403, captcha, block page, key rejected): 1 → 3 → 7 → 14 → 30 days, ±20 % spread, never final.
 * - FORMAT (answer no longer readable): weekly, marked "Format geändert".
 * Any success returns to the normal daily rhythm.
 */
object SourceBackoff {
    enum class Kind { RATE_LIMIT, TRANSIENT, ACCESS, FORMAT }
    data class State(val pausedUntil: Long = 0, val accessStep: Int = 0, val rateStep: Int = 0, val transientStreak: Int = 0, val kind: Kind? = null)

    private const val HOUR = 3_600_000L
    private const val DAY = 24 * HOUR
    val ACCESS_DAYS = listOf(1L, 3L, 7L, 14L, 30L)
    const val TRANSIENT_LIMIT = 3

    fun success(): State = State()

    /** [random] in 0..1 spreads access pauses by ±20 % so retries do not line up. */
    /** Like [step], but a pause that ends later (set by another request meanwhile) stays with its reason. */
    fun failure(state: State, kind: Kind, now: Long, retryAfterSeconds: Long? = null, random: Double = 0.5): State {
        val next = step(state, kind, now, retryAfterSeconds, random)
        return if (state.pausedUntil > now && state.pausedUntil > next.pausedUntil) next.copy(pausedUntil = state.pausedUntil, kind = state.kind) else next
    }

    private fun step(state: State, kind: Kind, now: Long, retryAfterSeconds: Long? = null, random: Double = 0.5): State = when (kind) {
        Kind.RATE_LIMIT -> {
            val pause = retryAfterSeconds?.coerceIn(60, 2 * 86_400)?.times(1000) ?: if (state.rateStep == 0) 6 * HOUR else DAY
            state.copy(pausedUntil = now + pause, rateStep = state.rateStep + 1, kind = kind)
        }
        Kind.TRANSIENT -> {
            val streak = state.transientStreak + 1
            if (streak < TRANSIENT_LIMIT) state.copy(pausedUntil = 0, transientStreak = streak, kind = kind)
            else step(state.copy(transientStreak = streak), Kind.ACCESS, now, random = random).copy(kind = Kind.TRANSIENT)
        }
        Kind.ACCESS -> {
            val days = ACCESS_DAYS[state.accessStep.coerceAtMost(ACCESS_DAYS.lastIndex)]
            val spread = 0.8 + 0.4 * random.coerceIn(0.0, 1.0)
            state.copy(pausedUntil = now + (days * DAY * spread).roundToLong(), accessStep = state.accessStep + 1, kind = kind)
        }
        Kind.FORMAT -> state.copy(pausedUntil = now + 7 * DAY, kind = kind)
    }

    fun encode(s: State) = listOf(s.pausedUntil, s.accessStep, s.rateStep, s.transientStreak, s.kind?.name ?: "").joinToString("|")
    fun decode(text: String?): State {
        val p = text?.split('|') ?: return State()
        return runCatching { State(p[0].toLong(), p[1].toInt(), p[2].toInt(), p[3].toInt(), p[4].takeIf(String::isNotEmpty)?.let(Kind::valueOf)) }
            .getOrDefault(State())
    }
}
