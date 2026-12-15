package de.buchradar.app.access

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Outcome of a short connection test; never carries the tested value. */
enum class AccessCheckResult(val text: String) {
    WORKS("funktioniert"),
    REJECTED("abgelehnt"),
    NO_CONNECTION("keine Verbindung"),
    MISSING("nicht eingerichtet"),
    UNCLEAR("Antwort unklar"),
}

/** One small real request per source, with the value that currently applies. */
object AccessCheck {
    /** A widely sold paperback; only the answer code matters. */
    const val SAMPLE_ISBN = "9783551354013"

    private val client by lazy {
        OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build()
    }

    /** Maps an HTTP answer to a result; [rejectCodes] are the codes a source uses for an unknown value. */
    fun fromHttp(code: Int, rejectCodes: Set<Int> = setOf(400, 401, 403)): AccessCheckResult = when {
        code in 200..299 -> AccessCheckResult.WORKS
        code in rejectCodes -> AccessCheckResult.REJECTED
        else -> AccessCheckResult.UNCLEAR
    }

    private val answerAdapter by lazy {
        Moshi.Builder().build().adapter<Map<String, Any?>>(Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java))
    }

    /** booklooker answers 200 with status OK/NOK in the body. */
    fun fromBooklooker(code: Int, body: String?): AccessCheckResult {
        if (code !in 200..299) return fromHttp(code)
        val json = runCatching { answerAdapter.fromJson(body.orEmpty()) }.getOrNull() ?: return AccessCheckResult.UNCLEAR
        return when (json["status"]) {
            "OK" -> AccessCheckResult.WORKS
            "NOK" -> when (json["returnValue"]) {
                "AUTHENTICATION_FAILED", "API_KEY_MISSING" -> AccessCheckResult.REJECTED
                else -> AccessCheckResult.UNCLEAR
            }
            else -> AccessCheckResult.UNCLEAR
        }
    }

    suspend fun run(access: Access): AccessCheckResult = withContext(Dispatchers.IO) {
        if (access == Access.EBAY_APP_ID || access == Access.EBAY_CERT_ID) return@withContext ebay()
        val request = request(access) ?: return@withContext AccessCheckResult.MISSING
        try {
            client.newCall(request).execute().use { response ->
                when (access) {
                    Access.BOOKLOOKER -> fromBooklooker(response.code, response.body?.string()?.take(2_000))
                    else -> fromHttp(response.code)
                }
            }
        } catch (_: IOException) {
            AccessCheckResult.NO_CONNECTION
        }
    }

    /** eBay: the token alone proves little (the Browse API needs its own release), so the test also searches one ISBN. */
    private fun ebay(): AccessCheckResult {
        val token = request(Access.EBAY_APP_ID) ?: return AccessCheckResult.MISSING
        return try {
            val bearer = client.newCall(token).execute().use { response ->
                if (!response.isSuccessful) return fromHttp(response.code)
                runCatching { answerAdapter.fromJson(response.body?.string().orEmpty())?.get("access_token") as? String }.getOrNull()
                    ?: return AccessCheckResult.UNCLEAR
            }
            val url = "https://api.ebay.com/buy/browse/v1/item_summary/search".toHttpUrl().newBuilder()
                .addQueryParameter("gtin", SAMPLE_ISBN).addQueryParameter("limit", "1").build()
            client.newCall(Request.Builder().url(url).header("Authorization", "Bearer $bearer")
                .header("X-EBAY-C-MARKETPLACE-ID", "EBAY_DE").build()).execute().use { response ->
                    if (!response.isSuccessful) return fromHttp(response.code)
                    // Like the regular check: only a real search answer (with its total) counts as working.
                    val json = runCatching { answerAdapter.fromJson(response.body?.string().orEmpty()) }.getOrNull()
                    val total = (json?.get("total") as? Number)?.toDouble()
                    val items = json?.get("itemSummaries") as? List<*>
                    val valid = total != null && total >= 0 && total <= Int.MAX_VALUE && total % 1.0 == 0.0 && (total == 0.0 || !items.isNullOrEmpty()) &&
                        items.orEmpty().all { item -> (item as? Map<*, *>)?.get("price").let { p -> p is Map<*, *> &&
                            de.buchradar.app.network.EbayPriceSource.validAmount(de.buchradar.app.network.EbayPrice(p["value"]?.toString(), p["currency"]?.toString())) } }
                    if (valid) fromHttp(response.code) else AccessCheckResult.UNCLEAR
                }
        } catch (_: IOException) {
            AccessCheckResult.NO_CONNECTION
        }
    }

    private fun request(access: Access): Request? = when (access) {
        Access.MOMOX -> AccessKeys.get(Access.MOMOX).ifBlank { null }?.let { token ->
            Request.Builder().url("https://api.momox.de/api/v4/media/offer/?ean=$SAMPLE_ISBN")
                .header("Accept", "application/json").header("User-Agent", "momox/11.0 (Android)")
                .header("X-MARKETPLACE-ID", "momox_de").header("X-API-TOKEN", token).build()
        }
        Access.GOOGLE_BOOKS -> AccessKeys.get(Access.GOOGLE_BOOKS).ifBlank { null }?.let { key ->
            val url = "https://www.googleapis.com/books/v1/volumes".toHttpUrl().newBuilder()
                .addQueryParameter("q", "isbn:$SAMPLE_ISBN").addQueryParameter("key", key).build()
            Request.Builder().url(url).build()
        }
        Access.EBAY_APP_ID, Access.EBAY_CERT_ID -> {
            val appId = AccessKeys.get(Access.EBAY_APP_ID)
            val certId = AccessKeys.get(Access.EBAY_CERT_ID)
            val basic = okhttp3.Credentials.basic(appId, certId)
            if (appId.isBlank() || certId.isBlank()) null
            else Request.Builder().url("https://api.ebay.com/identity/v1/oauth2/token")
                .header("Authorization", basic)
                .post(FormBody.Builder().add("grant_type", "client_credentials")
                    .add("scope", "https://api.ebay.com/oauth/api_scope").build())
                .build()
        }
        Access.BOOKLOOKER -> AccessKeys.get(Access.BOOKLOOKER).ifBlank { null }?.let { key ->
            val url = "https://api.booklooker.de/2.0/authenticate".toHttpUrl().newBuilder()
                .addQueryParameter("apiKey", key).build()
            Request.Builder().url(url).post(ByteArray(0).toRequestBody()).build()
        }
    }
}
