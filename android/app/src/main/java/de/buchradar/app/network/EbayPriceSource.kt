package de.buchradar.app.network

import android.content.Context
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import de.buchradar.app.domain.SourceBackoff
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.OkHttpClient
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import retrofit2.http.Field
import retrofit2.http.FormUrlEncoded
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Query
import java.io.IOException
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.TimeUnit

data class EbayToken(val access_token: String, val expires_in: Long)
data class EbayPrice(val value: String?, val currency: String?)
data class EbayShipping(val shippingCost: EbayPrice? = null, val shippingCostType: String? = null)
data class EbayLocation(val country: String? = null)
data class EbayItem(
    val price: EbayPrice?, val condition: String?, val title: String? = null,
    val shippingOptions: List<EbayShipping>? = null, val buyingOptions: List<String>? = null, val itemLocation: EbayLocation? = null
)
data class EbaySearch(val itemSummaries: List<EbayItem>?, val total: Int? = null)

interface EbayApi {
    @FormUrlEncoded
    @POST("identity/v1/oauth2/token")
    suspend fun token(@Header("Authorization") basic: String, @Field("grant_type") grant: String = "client_credentials",
                      @Field("scope") scope: String = "https://api.ebay.com/oauth/api_scope"): EbayToken

    /** Either [gtin] (exact ISBN) or [q] with [categoryIds] (title search); the other stays null and is left out. */
    @GET("buy/browse/v1/item_summary/search")
    suspend fun search(@Header("Authorization") bearer: String, @Query("gtin") gtin: String?, @Query("q") q: String? = null,
                       @Query("category_ids") categoryIds: String? = null, @Query("filter") filter: String = FILTER,
                       @Query("limit") limit: Int = 50, @Header("X-EBAY-C-MARKETPLACE-ID") marketplace: String = "EBAY_DE",
                       @Header("X-EBAY-C-ENDUSERCTX") context: String = "contextualLocation=country%3DDE"): EbaySearch

    companion object {
        /** Used books with a fixed price from sellers in Germany: auctions show the current bid, not an asking price. */
        const val FILTER = "conditions:{USED},buyingOptions:{FIXED_PRICE},itemLocationCountry:DE"
        /** "Bücher & Zeitschriften" on ebay.de; keeps the title search away from films, audio books on other shelves, posters. */
        const val BOOKS_CATEGORY = "267"
    }
}

/**
 * eBay asking prices for one ISBN-13 (Browse API, Production, EBAY_DE, used, fixed price, sellers in Germany), as
 * price plus shipping. Off without an app id and cert id: then it makes no network calls at all. Without usable
 * offers for the exact ISBN it searches by title and author once; such a summary is marked [EbayPriceHint.Summary.byTitle]
 * because the edition is not certainly the same. Nothing is cached here: the regular check stores each result in the
 * check history like the other marketplaces (only ISBN, price, number of offers and date; no sellers, no listings).
 */
