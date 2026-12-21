package de.buchradar.app.network

import android.content.Context
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import de.buchradar.app.SourceHealth
import de.buchradar.app.domain.BookIdentity
import de.buchradar.app.domain.SourceBackoff
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/** Pure parts of the Werzahltmehr comparison: page key, Engine.IO packets and result parsing. */
object WerzahltmehrParse {
    /** One buyer's cash offer for one ISBN as Werzahltmehr reports it. */
    data class Offer(val slug: String, val name: String, val cents: Int)

    private val adapter = Moshi.Builder().build()
        .adapter<Map<String, Any?>>(Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java))

    /** The public site key and socket address the web page itself uses; read fresh every run, never stored. */
    fun pageConfig(html: String?): Pair<String, String>? {
        val token = Regex("wzmWebSocketAuthToken:\"([^\"]+)\"").find(html ?: return null)?.groupValues?.get(1) ?: return null
        val url = Regex("wzmWebSocketServerUrl:\"([^\"]+)\"").find(html)?.groupValues?.get(1) ?: return null
        return token to url
    }

    /** Engine.IO v4 polling payload: packets separated by U+001E. */
    fun packets(payload: String): List<String> = payload.split('\u001e').filter(String::isNotEmpty)

    fun handshakeSid(payload: String): String? = packets(payload).firstOrNull { it.startsWith("0") }
        ?.let { runCatching { adapter.fromJson(it.drop(1)) }.getOrNull()?.get("sid") as? String }

    /** Socket.IO event packet `42["name", data]` → (name, data). */
    fun event(packet: String): Pair<String, Any?>? {
        if (!packet.startsWith("42")) return null
        val list = runCatching { Moshi.Builder().build().adapter(List::class.java).fromJson(packet.drop(2)) }.getOrNull() ?: return null
        return (list.firstOrNull() as? String ?: return null) to list.getOrNull(1)
    }

    fun sessionId(data: Any?): String? = (data as? Map<*, *>)?.get("sessionID") as? String

    /** "results" event without any product: Werzahltmehr has no offers for the ISBN just asked (books it does not know). */
    fun isEmptyResult(data: Any?): Boolean = ((data as? Map<*, *>)?.get("productResults") as? List<*>)?.isEmpty() == true

    /** "results" event → offers per ISBN-13. */
    fun results(data: Any?): Map<String, List<Offer>> {
        val products = (data as? Map<*, *>)?.get("productResults") as? List<*> ?: return emptyMap()
        return products.mapNotNull { it as? Map<*, *> }.mapNotNull { p ->
            val isbn = BookIdentity.canonicalIsbn(p["identifier"]?.toString()) ?: return@mapNotNull null
            isbn to (p["providerPriceResults"] as? List<*>).orEmpty().mapNotNull { it as? Map<*, *> }.mapNotNull { r ->
                val slug = (r["slug"] as? String)?.lowercase()?.replace(Regex("[^a-z0-9-]"), "")?.takeIf(String::isNotEmpty) ?: return@mapNotNull null
                val cents = ((r["price"] as? Number)?.toDouble()?.times(100))?.roundToInt()?.takeIf { it > 0 } ?: return@mapNotNull null
                Offer(slug, (r["providerName"] as? String)?.take(40) ?: slug, cents)
            }
        }.toMap()
    }
}

/**
 * Werzahltmehr compares many cash buyers (also ZOXS, medifanten …). The app talks to it the way the web page does:
 * page key read fresh each run, Socket.IO session over HTTP polling, one price request per ISBN, result over the
 * socket. Any refusal, captcha or changed page pauses the source by the usual back-off.
 */
object WerzahltmehrSource {
    const val ID = "werzahltmehr"
    private const val PAGE = "https://www.werzahltmehr.de/medienvergleich"
    private const val CRAWL = "https://www.werzahltmehr.de/api/pricecrawler-background"
    private const val UA = "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36"
    private val limiter = CallLimiter(maxCalls = 40, windowMillis = 10 * 60_000L, gapMillis = 2_000L)
    private val client by lazy { OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(40, TimeUnit.SECONDS).build() }

    fun pausedUntil(context: Context) = SourceGuard.pausedUntil(context, ID)

    @Volatile private var step = ""

    /** [limited]: page loads and price requests count against the limiter; socket polls do not (they wait for the server). */
    private suspend fun call(context: Context, request: Request, client: OkHttpClient = this.client, limited: Boolean = true): String {
        if (limited) {
            val wait = limiter.waitMillis(System.currentTimeMillis())
            if (wait > 0) delay(wait)
            limiter.record(System.currentTimeMillis())
        }
        val (code, text, retry) = try {
            withContext(Dispatchers.IO) { client.newCall(request).execute().use { Triple(it.code, it.body?.string()?.take(2_000_000).orEmpty(), it.header("Retry-After")?.toLongOrNull()) } }
        } catch (error: IOException) {
            throw SourceGuard.fail(context, ID, SourceBackoff.Kind.TRANSIENT, SourceHealth.kind(error))
        }
        if (code !in 200..299) throw SourceGuard.fail(context, ID, SourceGuard.kindOfHttp(code), SourceHealth.kindOfHttp(code) + " ($step)", retry)
        if (BuyerParsers.looksBlocked(text)) throw SourceGuard.fail(context, ID, SourceBackoff.Kind.ACCESS, "keine Daten (Sperrseite oder Captcha)")
        return text
    }

