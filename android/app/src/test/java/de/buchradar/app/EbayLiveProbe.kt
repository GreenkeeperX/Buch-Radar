package de.buchradar.app

import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import okhttp3.Credentials
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Live check of the eBay Browse API with the keys of a private build (never part of the normal test run):
 *
 *   EBAY_LIVE_TEST=1 ./gradlew testDebugUnitTest --tests '*EbayLiveProbe*'
 *
 * Writes counts, prices, shipping, conditions and titles to app/build/ebay-live.txt; never a key or token.
 */
class EbayLiveProbe {
    private val client = OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS).build()
    private val map = Moshi.Builder().build().adapter<Map<String, Any?>>(Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java))
    private val out = StringBuilder()

    private val isbns = listOf(
        "9783257229530", // Schlink, Der Vorleser (Diogenes TB)
        "9783551354013", // Harry Potter und der Stein der Weisen (TB)
        "9783596164530", // Schätzing, Der Schwarm
        "9783423214124", // dtv-Taschenbuch
        "9783446235717", // Hanser, gebunden
        "9783499255632", // rororo
        "9783406592768", // C.H. Beck, Sachbuch
        "9783150000014"  // Reclam, alt
    )

    @Test fun probe() {
        assumeTrue(System.getenv("EBAY_LIVE_TEST") == "1")
        assumeTrue(BuildConfig.EBAY_APP_ID.isNotBlank() && BuildConfig.EBAY_CERT_ID.isNotBlank())
        val token = token() ?: run { save(); org.junit.Assert.fail("Token abgelehnt"); return }
        rateLimits(token)
        isbns.forEach { search(token, "gtin" to it, used = true) }
        search(token, "gtin" to isbns[0], used = false)
        search(token, "q" to "Der Vorleser Schlink", used = true, category = "267")
        search(token, "q" to "Der Schwarm Schätzing Taschenbuch", used = true, category = "267")
        appPath()
        save()
        org.junit.Assert.assertEquals("Fehlgeschlagene Abrufe, siehe build/ebay-live.txt", 0, failures)
    }
    private var failures = 0

    private fun token(): String? {
        val started = System.currentTimeMillis()
        val basic = Credentials.basic(BuildConfig.EBAY_APP_ID, BuildConfig.EBAY_CERT_ID)
        val request = Request.Builder().url("https://api.ebay.com/identity/v1/oauth2/token")
            .header("Authorization", basic)
            .post(FormBody.Builder().add("grant_type", "client_credentials").add("scope", "https://api.ebay.com/oauth/api_scope").build()).build()
        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            out.appendLine("Token: HTTP ${response.code} in ${System.currentTimeMillis() - started} ms")
            if (!response.isSuccessful) { failures++; out.appendLine("  Fehler HTTP ${response.code} (Antworttext nicht protokolliert)"); return null }
            val json = map.fromJson(body)!!
            out.appendLine("  expires_in=${json["expires_in"]} token_type=${json["token_type"]}")
            return json["access_token"] as String
        }
    }

    private fun rateLimits(token: String) {
        val url = "https://api.ebay.com/developer/analytics/v1_beta/rate_limit/".toHttpUrl().newBuilder()
            .addQueryParameter("api_context", "buy").addQueryParameter("api_name", "browse").build()
        client.newCall(Request.Builder().url(url).header("Authorization", "Bearer $token").build()).execute().use { response ->
            val body = response.body?.string().orEmpty()
            out.appendLine("Rate-Limits: HTTP ${response.code}")
            if (!response.isSuccessful) { failures++; out.appendLine("  Fehler HTTP ${response.code} (Antworttext nicht protokolliert)"); return }
            @Suppress("UNCHECKED_CAST")
            (map.fromJson(body)!!["rateLimits"] as? List<Map<String, Any?>>).orEmpty().forEach { api ->
                (api["resources"] as? List<Map<String, Any?>>).orEmpty().forEach { r ->
                    (r["rates"] as? List<Map<String, Any?>>).orEmpty().forEach { rate ->
                        out.appendLine("  ${api["apiName"]} ${r["name"]}: limit=${rate["limit"]} remaining=${rate["remaining"]} window=${rate["timeWindow"]}s reset=${rate["reset"]}")
                    }
                }
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun search(token: String, query: Pair<String, String>, used: Boolean, category: String? = null) {
        val url = "https://api.ebay.com/buy/browse/v1/item_summary/search".toHttpUrl().newBuilder()
            .addQueryParameter(query.first, query.second).addQueryParameter("limit", "50")
            .apply { if (used) addQueryParameter("filter", "conditions:{USED}") }
            .apply { category?.let { addQueryParameter("category_ids", it) } }.build()
        val started = System.currentTimeMillis()
        val request = Request.Builder().url(url).header("Authorization", "Bearer $token")
            .header("X-EBAY-C-MARKETPLACE-ID", "EBAY_DE").header("X-EBAY-C-ENDUSERCTX", "contextualLocation=country%3DDE").build()
        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            out.appendLine()
            out.appendLine("Suche ${query.first}=${query.second}${if (used) " gebraucht" else " alle"}${category?.let { " Kat. $it" } ?: ""}: HTTP ${response.code} in ${System.currentTimeMillis() - started} ms")
            if (!response.isSuccessful) { failures++; out.appendLine("  Fehler HTTP ${response.code} (Antworttext nicht protokolliert)"); return }
            val json = map.fromJson(body)!!
            val items = (json["itemSummaries"] as? List<Map<String, Any?>>).orEmpty()
            out.appendLine("  total=${json["total"]} geliefert=${items.size} warnungen=${(json["warnings"] as? List<*>)?.size ?: 0}")
            items.forEach { item ->
                val price = item["price"] as? Map<String, Any?>
                val ship = (item["shippingOptions"] as? List<Map<String, Any?>>)?.firstOrNull()
                val shipCost = ship?.get("shippingCost") as? Map<String, Any?>
                val location = (item["itemLocation"] as? Map<String, Any?>)?.get("country")
                val buying = (item["buyingOptions"] as? List<*>)?.joinToString("+")
                out.appendLine("  ${price?.get("value")} ${price?.get("currency")} | Versand ${shipCost?.get("value") ?: "–"} ${shipCost?.get("currency") ?: ""} ${ship?.get("shippingCostType") ?: ""}" +
                    " | ${item["condition"]} (${item["conditionId"]}) | $buying | $location | ${item["title"].toString().take(70)}")
            }
        }
    }

    /** The app's own code path: one summary per book, as the regular check stores it. */
    private fun appPath() = kotlinx.coroutines.runBlocking {
        val source = de.buchradar.app.network.EbayPriceSource(BuildConfig.EBAY_APP_ID, BuildConfig.EBAY_CERT_ID)
        out.appendLine(); out.appendLine("App-Pfad (Preis mit Versand, unteres Quartil):")
        listOf(Triple(isbns[0], "Der Vorleser", "Bernhard Schlink"), Triple(isbns[1], "Harry Potter und der Stein der Weisen", "J. K. Rowling"),
            Triple(isbns[2], "Der Schwarm", "Frank Schätzing"), Triple(isbns[3], "Der kleine Hobbit", "J. R. R. Tolkien"),
            Triple(isbns[4], "Die Vermessung der Welt", "Daniel Kehlmann"), Triple(isbns[5], "Tschick", "Wolfgang Herrndorf"),
            Triple(isbns[6], "Eine kurze Geschichte der Zeit", "Stephen Hawking"), Triple(isbns[7], "Faust", "Goethe")
        ).forEach { (isbn, title, author) ->
            val started = System.currentTimeMillis()
            val s = runCatching { source.summary(isbn, title, author) }
            if (s.isFailure) failures++
            out.appendLine("  $isbn $title: ${s.getOrNull() ?: s.exceptionOrNull()?.javaClass?.simpleName ?: "keine Angebote"} " +
                "→ ${de.buchradar.app.network.EbayPriceHint.hint(s.getOrNull(), null)} (${System.currentTimeMillis() - started} ms)")
        }
    }

    private fun save() {
        File("build/ebay-live.txt").writeText(out.toString())
    }
}