class EbayPriceSource(
    private val appId: String,
    private val certId: String,
    private val api: Lazy<EbayApi> = lazy {
        val client = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS).build()
        Retrofit.Builder().baseUrl("https://api.ebay.com/").client(client)
            .addConverterFactory(MoshiConverterFactory.create(Moshi.Builder().add(KotlinJsonAdapterFactory()).build()))
            .build().create(EbayApi::class.java)
    },
    private val now: () -> Long = System::currentTimeMillis,
    private val guard: Guard = Guard.None,
    private val tokens: TokenCache = SHARED_TOKENS
) {
    val enabled get() = appId.isNotBlank() && certId.isNotBlank()

    /** A 200 answer that is not a Browse search result (no total, or a total without items). */
    class UnreadableAnswer : Exception("eBay: Antwort ohne Suchergebnis")
    private class PausedMeanwhile(val stop: Exception) : Exception()

    /** Source health and pauses; [fail] returns the exception that ends the current run (a [SourceStop] in the app). */
    interface Guard {
        fun ok()
        fun fail(kind: SourceBackoff.Kind, text: String, retryAfterSeconds: Long? = null): Exception
        /** The stop to throw when the source is paused right now, else null. */
        fun paused(): Exception? = null
        object None : Guard {
            override fun ok() = Unit
            override fun fail(kind: SourceBackoff.Kind, text: String, retryAfterSeconds: Long?) = IOException("ebay: $text")
        }
    }

    /**
     * Summary of used-book asking prices in euro including shipping, or null when off or nothing comparable is offered.
     * Any failure (timeout, no connection, 401 twice, 429, 5xx) throws through [guard] and is never "no offers".
     * Cancellation propagates.
     */
    suspend fun summary(isbn13: String, title: String? = null, author: String? = null): EbayPriceHint.Summary? {
        if (!enabled) return null
        val result = try {
            withContext(Dispatchers.IO) {
                EbayPriceHint.summarize(prices(search { api.value.search(it, isbn13) }.filter { !EbayPriceHint.isLot(it.title) }))
                    ?: titleQuery(title, author)?.let { q ->
                        val matches = EbayPriceHint.similar(title, author, search { api.value.search(it, null, q, EbayApi.BOOKS_CATEGORY) })
                        EbayPriceHint.summarize(prices(matches))?.copy(byTitle = true)
                    }
            }
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: HttpException) {
            val code = error.code()
            val retryAfter = retryAfterSeconds(error.response()?.headers()?.get("Retry-After"), now())
            throw guard.fail(de.buchradar.app.network.SourceGuard.kindOfHttp(code), de.buchradar.app.SourceHealth.kindOfHttp(code), retryAfter)
        } catch (error: PausedMeanwhile) {
            throw error.stop
        } catch (error: com.squareup.moshi.JsonEncodingException) { // an IOException, so before that
            throw guard.fail(SourceBackoff.Kind.FORMAT, "Antwort unlesbar")
        } catch (error: IOException) {
            throw guard.fail(SourceBackoff.Kind.TRANSIENT, de.buchradar.app.SourceHealth.kind(error))
        } catch (error: com.squareup.moshi.JsonDataException) {
            throw guard.fail(SourceBackoff.Kind.FORMAT, "Antwort unlesbar")
        } catch (error: UnreadableAnswer) {
            throw guard.fail(SourceBackoff.Kind.FORMAT, "Antwort ohne Suchergebnis")
        }
        guard.ok()
        return result
    }

    /**
     * One search with a valid token; a 401 drops exactly that token and tries once more with a new one (a second 401
     * drops the new one too). Only a real Browse answer counts: it always carries a total.
     */
    private suspend fun search(call: suspend (bearer: String) -> EbaySearch): List<EbayItem> {
        suspend fun attempt(): EbaySearch {
            // Another lookup (worker or details screen) may have hit a limit meanwhile.
            guard.paused()?.let { throw PausedMeanwhile(it) }
            val bearer = bearer()
            guard.paused()?.let { throw PausedMeanwhile(it) } // the token may have taken a while
            return try { call("Bearer $bearer") } catch (error: HttpException) {
                if (error.code() == 401) tokens.drop(cacheKey, bearer)
                throw error
            }
        }
        val answer = try { attempt() } catch (error: HttpException) { if (error.code() != 401) throw error; attempt() }
        val items = answer.itemSummaries.orEmpty()
        if (answer.total == null || answer.total < 0 || (answer.total > 0 && items.isEmpty())) throw UnreadableAnswer()
        // Every listing has a readable price; one without is a changed format, not an offer to leave out.
        if (items.any { !validAmount(it.price) }) throw UnreadableAnswer()
        return items
    }

    // The whole Basic value: kept only in memory, never logged.
    private val cacheKey get() = Credentials.basic(appId, certId)

    private suspend fun bearer(): String = tokens.get(cacheKey, now()) ?: tokens.lock.withLock {
        tokens.get(cacheKey, now())?.let { return@withLock it }
        val fresh = api.value.token(Credentials.basic(appId, certId))
        // Reuse until shortly before expiry, never beyond the lifetime eBay gave (2 h today).
        val margin = minOf(300L, fresh.expires_in / 2)
        tokens.put(cacheKey, fresh.access_token, now() + (fresh.expires_in - margin).coerceAtLeast(0) * 1000)
        fresh.access_token
    }

    /** Application tokens shared by all instances of one process (worker, details screen, short test). */
    class TokenCache {
        val lock = Mutex()
        private val tokens = java.util.concurrent.ConcurrentHashMap<String, Pair<String, Long>>()
        fun get(key: String, now: Long): String? = tokens[key]?.takeIf { now < it.second }?.first
        fun put(key: String, token: String, until: Long) { tokens[key] = token to until }
        fun drop(key: String, token: String) { tokens.computeIfPresent(key) { _, v -> if (v.first == token) null else v } }
    }

    companion object {
        val SHARED_TOKENS = TokenCache()

        private val busy = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

        /**
         * Runs [block] (lookup and storing) unless the worker or the details screen is already at this ISBN; false
         * when skipped. So an older answer can never be stored after a newer one for the same book.
         */
        suspend fun alone(isbn: String, block: suspend () -> Unit): Boolean {
            if (!busy.add(isbn)) return false
            try { block() } finally { busy.remove(isbn) }
            return true
        }

        /**
         * Price plus shipping in cents for comparable fixed-price offers in euro. An offer counts only with a known
         * shipping cost in euro (0 for free shipping); calculated or missing shipping would understate the price.
         */
        fun prices(items: List<EbayItem>): List<Int> = items
            .filter { it.price?.currency == "EUR" && (it.buyingOptions == null || "FIXED_PRICE" in it.buyingOptions) }
            .filter { it.itemLocation?.country == null || it.itemLocation.country == "DE" }
            .mapNotNull { item ->
                val price = cents(item.price)?.takeIf { it > 0 } ?: return@mapNotNull null
                // The cheapest delivery with a known euro cost (0 for free shipping).
                val shipping = item.shippingOptions.orEmpty().mapNotNull { it.shippingCost?.takeIf { c -> c.currency == "EUR" }?.let(::cents) }
                    .minOrNull() ?: return@mapNotNull null
                (price.toLong() + shipping).takeIf { it <= 10_000_00 }?.toInt()
            }

        /** Readable listing amount: a currency and a value between 0 and 100 000. */
        fun validAmount(price: EbayPrice?): Boolean = !price?.currency.isNullOrBlank() &&
            price?.value?.toBigDecimalOrNull()?.let { it.signum() >= 0 && it <= java.math.BigDecimal(100_000) } == true

        /** Euro amount in cents, rounded half up; null when unreadable or above 100 000 €. */
        private fun cents(price: EbayPrice?): Int? {
            val euro = price?.value?.toBigDecimalOrNull() ?: return null
            if (euro.signum() < 0 || euro > java.math.BigDecimal(100_000)) return null
            return runCatching { euro.setScale(2, java.math.RoundingMode.HALF_UP).movePointRight(2).intValueExact() }.getOrNull()
        }

        /** Retry-After as seconds from [now]: delay-seconds or an HTTP date; null when absent or unreadable. */
        fun retryAfterSeconds(value: String?, now: Long): Long? {
            val text = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            text.toLongOrNull()?.let { return it.coerceAtLeast(0) }
            return runCatching { java.time.ZonedDateTime.parse(text, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }
                .getOrNull()?.let { ((it - now) / 1000).coerceAtLeast(0) }
        }

        /** "title surname" for the title search, or null when one of them is missing (then nothing would match anyway). */
        fun titleQuery(title: String?, author: String?): String? {
            val surname = EbayPriceHint.surname(author) ?: return null
            val words = EbayPriceHint.titleWords(title).takeIf { it.isNotEmpty() } ?: return null
            return Normalizer.normalize((words + surname).joinToString(" "), Normalizer.Form.NFC).lowercase(Locale.GERMANY).take(100)
        }

        @Volatile private var oldCacheGone = false

        fun forApp(context: Context): EbayPriceSource {
            de.buchradar.app.access.AccessKeys.init(context)
            // Up to 0.16 summaries were kept in their own file for 7 days; the check history replaces it.
            if (!oldCacheGone) { oldCacheGone = true; context.applicationContext.deleteSharedPreferences("buchradar_ebay_cache") }
            return EbayPriceSource(de.buchradar.app.access.AccessKeys.get(de.buchradar.app.access.Access.EBAY_APP_ID),
                de.buchradar.app.access.AccessKeys.get(de.buchradar.app.access.Access.EBAY_CERT_ID),
                guard = object : Guard {
                    // An answer that was under way while another lookup hit a limit must not lift that newer pause.
                    override fun ok() = SourceGuard.okUnlessPaused(context, ID)
                    override fun paused(): Exception? = SourceGuard.pausedUntil(context, ID).let { until ->
                        if (until > System.currentTimeMillis()) SourceStop("eBay pausiert", until - System.currentTimeMillis()) else null }
                    override fun fail(kind: SourceBackoff.Kind, text: String, retryAfterSeconds: Long?) =
                        SourceGuard.fail(context, ID, kind, text, retryAfterSeconds)
                })
        }

        const val ID = "ebay"
        /** Stored in [de.buchradar.app.data.CheckHistory.detail] when the price comes from the title search. */
        const val DETAIL_BY_TITLE = "title"
    }
}
