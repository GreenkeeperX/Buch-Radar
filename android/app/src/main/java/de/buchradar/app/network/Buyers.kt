package de.buchradar.app.network

import android.content.Context
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import de.buchradar.app.SourceHealth
import de.buchradar.app.domain.BookIdentity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * Further cash buyers queried the way their own selling pages do (no official API, no login, no basket).
 * Pure parsers are tested with anonymised answers; [BuyerHttp] keeps the rate low and stops on any block.
 */
object BuyerParsers {
    private val adapter = Moshi.Builder().build()
        .adapter<Map<String, Any?>>(Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java))

    private fun json(body: String?): Map<String, Any?>? = runCatching { adapter.fromJson(body.orEmpty()) }.getOrNull()

    /** Euro value as number or string ("0.04", "1,25") to cent. */
    fun cents(value: Any?): Int? = when (value) {
        is Number -> (value.toDouble() * 100).roundToInt()
        is String -> value.replace(Regex("[^0-9,.-]"), "").replace(',', '.').toDoubleOrNull()?.let { (it * 100).roundToInt() }
        else -> null
    }

    /** Studibuch answers one ISBN: {"status":"ok","ean":…,"BP":"0.04",…}; BP 0 or missing means no purchase. */
    fun studibuch(body: String?, isbn: String): Rebuy.Offer? {
        val map = json(body) ?: return null
        if (map["status"] != "ok") return Rebuy.Offer(Rebuy.Status.UNKNOWN, null)
        if (map["ean"]?.toString()?.let(BookIdentity::canonicalIsbn)?.let { it != isbn } == true) return Rebuy.Offer(Rebuy.Status.UNKNOWN, null)
        val price = cents(map["BP"])?.takeIf { it > 0 }
        val blocked = map["blocked"] == true
        return if (price != null && !blocked) Rebuy.Offer(Rebuy.Status.BUYS, price) else Rebuy.Offer(Rebuy.Status.NOT_BUYING, null)
    }

    /** Studibuch's free shipping label threshold from /api/settings, in cent. */
    fun studibuchMinCents(body: String?): Int? =
        ((json(body)?.get("settings") as? Map<*, *>)?.get("shipping_label_min_value") as? Map<*, *>)?.get("value")?.let(::cents)

    /** Buchlando: {"results":[{"ean","buyPrice"(euro),"buyable"}], "invalid":[…]}. */
    fun buchlando(body: String?, requested: List<String>): Map<String, Rebuy.Offer>? {
        val map = json(body) ?: return null
        val results = map["results"] as? List<*> ?: return null
        val wanted = requested.toSet()
        val out = mutableMapOf<String, Rebuy.Offer>()
        results.mapNotNull { it as? Map<*, *> }.forEach { row ->
            val isbn = BookIdentity.canonicalIsbn(row["ean"]?.toString()) ?: return@forEach
            if (isbn !in wanted || row["retry"] == true) return@forEach
            val price = cents(row["buyPrice"])?.takeIf { it > 0 }
            out[isbn] = if (row["buyable"] == true && price != null) Rebuy.Offer(Rebuy.Status.BUYS, price) else Rebuy.Offer(Rebuy.Status.NOT_BUYING, null)
        }
        wanted.filter { it !in out }.forEach { out[it] = Rebuy.Offer(Rebuy.Status.UNKNOWN, null) }
        return out
    }

    fun buchlandoMinCents(body: String?): Int? = json(body)?.get("minCartValue")?.let(::cents)

    /** Hidden fields of Buchmaxe's batch form plus the ISBN list, or null when the page is not the form. */
    fun buchmaxeForm(html: String?, isbns: List<String>): Map<String, String>? {
        val text = html ?: return null
        if (!text.contains("txtMassRequest")) return null
        val fields = Regex("<input[^>]*type=\"hidden\"[^>]*>").findAll(text).mapNotNull { m ->
            val name = Regex("name=\"([^\"]+)\"").find(m.value)?.groupValues?.get(1) ?: return@mapNotNull null
            name to (Regex("value=\"([^\"]*)\"").find(m.value)?.groupValues?.get(1)?.let(::unescape) ?: "")
        }.toMap()
        return fields + mapOf("ctl00\$ctl00\$cpContent\$txtMassRequest" to isbns.joinToString("\n"),
            "ctl00\$ctl00\$cpContent\$btnRequest" to "Preise ermitteln")
    }

    private fun unescape(s: String) = s.replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">")

    /**
     * Buchmaxe's result page: rows `batch-zeile` with `batch-nr` (ISBN) and either `batch-preis` (bought) or a
     * row inside `batch-abgelehnt` (not bought). Null when the result block is missing.
     */
    fun buchmaxe(html: String?, requested: List<String>): Map<String, Rebuy.Offer>? {
        val text = html ?: return null
        val start = text.indexOf("cpContent_input_result").takeIf { it >= 0 } ?: return null
        val block = text.substring(start)
        val wanted = requested.toSet()
        val out = mutableMapOf<String, Rebuy.Offer>()
        val rejectedAt = block.indexOf("batch-abgelehnt").takeIf { it >= 0 } ?: Int.MAX_VALUE
        Regex("class=\"batch-zeile\"").findAll(block).forEach { m ->
            val end = block.indexOf("batch-zeile", m.range.last + 1).takeIf { it >= 0 } ?: block.length
            val row = block.substring(m.range.first, end)
            val isbn = Regex("batch-nr\">\\s*([0-9Xx-]+)").find(row)?.groupValues?.get(1)?.let(BookIdentity::canonicalIsbn) ?: return@forEach
            if (isbn !in wanted) return@forEach
            val price = Regex("batch-preis\">([^<]*)<").find(row)?.groupValues?.get(1)?.replace("&#8364;", "")?.let(::cents)?.takeIf { it > 0 }
            out[isbn] = if (m.range.first < rejectedAt && price != null) Rebuy.Offer(Rebuy.Status.BUYS, price) else Rebuy.Offer(Rebuy.Status.NOT_BUYING, null)
        }
        wanted.filter { it !in out }.forEach { out[it] = Rebuy.Offer(Rebuy.Status.UNKNOWN, null) }
        return out
    }

    /** Block, captcha or bot-check pages instead of the expected answer. */
    fun looksBlocked(body: String?): Boolean {
        val t = body.orEmpty().lowercase()
        return "captcha" in t || "cf-chl" in t || "turnstile" in t || "access denied" in t
    }
}

