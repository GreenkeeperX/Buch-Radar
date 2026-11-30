package de.buchradar.app.network

import android.content.Context
import de.buchradar.app.SourceHealth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** rebuy buy-back prices in small batches with pauses; any block answer stops and rests the source. */
object RebuySource {
    private const val PREFS = "buchradar_diagnostics"
    private const val PAUSE_KEY = "rebuy_pause_until"
    private val limiter = CallLimiter(maxCalls = 10, windowMillis = 10 * 60_000L, gapMillis = 8_000L)

    private val client by lazy {
        OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()
    }

    fun pausedUntil(context: Context): Long =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(PAUSE_KEY, 0L)

    private fun stop(context: Context, text: String, pauseMillis: Long): SourceStop {
        SourceHealth.failure(context, "rebuy", text)
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong(PAUSE_KEY, System.currentTimeMillis() + pauseMillis).apply()
        return SourceStop("rebuy: $text", pauseMillis)
    }

    /** Offers for up to [Rebuy.BATCH] ISBN-13; null when paused or the limiter is busy longer than [maxWaitMillis]. */
    suspend fun offers(context: Context, isbns: List<String>, maxWaitMillis: Long = 60_000L): Map<String, Rebuy.Offer>? {
        require(isbns.size <= Rebuy.BATCH)
        if (System.currentTimeMillis() < pausedUntil(context)) return null
        val wait = limiter.waitMillis(System.currentTimeMillis())
        if (wait > maxWaitMillis) return null
        if (wait > 0) delay(wait)
        limiter.record(System.currentTimeMillis())
        val body = JSONObject().put("identifiers", isbns.joinToString("\r\n")).toString()
        val request = Request.Builder().url("https://www.rebuy.de/verkaufen/api/bulk-isbn")
            .header("Accept", "application/json").header("X-Requested-With", "XMLHttpRequest")
            .post(body.toRequestBody("application/json".toMediaType())).build()
        val (code, type, text) = try {
            withContext(Dispatchers.IO) {
                client.newCall(request).execute().use { Triple(it.code, it.header("Content-Type"), it.body?.string()?.take(2_000_000)) }
            }
        } catch (error: IOException) {
            SourceHealth.failure(context, "rebuy", SourceHealth.kind(error))
            throw error
        }
        when {
            code == 429 -> throw stop(context, SourceHealth.kindOfHttp(429), 6 * 3_600_000L)
            code == 401 || code == 403 -> throw stop(context, SourceHealth.kindOfHttp(code), 24 * 3_600_000L)
            code !in 200..299 -> throw stop(context, SourceHealth.kindOfHttp(code), 3_600_000L)
            Rebuy.looksLikeBlockPage(type, text) -> throw stop(context, "keine Daten (Sperrseite oder Captcha)", 24 * 3_600_000L)
        }
        val parsed = Rebuy.parse(text, isbns) ?: throw stop(context, "Antwort nicht lesbar", 24 * 3_600_000L)
        SourceHealth.success(context, "rebuy")
        return parsed
    }
}
