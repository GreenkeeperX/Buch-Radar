package de.buchradar.app

import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import de.buchradar.app.domain.SourceBackoff
import de.buchradar.app.network.EbayApi
import de.buchradar.app.network.EbayItem
import de.buchradar.app.network.EbayLocation
import de.buchradar.app.network.EbayPrice
import de.buchradar.app.network.EbayPriceHint
import de.buchradar.app.network.EbayPriceSource
import de.buchradar.app.network.EbaySearch
import de.buchradar.app.network.EbayShipping
import de.buchradar.app.network.EbayToken
import kotlinx.coroutines.runBlocking
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response

class EbayPriceHintTest {
    private val sample: EbaySearch = Moshi.Builder().add(KotlinJsonAdapterFactory()).build().adapter(EbaySearch::class.java)
        .fromJson(javaClass.classLoader!!.getResource("ebay-search-sample.json")!!.readText())!!

    private class FakeApi(val result: EbaySearch, val byTitle: EbaySearch = EbaySearch(emptyList(), 0)) : EbayApi {
        var searches = 0; var tokens = 0; val queries = mutableListOf<String>(); val failures = ArrayDeque<Throwable>()
        override suspend fun token(basic: String, grant: String, scope: String): EbayToken { tokens++; return EbayToken("t$tokens", 7200) }
        override suspend fun search(bearer: String, gtin: String?, q: String?, categoryIds: String?, filter: String, limit: Int,
                                    marketplace: String, context: String): EbaySearch {
            searches++; queries += gtin ?: "q=$q"
            failures.removeFirstOrNull()?.let { throw it }
            return if (gtin != null) result else byTitle
        }
    }

    private class Failures : EbayPriceSource.Guard {
        val kinds = mutableListOf<SourceBackoff.Kind>(); var oks = 0
        override fun ok() { oks++ }
        override fun fail(kind: SourceBackoff.Kind, text: String, retryAfterSeconds: Long?): Exception { kinds += kind; return IllegalStateException(text) }
    }

    private fun http(code: Int) = HttpException(Response.error<Any>(code, "".toResponseBody()))
    private fun item(price: String, shipping: String? = null, title: String = "Der Vorleser", country: String? = "DE", options: List<String>? = listOf("FIXED_PRICE")) =
        EbayItem(EbayPrice(price, "EUR"), "Gut", title, shipping?.let { listOf(EbayShipping(EbayPrice(it, "EUR"), "FIXED")) }, options, EbayLocation(country))

    @Test fun outlierAndForeignCurrencyAreIgnored() = runBlocking {
        val api = FakeApi(sample)
        val summary = EbayPriceSource("app", "cert", lazy { api }, tokens = EbayPriceSource.TokenCache()).summary("9780140328721")!!
        assertEquals(6, summary.count) // 120 € outlier, the lot and the GBP offer are left out
        assertEquals(790, summary.medianCents)
        assertTrue(summary.lowCents in 720..760)
    }

    @Test fun hintNamesLowerQuartileOnlyWithAClearGap() {
        val summary = EbayPriceHint.Summary(6, 1_250, 1_600, 1_400)
        assertEquals("Bei eBay gebraucht 6 Angebote ab etwa 12 € mit Versand (Angebotspreise). Woanders anbieten lohnt sich vielleicht.",
            EbayPriceHint.hint(summary, null))
        assertTrue(EbayPriceHint.hint(summary, 700) != null)   // 12,50 € ≥ 7 € + 5 €
        assertNull(EbayPriceHint.hint(summary, 800))            // gap under 5 €
        assertNull(EbayPriceHint.hint(EbayPriceHint.Summary(6, 450, 600, 500), null)) // under 5 € in total
    }

    @Test fun fewOffersGiveNoPrice() {
        assertEquals("Bei eBay vereinzelt angeboten.", EbayPriceHint.hint(EbayPriceHint.summarize(listOf(900, 1200, 1500, 2000)), null))
        assertNull(EbayPriceHint.hint(EbayPriceHint.summarize(listOf(900, 1200)), 100))
    }