/** One buyer's HTTP side: own limiter, pause after a block, source status in Diagnose. */
class BuyerHttp(private val id: String, maxCalls: Int, gapMillis: Long) {
    private val limiter = CallLimiter(maxCalls = maxCalls, windowMillis = 10 * 60_000L, gapMillis = gapMillis)

    fun pausedUntil(context: Context): Long = SourceGuard.pausedUntil(context, id)

    fun stop(context: Context, text: String, kind: de.buchradar.app.domain.SourceBackoff.Kind = de.buchradar.app.domain.SourceBackoff.Kind.FORMAT): SourceStop =
        SourceGuard.fail(context, id, kind, text)

    /** Body of a 2xx answer; null when paused or the limiter is busy. Throws [SourceStop] on blocks and failures. */
    /** [missingCodes]: answers that mean "not known here" and give [MISSING] instead of a failure. */
    suspend fun call(context: Context, client: OkHttpClient, request: Request, maxWaitMillis: Long = 60_000L, missingCodes: Set<Int> = emptySet()): String? {
        if (System.currentTimeMillis() < pausedUntil(context)) return null
        val wait = limiter.waitMillis(System.currentTimeMillis())
        if (wait > maxWaitMillis) return null
        if (wait > 0) delay(wait)
        limiter.record(System.currentTimeMillis())
        val (code, text, retryAfter) = try {
            withContext(Dispatchers.IO) { client.newCall(request).execute().use { Triple(it.code, it.body?.string()?.take(2_000_000), it.header("Retry-After")?.toLongOrNull()) } }
        } catch (error: IOException) {
            throw SourceGuard.fail(context, id, de.buchradar.app.domain.SourceBackoff.Kind.TRANSIENT, SourceHealth.kind(error))
        }
        when {
            code in missingCodes -> return MISSING
            code !in 200..299 -> throw SourceGuard.fail(context, id, SourceGuard.kindOfHttp(code), SourceHealth.kindOfHttp(code), retryAfter)
            BuyerParsers.looksBlocked(text) -> throw SourceGuard.fail(context, id, de.buchradar.app.domain.SourceBackoff.Kind.ACCESS, "keine Daten (Sperrseite oder Captcha)")
        }
        return text
    }

