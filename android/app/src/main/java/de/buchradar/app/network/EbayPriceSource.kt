package de.buchradar.app.network

import android.content.Context
import android.util.Base64
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import retrofit2.http.Field
import retrofit2.http.FormUrlEncoded
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Query

data class EbayToken(val access_token: String, val expires_in: Long)
data class EbayPrice(val value: String?, val currency: String?)
data class EbayItem(val price: EbayPrice?, val condition: String?, val title: String? = null)
data class EbaySearch(val itemSummaries: List<EbayItem>?)

interface EbayApi {
    @FormUrlEncoded
    @POST("identity/v1/oauth2/token")
    suspend fun token(@Header("Authorization") basic: String, @Field("grant_type") grant: String = "client_credentials",
                      @Field("scope") scope: String = "https://api.ebay.com/oauth/api_scope"): EbayToken

    @GET("buy/browse/v1/item_summary/search")
    suspend fun search(@Header("Authorization") bearer: String, @Query("gtin") gtin: String,
                       @Query("filter") filter: String = "conditions:{USED}", @Query("limit") limit: Int = 50,
                       @Header("X-EBAY-C-MARKETPLACE-ID") marketplace: String = "EBAY_DE"): EbaySearch
}

/**
 * eBay asking prices for one ISBN-13 (Browse API, used, EBAY_DE). Off without an app id and cert id: then it
 * makes no network calls at all. Summaries (no listings, no titles) are cached for 7 days.
 */
class EbayPriceSource(
    private val appId: String,
    private val certId: String,
    private val api: Lazy<EbayApi> = lazy {
        Retrofit.Builder().baseUrl("https://api.ebay.com/")
            .addConverterFactory(MoshiConverterFactory.create(Moshi.Builder().add(KotlinJsonAdapterFactory()).build()))
            .build().create(EbayApi::class.java)
    },
    private val cache: SummaryCache = SummaryCache.None,
    private val now: () -> Long = System::currentTimeMillis,
    /** Called after each real request: null on success, otherwise the error (or null error with timeout text). */
    private val health: (ok: Boolean, failure: Throwable?) -> Unit = { _, _ -> }
) {
    val enabled get() = appId.isNotBlank() && certId.isNotBlank()
    private var token: String? = null
    private var tokenUntil = 0L

    interface SummaryCache {
        fun get(isbn: String): Pair<Long, EbayPriceHint.Summary?>?
        fun put(isbn: String, at: Long, summary: EbayPriceHint.Summary?)
        object None : SummaryCache {
            override fun get(isbn: String) = null
            override fun put(isbn: String, at: Long, summary: EbayPriceHint.Summary?) = Unit
        }
    }

    /** Summary of used-book asking prices in euro, or null when off, unknown or unavailable. Cancellation propagates. */
    suspend fun summary(isbn13: String, fresh: Boolean = false): EbayPriceHint.Summary? {
        if (!enabled) return null
        if (!fresh) cache.get(isbn13)?.let { (at, summary) -> if (now() - at < CACHE_MILLIS) return summary }
        val prices = try {
            withContext(Dispatchers.IO) {
                withTimeoutOrNull(10_000) {
                    val bearer = "Bearer " + bearer()
                    api.value.search(bearer, isbn13).itemSummaries.orEmpty()
                        .filter { it.price?.currency == "EUR" && !EbayPriceHint.isLot(it.title) }
                        .mapNotNull { it.price?.value?.toDoubleOrNull()?.let { euro -> (euro * 100).toInt() } }
                }
            }
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            health(false, error)
            throw error
        }
        if (prices == null) { health(false, null); return null }
        health(true, null)
        val summary = EbayPriceHint.summarize(prices)
        cache.put(isbn13, now(), summary)
        return summary
    }

    private suspend fun bearer(): String {
        token?.takeIf { now() < tokenUntil }?.let { return it }
        val basic = "Basic " + Base64.encodeToString("$appId:$certId".toByteArray(), Base64.NO_WRAP)
        val fresh = api.value.token(basic)
        token = fresh.access_token
        tokenUntil = now() + (fresh.expires_in - 60) * 1000
        return fresh.access_token
    }

    companion object {
        const val CACHE_MILLIS = 7L * 24 * 60 * 60 * 1000

        fun forApp(context: Context): EbayPriceSource {
            val prefs = context.applicationContext.getSharedPreferences("buchradar_ebay_cache", Context.MODE_PRIVATE)
            de.buchradar.app.access.AccessKeys.init(context)
            return EbayPriceSource(de.buchradar.app.access.AccessKeys.get(de.buchradar.app.access.Access.EBAY_APP_ID),
                de.buchradar.app.access.AccessKeys.get(de.buchradar.app.access.Access.EBAY_CERT_ID),
                cache = object : SummaryCache {
                    override fun get(isbn: String): Pair<Long, EbayPriceHint.Summary?>? {
                        val raw = prefs.getString(isbn, null) ?: return null
                        val parts = raw.split('|').map { it.toLongOrNull() }
                        val at = parts.getOrNull(0) ?: return null
                        if (parts.size < 5 || parts[1] == null) return at to null
                        return at to EbayPriceHint.Summary(parts[1]!!.toInt(), parts[2]!!.toInt(), parts[3]!!.toInt(), parts[4]!!.toInt())
                    }
                    override fun put(isbn: String, at: Long, summary: EbayPriceHint.Summary?) {
                        prefs.edit().putString(isbn, summary?.let { "$at|${it.count}|${it.lowCents}|${it.highCents}|${it.medianCents}" } ?: "$at").apply()
                    }
                },
                health = { ok, error ->
                    if (ok) de.buchradar.app.SourceHealth.success(context, "ebay")
                    else de.buchradar.app.SourceHealth.failure(context, "ebay", error?.let(de.buchradar.app.SourceHealth::kind) ?: "Zeitüberschreitung")
                })
        }
    }
}
