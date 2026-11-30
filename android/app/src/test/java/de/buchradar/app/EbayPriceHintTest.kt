package de.buchradar.app

import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import de.buchradar.app.network.EbayApi
import de.buchradar.app.network.EbayPriceHint
import de.buchradar.app.network.EbayPriceSource
import de.buchradar.app.network.EbaySearch
import de.buchradar.app.network.EbayToken
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EbayPriceHintTest {
    private val sample: EbaySearch = Moshi.Builder().add(KotlinJsonAdapterFactory()).build().adapter(EbaySearch::class.java)
        .fromJson(javaClass.classLoader!!.getResource("ebay-search-sample.json")!!.readText())!!

    private class FakeApi(val result: EbaySearch) : EbayApi {
        var searches = 0; var tokens = 0
        override suspend fun token(basic: String, grant: String, scope: String): EbayToken { tokens++; return EbayToken("t", 7200) }
        override suspend fun search(bearer: String, gtin: String, filter: String, limit: Int, marketplace: String): EbaySearch { searches++; return result }
    }

    @Test fun outlierAndForeignCurrencyAreIgnored() = runBlocking {
        val api = FakeApi(sample)
        val summary = EbayPriceSource("app", "cert", lazy { api }).summary("9780140328721")!!
        assertEquals(6, summary.count) // 120 € outlier, the lot and the GBP offer are left out
        assertEquals(790, summary.medianCents)
        assertTrue(summary.lowCents in 720..760)
    }

    @Test fun hintNamesLowerQuartileOnlyWithAClearGap() {
        val summary = EbayPriceHint.Summary(6, 1_250, 1_600, 1_400)
        assertEquals("Bei eBay gebraucht 6 Angebote ab etwa 12 € (Angebotspreise). Woanders anbieten lohnt sich vielleicht.",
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
        assertNull(EbayPriceSource("", "", lazy { api }).summary("9780140328721"))
        assertEquals(0, api.searches + api.tokens)
    }

    @Test fun cachedForSevenDays() = runBlocking {
        val api = FakeApi(sample)
        var clock = 1_000_000_000_000L
        val store = mutableMapOf<String, Pair<Long, EbayPriceHint.Summary?>>()
        val cache = object : EbayPriceSource.SummaryCache {
            override fun get(isbn: String) = store[isbn]
            override fun put(isbn: String, at: Long, summary: EbayPriceHint.Summary?) { store[isbn] = at to summary }
        }
        val source = EbayPriceSource("app", "cert", lazy { api }, cache, now = { clock })
        source.summary("9780140328721"); clock += 6L * 86_400_000; source.summary("9780140328721")
        assertEquals(1, api.searches)
        clock += 2L * 86_400_000; source.summary("9780140328721")
        assertEquals(2, api.searches)
    }

    @Test fun askOnlyForIsbnBooksWithoutGoodOffer() {
        assertTrue(EbayPriceHint.worthAsking(true, null))
        assertTrue(EbayPriceHint.worthAsking(true, 150))
        assertTrue(!EbayPriceHint.worthAsking(true, 500))
        assertTrue(!EbayPriceHint.worthAsking(false, null))
    }
}
