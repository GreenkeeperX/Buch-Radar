package de.buchradar.app.network

import android.content.Context
import de.buchradar.app.SourceHealth
import de.buchradar.app.access.Access
import de.buchradar.app.access.AccessKeys
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/** A booklooker request that should stop the current refresh; [pauseMillis] is the rest period. */
class BooklookerStop(message: String, val pauseMillis: Long) : Exception(message)

/**
 * Client for booklooker's official REST API 2.0. Off without an API key. The session token is kept in memory
 * only and never logged; booklooker requires it as a query parameter, so request URLs are never logged either.
 * All calls share one limiter well below the free quota.
 */
object BooklookerSource {
    private const val BASE = "https://api.booklooker.de/2.0/"
    private const val PREFS = "buchradar_diagnostics"
    private const val PAUSE_KEY = "booklooker_pause_until"
    private val limiter = CallLimiter()
    private val lock = Mutex()
    @Volatile private var token: String? = null
    @Volatile private var tokenKey: String? = null

    private val client by lazy {
        OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()
    }

    fun enabled(): Boolean = AccessKeys.get(Access.BOOKLOOKER).isNotBlank()

    fun pausedUntil(context: Context): Long =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(PAUSE_KEY, 0L)

    private fun pause(context: Context, millis: Long) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong(PAUSE_KEY, System.currentTimeMillis() + millis).apply()

    /** Waits for the limiter; returns false when that would take longer than [maxWaitMillis]. */
    private suspend fun slot(maxWaitMillis: Long): Boolean {
        val wait = limiter.waitMillis(System.currentTimeMillis())
        if (wait > maxWaitMillis) return false
        if (wait > 0) delay(wait)
        limiter.record(System.currentTimeMillis())
        return true
    }

    private suspend fun call(request: Request): Pair<Int, String?> = withContext(Dispatchers.IO) {
        client.newCall(request).execute().use { it.code to it.body?.string()?.take(400_000) }
    }

    private suspend fun authenticate(context: Context, key: String, maxWaitMillis: Long): String? {
        token?.takeIf { tokenKey == key }?.let { return it }
        if (!slot(maxWaitMillis)) return null
        val url = "${BASE}authenticate".toHttpUrl().newBuilder().addQueryParameter("apiKey", key).build()
        val (code, body) = call(Request.Builder().url(url).post(ByteArray(0).toRequestBody()).build())
        val answer = Booklooker.parseToken(body)
        if (code !in 200..299 || answer.value == null) throw stop(context, code, answer.failure)
        token = answer.value; tokenKey = key
        return answer.value
    }

    private fun stop(context: Context, code: Int, failure: Booklooker.Failure?): Exception {
        val (text, pause) = when {
            code == 429 || failure == Booklooker.Failure.QUOTA -> "zu viele Anfragen" to 30 * 60_000L
            code == 401 || code == 403 || failure == Booklooker.Failure.TOKEN -> "Zugang abgelehnt" to 24 * 3_600_000L
            failure == Booklooker.Failure.BLOCKED -> "vorübergehend gesperrt" to 24 * 3_600_000L
            code >= 500 || failure == Booklooker.Failure.SERVER -> "Störung beim Anbieter" to 60 * 60_000L
            code !in 200..299 -> SourceHealth.kindOfHttp(code) to 60 * 60_000L
            else -> "Antwort nicht lesbar" to 6 * 3_600_000L
        }
        SourceHealth.failure(context, "booklooker", text)
        pause(context, pause)
        token = null
        return BooklookerStop("booklooker: $text", pause)
    }

    /**
     * One authenticated GET with the shared limiter; a token booklooker no longer knows is renewed once.
     * Returns null when the limiter would make the caller wait longer than [maxWaitMillis].
     */
    private suspend fun <T> get(context: Context, path: String, params: Map<String, String>, maxWaitMillis: Long,
                                parse: (String?) -> Booklooker.Answer<T>): Booklooker.Answer<T>? = lock.withLock {
        val key = AccessKeys.get(Access.BOOKLOOKER).ifBlank { return@withLock null }
        if (System.currentTimeMillis() < pausedUntil(context)) return@withLock null
        try {
            repeat(2) { attempt ->
                val current = authenticate(context, key, maxWaitMillis) ?: return@withLock null
                if (!slot(maxWaitMillis)) return@withLock null
                val url: HttpUrl = (BASE + path).toHttpUrl().newBuilder().apply {
                    addQueryParameter("token", current)
                    params.forEach { (k, v) -> addQueryParameter(k, v) }
                }.build()
                val (code, body) = call(Request.Builder().url(url).get().build())
                val answer = parse(body)
                if (code in 200..299 && answer.failure == null) {
                    SourceHealth.success(context, "booklooker")
                    return@withLock answer
                }
                if (code in 200..299 && answer.failure == Booklooker.Failure.TOKEN && attempt == 0) { token = null; return@repeat }
                if (code in 200..299 && answer.failure == Booklooker.Failure.INVALID) {
                    SourceHealth.success(context, "booklooker")
                    return@withLock answer
                }
                throw stop(context, code, answer.failure)
            }
            throw stop(context, 200, Booklooker.Failure.TOKEN)
        } catch (error: IOException) {
            SourceHealth.failure(context, "booklooker", SourceHealth.kind(error))
            throw error
        }
    }

    /** Count and cheapest used asking price for one ISBN; null when off, paused or the limiter is busy. */
    suspend fun overview(context: Context, isbn: String, maxWaitMillis: Long = 60_000L): Booklooker.Answer<Booklooker.Overview>? =
        get(context, "price_overview", mapOf("isbn" to isbn), maxWaitMillis, Booklooker::parseOverview)

    /** Used offers by title and author, for books without ISBN. */
    suspend fun search(context: Context, title: String, author: String, maxWaitMillis: Long = 5_000L): Booklooker.Answer<List<Booklooker.Hit>>? =
        get(context, "search", mapOf("title" to title, "author" to author, "usedOnly" to "1", "sortOrder" to "price", "limit" to "50"),
            maxWaitMillis, Booklooker::parseSearch)
}