    @Test fun lotsAreRecognised() {
        listOf("Konvolut 5 Romane", "Bücherpaket", "Sammlung Klassiker", "Set aus 3 Bänden", "10 Bücher Krimi", "3 x Bücher")
            .forEach { assertTrue(it, EbayPriceHint.isLot(it)) }
        listOf("Der Vorleser", "Settembrini", "Das Paketboot").forEach { assertTrue(it, !EbayPriceHint.isLot(it)) }
    }

    @Test fun noOffersNoHint() = assertNull(EbayPriceHint.hint(EbayPriceHint.summarize(emptyList()), null))

    @Test fun offWithoutKeysMakesNoCalls() = runBlocking {
        val api = FakeApi(sample)
        assertNull(EbayPriceSource("", "", lazy { api }, tokens = EbayPriceSource.TokenCache()).summary("9780140328721"))
        assertEquals(0, api.searches + api.tokens)
    }

    @Test fun shippingIsAddedAndAuctionsAndForeignSellersAreLeftOut() {
        val prices = EbayPriceSource.prices(listOf(item("4.00", "1.80"), item("5.97", "0.00"), item("2.00", "3.00", options = listOf("AUCTION")),
            item("25.58", "10.95", country = "GB"), item("3.10"), item("4.004", "1.005")))
        // Without a known shipping cost an offer would look cheaper than it is; amounts round half up.
        assertEquals(listOf(580, 597, 501), prices)
        assertEquals(emptyList<Int>(), EbayPriceSource.prices(listOf(item("4.00", "-0.004"), item("1e999999", "1.00"), item("-3.00", "1.00"))))
        // The cheapest delivery with a known euro cost counts, even when the first option has none.
        val options = EbayItem(EbayPrice("4.00", "EUR"), "Gut", "Der Vorleser", listOf(EbayShipping(null, "CALCULATED"), EbayShipping(EbayPrice("2.50", "EUR"), "FIXED")),
            listOf("FIXED_PRICE"), EbayLocation("DE"))
        assertEquals(listOf(650), EbayPriceSource.prices(listOf(options)))
    }

    @Test fun unreadableAnswersAreFailuresNotNoOffers() = runBlocking {
        for (answer in listOf(EbaySearch(null, null), EbaySearch(null, 3), EbaySearch(emptyList(), 2), EbaySearch(emptyList(), -1),
                EbaySearch(listOf(item("x", "1.00")), 1), EbaySearch(listOf(item("-3.00", "1.00")), 1))) {
            val api = FakeApi(answer)
            val guard = Failures()
            try { EbayPriceSource("app", "cert", lazy { api }, guard = guard, tokens = EbayPriceSource.TokenCache()).summary("9780140328721", "Der Vorleser", "Schlink"); fail("$answer") }
            catch (expected: IllegalStateException) { }
            assertEquals(listOf(SourceBackoff.Kind.FORMAT), guard.kinds)
            assertEquals(1, api.searches) // no title search after an unreadable ISBN answer
        }
    }

    @Test fun retryAfterAsSecondsOrDate() {
        val now = 1_765_000_000_000L
        assertEquals(120L, EbayPriceSource.retryAfterSeconds("120", now))
        val date = java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME.format(java.time.Instant.ofEpochMilli(now + 72 * 3_600_000L).atZone(java.time.ZoneOffset.UTC))
        assertEquals(72 * 3600L, EbayPriceSource.retryAfterSeconds(date, now))
        assertNull(EbayPriceSource.retryAfterSeconds("bald", now))
        assertNull(EbayPriceSource.retryAfterSeconds(null, now))
    }