    companion object {
        /** Body stand-in for an answer listed in missingCodes; never a real page. */
        const val MISSING = "\u0000missing"
    }
}

/** A cash buyer that can be compared daily; [prefKey] is its on/off setting (default off). */
interface BuyerSource {
    val id: String
    val label: String
    val prefKey: String
    val batch: Int
    fun pausedUntil(context: Context): Long
    /** Offers per ISBN-13 for at most [batch] ISBNs; null when paused or busy. */
    suspend fun offers(context: Context, isbns: List<String>): Map<String, Rebuy.Offer>?
    /** Minimum value of a sale (or free shipping) in cent, if the buyer publishes one. */
    suspend fun minCents(context: Context): Int? = null
}

private val buyerClient by lazy {
    OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(25, TimeUnit.SECONDS).build()
}
private const val BROWSER_UA = "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36"

object RebuyBuyer : BuyerSource {
    override val id = "rebuy"; override val label = "rebuy"; override val prefKey = "other_buyers"; override val batch = Rebuy.BATCH
    override fun pausedUntil(context: Context) = RebuySource.pausedUntil(context)
    override suspend fun offers(context: Context, isbns: List<String>) = RebuySource.offers(context, isbns)
}

object StudibuchBuyer : BuyerSource {
    override val id = "studibuch"; override val label = "Studibuch"; override val prefKey = "buyer_studibuch"; override val batch = 10
    private val http = BuyerHttp(id, maxCalls = 30, gapMillis = 6_000L)
    private const val BASE = "https://verkauf.studibuch.de/api/"
    override fun pausedUntil(context: Context) = http.pausedUntil(context)

    /** Studibuch answers one ISBN per request, so a batch is several small requests with pauses. */
    override suspend fun offers(context: Context, isbns: List<String>): Map<String, Rebuy.Offer>? {
        val out = mutableMapOf<String, Rebuy.Offer>()
        for (isbn in isbns) {
            val body = http.call(context, buyerClient, Request.Builder().url(BASE + "studibuch/price/" + isbn)
                .header("Accept", "application/json").header("User-Agent", BROWSER_UA).build()) ?: return out.ifEmpty { null }
            out[isbn] = BuyerParsers.studibuch(body, isbn) ?: throw http.stop(context, "Antwort nicht lesbar")
        }
        SourceGuard.ok(context, id)
        return out
    }

    override suspend fun minCents(context: Context): Int? = http.call(context, buyerClient, Request.Builder().url(BASE + "settings")
        .header("Accept", "application/json").header("User-Agent", BROWSER_UA).build())?.let(BuyerParsers::studibuchMinCents)
}

object BuchlandoBuyer : BuyerSource {
    override val id = "buchlando"; override val label = "Buchlando"; override val prefKey = "buyer_buchlando"; override val batch = 30
    private val http = BuyerHttp(id, maxCalls = 10, gapMillis = 8_000L)
    private const val BASE = "https://buchlando-buchankauf.de/api/"
    override fun pausedUntil(context: Context) = http.pausedUntil(context)

