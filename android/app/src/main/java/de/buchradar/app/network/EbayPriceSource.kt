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
import kotlin.math.roundToInt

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
    private val guard: Guard = Guard.None
) {
    val enabled get() = appId.isNotBlank() && certId.isNotBlank()
    private val tokenLock = Mutex()
    private var token: String? = null
    private var tokenUntil = 0L

    /** Source health and pauses; [fail] returns the exception that ends the current run (a [SourceStop] in the app). */
    interface Guard {
        fun ok()
        fun fail(kind: SourceBackoff.Kind, text: String, retryAfterSeconds: Long? = null): Exception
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
            val retryAfter = error.response()?.headers()?.get("Retry-After")?.toLongOrNull()
            throw guard.fail(de.buchradar.app.network.SourceGuard.kindOfHttp(code), de.buchradar.app.SourceHealth.kindOfHttp(code), retryAfter)
        } catch (error: IOException) {
            throw guard.fail(SourceBackoff.Kind.TRANSIENT, de.buchradar.app.SourceHealth.kind(error))
        } catch (error: com.squareup.moshi.JsonDataException) {
            throw guard.fail(SourceBackoff.Kind.FORMAT, "Antwort unlesbar")
        }
        guard.ok()
        return result
    }

    /** One search with a valid token; a 401 drops the token and tries once more with a new one. */
    private suspend fun search(call: suspend (bearer: String) -> EbaySearch): List<EbayItem> {
        val first = try { call("Bearer " + bearer()) } catch (error: HttpException) {
            if (error.code() != 401) throw error
            tokenLock.withLock { token = null; tokenUntil = 0 }
            call("Bearer " + bearer())
        }
        return first.itemSummaries.orEmpty()
    }

    private suspend fun bearer(): String = tokenLock.withLock {
        token?.takeIf { now() < tokenUntil }?.let { return@withLock it }
        val fresh = api.value.token(Credentials.basic(appId, certId))
        token = fresh.access_token
        tokenUntil = now() + (fresh.expires_in - 300).coerceAtLeast(60) * 1000
        fresh.access_token
    }

    companion object {
        /** Price plus shipping in cents for comparable fixed-price offers in euro; offers without a known shipping cost count with the price alone. */
        fun prices(items: List<EbayItem>): List<Int> = items
            .filter { it.price?.currency == "EUR" && (it.buyingOptions == null || "FIXED_PRICE" in it.buyingOptions) }
            .filter { it.itemLocation?.country == null || it.itemLocation.country == "DE" }
            .mapNotNull { item ->
                val price = cents(item.price) ?: return@mapNotNull null
                val shipping = item.shippingOptions?.firstOrNull()?.shippingCost?.takeIf { it.currency == "EUR" }?.let(::cents) ?: 0
                price + shipping
            }

        private fun cents(price: EbayPrice?): Int? = price?.value?.toBigDecimalOrNull()?.movePointRight(2)?.toDouble()?.roundToInt()

        /** "title surname" for the title search, or null when one of them is missing (then nothing would match anyway). */
        fun titleQuery(title: String?, author: String?): String? {
            val surname = EbayPriceHint.surname(author) ?: return null
            val shortTitle = title?.substringBefore(':')?.substringBefore(" - ")?.trim()?.takeIf { it.length >= 3 } ?: return null
            return Normalizer.normalize("$shortTitle $surname", Normalizer.Form.NFC).lowercase(Locale.GERMANY).take(100)
        }

        fun forApp(context: Context): EbayPriceSource {
            de.buchradar.app.access.AccessKeys.init(context)
            // Up to 0.16 summaries were kept in their own file for 7 days; the check history replaces it.
            context.applicationContext.deleteSharedPreferences("buchradar_ebay_cache")
            return EbayPriceSource(de.buchradar.app.access.AccessKeys.get(de.buchradar.app.access.Access.EBAY_APP_ID),
                de.buchradar.app.access.AccessKeys.get(de.buchradar.app.access.Access.EBAY_CERT_ID),
                guard = object : Guard {
                    override fun ok() = SourceGuard.ok(context, ID)
                    override fun fail(kind: SourceBackoff.Kind, text: String, retryAfterSeconds: Long?) =
                        SourceGuard.fail(context, ID, kind, text, retryAfterSeconds)
                })
        }

        const val ID = "ebay"
        /** Stored in [de.buchradar.app.data.CheckHistory.detail] when the price comes from the title search. */
        const val DETAIL_BY_TITLE = "title"
    }
}