    @Test fun titleWordsKeepSubtitleShortWordsAndNumbers() {
        assertEquals("es king", EbayPriceSource.titleQuery("Es", "Stephen King"))
        assertEquals("die drei das gespensterschloss rohrbach", EbayPriceSource.titleQuery("Die drei ???: Das Gespensterschloss", "Christoph Rohrbach"))
        val series = listOf(item("3.00", "1.00", "Die drei ??? Das Gespensterschloss Rohrbach"), item("3.00", "1.00", "Die drei ??? Der Fluch des Rubins Rohrbach"))
        assertEquals(listOf("Die drei ??? Das Gespensterschloss Rohrbach"),
            EbayPriceHint.similar("Die drei ???: Das Gespensterschloss", "Christoph Rohrbach", series).map { it.title })
    }

    @Test fun onlyOneLookupPerIsbnAtATime() = runBlocking {
        var inner: Boolean? = null
        val outer = EbayPriceSource.alone("9783257229530") { inner = EbayPriceSource.alone("9783257229530") { } }
        assertTrue(outer); assertEquals(false, inner)
        assertTrue(EbayPriceSource.alone("9783257229530") { }) // free again afterwards, also after a failure:
        try { EbayPriceSource.alone("9783257229530") { error("x") } } catch (expected: IllegalStateException) { }
        assertTrue(EbayPriceSource.alone("9783257229530") { })
    }

    @Test fun similarEditionEndsTheExactPriceInTheChart() {
        val exact = de.buchradar.app.data.CheckHistory(isbn = "9783257229530", checkedAt = 1_000, status = "OFFERS", priceCents = 900, offers = 5,
            source = de.buchradar.app.data.CheckHistory.SOURCE_EBAY)
        val similar = exact.copy(checkedAt = 2_000, priceCents = 500, offers = 3, detail = EbayPriceSource.DETAIL_BY_TITLE)
        val ebay = priceSeries(emptyList(), listOf(exact, similar)).first { it.id == "ebay" }
        assertEquals(listOf(900, 0), ebay.points.map { it.cents })
        val few = exact.copy(checkedAt = 3_000, offers = 2)
        assertEquals(listOf(900, 0), priceSeries(emptyList(), listOf(exact, few)).first { it.id == "ebay" }.points.map { it.cents })
        assertEquals("FEW_OFFERS", de.buchradar.app.ebayStatus(few))
        assertEquals("SIMILAR_OFFERS", de.buchradar.app.ebayStatus(similar.copy(offers = 6)))
        assertEquals("OFFERS", de.buchradar.app.ebayStatus(exact))
    }

    @Test fun volumeNumbersStay() {
        val books = listOf(item("3.00", "1.00", "Die Chronik Band V Muster"), item("3.00", "1.00", "Die Chronik Band VI Muster"))
        assertEquals(listOf("Die Chronik Band V Muster"), EbayPriceHint.similar("Die Chronik: Band V", "Max Muster", books).map { it.title })
    }

    @Test fun pauseSetMeanwhileStopsBeforeTheNextRequest() = runBlocking {
        val api = FakeApi(EbaySearch(emptyList(), 0))
        val guard = object : EbayPriceSource.Guard { // another lookup hits a limit right after the ISBN search
            override fun ok() = Unit
            override fun fail(kind: SourceBackoff.Kind, text: String, retryAfterSeconds: Long?) = IllegalStateException(text)
            override fun paused(): Exception? = if (api.searches > 0) IllegalArgumentException("pausiert") else null
        }
        try { EbayPriceSource("app", "cert", lazy { api }, guard = guard, tokens = EbayPriceSource.TokenCache()).summary("9783257229530", "Der Vorleser", "Schlink"); fail() }
        catch (expected: IllegalArgumentException) { }
        assertEquals(1, api.searches) // the title search did not go out
    }

    @Test fun rejectedNewTokenIsDroppedToo() = runBlocking {
        val tokens = EbayPriceSource.TokenCache()
        val api = FakeApi(sample).apply { failures += http(401); failures += http(401) }
        try { EbayPriceSource("app", "cert", lazy { api }, guard = Failures(), tokens = tokens).summary("9780140328721"); fail() }
        catch (expected: IllegalStateException) { }
        assertEquals(2, api.tokens)
        EbayPriceSource("app", "cert", lazy { api }, tokens = tokens).summary("9780140328721")
        assertEquals(3, api.tokens) // the token eBay rejected twice is not reused
    }