    override suspend fun offers(context: Context, isbns: List<String>): Map<String, Rebuy.Offer>? {
        val body = """{"input":"${isbns.joinToString("\\n")}"}"""
        val text = http.call(context, buyerClient, Request.Builder().url(BASE + "lookup").header("Accept", "application/json")
            .header("User-Agent", BROWSER_UA).post(body.toRequestBody("application/json".toMediaType())).build()) ?: return null
        val parsed = BuyerParsers.buchlando(text, isbns) ?: throw http.stop(context, "Antwort nicht lesbar")
        SourceGuard.ok(context, id)
        return parsed
    }

    override suspend fun minCents(context: Context): Int? = http.call(context, buyerClient, Request.Builder().url(BASE + "settings/public")
        .header("Accept", "application/json").header("User-Agent", BROWSER_UA).build())?.let(BuyerParsers::buchlandoMinCents)
}

object BuchmaxeBuyer : BuyerSource {
    override val id = "buchmaxe"; override val label = "Buchmaxe"; override val prefKey = "buyer_buchmaxe"; override val batch = 50
    private val http = BuyerHttp(id, maxCalls = 10, gapMillis = 8_000L)
    private const val URL = "https://www.buchmaxe.de/de/Batchabfrage.aspx"
    override fun pausedUntil(context: Context) = http.pausedUntil(context)

    /** The regular batch form: load it (session cookie only in memory for this call), then post the ISBN list. */
    override suspend fun offers(context: Context, isbns: List<String>): Map<String, Rebuy.Offer>? {
        val jar = object : okhttp3.CookieJar {
            private val cookies = mutableListOf<okhttp3.Cookie>()
            override fun saveFromResponse(url: okhttp3.HttpUrl, cookies: List<okhttp3.Cookie>) { this.cookies += cookies }
            override fun loadForRequest(url: okhttp3.HttpUrl) = cookies.filter { it.matches(url) }
        }
        val client = buyerClient.newBuilder().cookieJar(jar).build()
        val form = http.call(context, client, Request.Builder().url(URL).header("User-Agent", BROWSER_UA).build()) ?: return null
        val fields = BuyerParsers.buchmaxeForm(form, isbns) ?: throw http.stop(context, "Formular nicht gefunden")
        val body = FormBody.Builder().apply { fields.forEach { (k, v) -> add(k, v) } }.build()
        val result = http.call(context, client, Request.Builder().url(URL).header("User-Agent", BROWSER_UA).header("Referer", URL).post(body).build())
            ?: return null
        val parsed = BuyerParsers.buchmaxe(result, isbns) ?: throw http.stop(context, "Antwort nicht lesbar")
        SourceGuard.ok(context, id)
        return parsed
    }
}

/** Werzahltmehr compares many buyers at once; its run is special (see BooklookerRefresh), this entry is the switch. */
object WerzahltmehrBuyer : BuyerSource {
    override val id = WerzahltmehrSource.ID; override val label = "Werzahltmehr (ZOXS u. a.)"; override val prefKey = "buyer_werzahltmehr"; override val batch = 20
    override fun pausedUntil(context: Context) = WerzahltmehrSource.pausedUntil(context)
    override suspend fun offers(context: Context, isbns: List<String>): Map<String, Rebuy.Offer>? = null
    /** Buyers reached through Werzahltmehr are stored as "wzm-<slug>". */
    fun sourceOf(slug: String) = "wzm-$slug"
}

object Buyers {
    val all: List<BuyerSource> = listOf(RebuyBuyer, StudibuchBuyer, BuchlandoBuyer, BuchmaxeBuyer, WerzahltmehrBuyer, KleinanzeigenSource, BuonoSource, BookbotSource)
    val sourceIds get() = all.map { it.id }
    fun label(id: String) = all.firstOrNull { it.id == id }?.label ?: id
}
