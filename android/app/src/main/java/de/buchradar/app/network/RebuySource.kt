package de.buchradar.app.network

import de.buchradar.app.domain.SourceBackoff.Kind as K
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
    private val limiter = CallLimiter(maxCalls = 10, windowMillis = 10 * 60_000L, gapMillis = 8_000L)

    private val client by lazy {
        OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()
    }

    fun pausedUntil(context: Context): Long = SourceGuard.pausedUntil(context, "rebuy")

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
        var retryAfter: Long? = null
        val (code, type, text) = try {
            withContext(Dispatchers.IO) {
                client.newCall(request).execute().use { retryAfter = it.header("Retry-After")?.toLongOrNull(); Triple(it.code, it.header("Content-Type"), it.body?.string()?.take(2_000_000)) }
            }
        } catch (error: IOException) {
            throw SourceGuard.fail(context, "rebuy", K.TRANSIENT, SourceHealth.kind(error))
        }
        when {
            code !in 200..299 -> throw SourceGuard.fail(context, "rebuy", SourceGuard.kindOfHttp(code), SourceHealth.kindOfHttp(code), retryAfter)
            Rebuy.looksLikeBlockPage(type, text) -> throw SourceGuard.fail(context, "rebuy", K.ACCESS, "keine Daten (Sperrseite oder Captcha)")
        }
        val parsed = Rebuy.parse(text, isbns) ?: throw SourceGuard.fail(context, "rebuy", de.buchradar.app.domain.SourceBackoff.Kind.FORMAT, "Antwort nicht lesbar")
        SourceGuard.ok(context, "rebuy")
        return parsed
    }
}