    @Test fun titleSearchOnlyWithoutIsbnOffersAndMarked() = runBlocking {
        val api = FakeApi(EbaySearch(emptyList(), 0), EbaySearch(listOf(item("3.00", "1.80", "Der Vorleser Bernhard Schlink Diogenes"),
            item("1.95", "5.95", "STARK Der Vorleser Schlink Interpretationshilfe"), item("6.90", "4.50", "2xRoman Schlink Der Vorleser + Liebesfluchten"),
            item("9.00", "0.00", "Der Vorleser")), 4))
        val summary = EbayPriceSource("app", "cert", lazy { api }, tokens = EbayPriceSource.TokenCache()).summary("9783257229530", "Der Vorleser: Roman", "Bernhard Schlink")!!
        assertTrue(summary.byTitle)
        assertEquals(1, summary.count) // study aid, lot and the offer without the author's name are left out
        assertEquals(480, summary.lowCents)
        assertEquals(listOf("9783257229530", "q=der vorleser schlink"), api.queries) // "Roman" is a genre word
        assertTrue(EbayPriceHint.hint(summary, null)!!.contains("ähnlich"))
    }

    @Test fun noTitleSearchWithoutAuthor() = runBlocking {
        val api = FakeApi(EbaySearch(emptyList(), 0))
        assertNull(EbayPriceSource("app", "cert", lazy { api }, tokens = EbayPriceSource.TokenCache()).summary("9783257229530", "Der Vorleser", null))
        assertEquals(1, api.searches)
    }

    @Test fun expiredTokenIsFetchedAgainOnce() = runBlocking {
        val api = FakeApi(sample).apply { failures += http(401) }
        val guard = Failures()
        assertEquals(6, EbayPriceSource("app", "cert", lazy { api }, guard = guard, tokens = EbayPriceSource.TokenCache()).summary("9780140328721")!!.count)
        assertEquals(2, api.tokens)
        assertEquals(1, guard.oks)
    }

    @Test fun tokenIsReused() = runBlocking {
        val api = FakeApi(sample)
        val source = EbayPriceSource("app", "cert", lazy { api }, tokens = EbayPriceSource.TokenCache())
        source.summary("9780140328721"); source.summary("9780140328721")
        assertEquals(1, api.tokens)
    }

    @Test fun failuresAreNeverNoOffers() = runBlocking {
        for ((error, kind) in listOf(http(429) to SourceBackoff.Kind.RATE_LIMIT, http(503) to SourceBackoff.Kind.TRANSIENT,
            java.net.SocketTimeoutException() to SourceBackoff.Kind.TRANSIENT, http(403) to SourceBackoff.Kind.ACCESS)) {
            val api = FakeApi(sample).apply { failures += error }
            val guard = Failures()
            try { EbayPriceSource("app", "cert", lazy { api }, guard = guard, tokens = EbayPriceSource.TokenCache()).summary("9780140328721"); fail("$error") }
            catch (expected: IllegalStateException) { }
            assertEquals(listOf(kind), guard.kinds)
            assertEquals(0, guard.oks)
        }
    }

    @Test fun hintShowsDateAndShipping() {
        val text = EbayPriceHint.hint(EbayPriceHint.Summary(6, 1_250, 1_600, 1_400), null, seenAt = 1_765_000_000_000L)!!
        assertTrue(text, text.contains("mit Versand") && text.contains("Stand "))
        assertFalse(EbayPriceHint.isLot("Der Vorleser 1. Auflage"))
    }

    @Test fun askOnlyForIsbnBooksWithoutGoodOffer() {
        assertTrue(EbayPriceHint.worthAsking(true, null))
        assertTrue(EbayPriceHint.worthAsking(true, 150))
        assertTrue(!EbayPriceHint.worthAsking(true, 500))
        assertTrue(!EbayPriceHint.worthAsking(false, null))
    }
}