    private fun get(url: String) = Request.Builder().url(url).header("User-Agent", UA).build()
    private fun post(url: String, body: String, type: String) = Request.Builder().url(url).header("User-Agent", UA)
        .post(body.toRequestBody(type.toMediaType())).build()

    /** Offers per ISBN for up to [isbns]; null when paused. One session per run, a few seconds between ISBNs. */
    suspend fun offers(context: Context, isbns: List<String>, deadline: Long = System.currentTimeMillis() + 5 * 60_000L,
                       onResult: suspend (String, List<WerzahltmehrParse.Offer>) -> Unit = { _, _ -> }): Map<String, List<WerzahltmehrParse.Offer>>? {
        if (System.currentTimeMillis() < pausedUntil(context)) return null
        // The socket server keeps sessions sticky through cookies; they live only for this run, like a browser tab.
        val jar = object : okhttp3.CookieJar {
            private val cookies = mutableListOf<okhttp3.Cookie>()
            override fun saveFromResponse(url: okhttp3.HttpUrl, cookies: List<okhttp3.Cookie>) { this.cookies.removeAll { c -> cookies.any { it.name == c.name } }; this.cookies += cookies }
            override fun loadForRequest(url: okhttp3.HttpUrl) = cookies.filter { it.matches(url) }
        }
        val session = this.client.newBuilder().cookieJar(jar).build()
        suspend fun call(context: Context, request: Request, limited: Boolean = true) = call(context, request, session, limited)
        step = "Seite"
        val (token, server) = WerzahltmehrParse.pageConfig(call(context, get(PAGE)))
            ?: throw SourceGuard.fail(context, ID, SourceBackoff.Kind.FORMAT, "Seitenschlüssel nicht gefunden")
        val base = server.trimEnd('/') + "/socket.io/?EIO=4&transport=polling"
        step = "Verbindung"
        val sid = WerzahltmehrParse.handshakeSid(call(context, get(base)))
            ?: throw SourceGuard.fail(context, ID, SourceBackoff.Kind.FORMAT, "keine Socket-Sitzung")
        val poll = "$base&sid=$sid"
        val auth = "40" + org.json.JSONObject().put("auth_token", token).toString()
        step = "Anmeldung"
        call(context, post(poll, auth, "text/plain;charset=UTF-8"), limited = false)
        step = "Abholen"
        var sessionId: String? = null
        val out = mutableMapOf<String, List<WerzahltmehrParse.Offer>>()
        var emptyAnswer = false
        suspend fun drain(): Map<String, List<WerzahltmehrParse.Offer>> {
            val found = mutableMapOf<String, List<WerzahltmehrParse.Offer>>()
            for (packet in WerzahltmehrParse.packets(call(context, get(poll), limited = false))) {
                if (packet == "2") call(context, post(poll, "3", "text/plain;charset=UTF-8"), limited = false)
                val (name, data) = WerzahltmehrParse.event(packet) ?: continue
                if (name == "session") sessionId = WerzahltmehrParse.sessionId(data)
                if (name == "results") { found += WerzahltmehrParse.results(data); if (WerzahltmehrParse.isEmptyResult(data)) emptyAnswer = true }
            }
            return found
        }
        repeat(3) { if (sessionId == null) drain() }
        val id = sessionId ?: throw SourceGuard.fail(context, ID, SourceBackoff.Kind.FORMAT, "keine Sitzungsnummer")
        for (isbn in isbns) {
            // Android stops a background job after a few minutes; ending in time keeps the answers and records the run.
            if (System.currentTimeMillis() > deadline) break
            val body = org.json.JSONObject().put("messageId", id).put("identifiers", org.json.JSONArray().put(isbn)).toString()
            step = "Preisanfrage"
            call(context, post(CRAWL, body, "application/json"))
            step = "Abholen"
            val until = System.currentTimeMillis() + 30_000L
            emptyAnswer = false
            while (isbn !in out && !emptyAnswer && System.currentTimeMillis() < until) out += drain()
            // An explicit empty answer is a real result (no buyer knows the book); waiting would block the book forever.
            if (isbn !in out && emptyAnswer) out[isbn] = emptyList()
            // No answer within 30 s: leave the book for the next run instead of recording "nobody buys".
            out[isbn]?.let { onResult(isbn, it) }
            delay(2_000)
        }
        SourceGuard.ok(context, ID)
        return out
    }
}
