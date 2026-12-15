package de.buchradar.app

import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import de.buchradar.app.access.AccessKeys
import de.buchradar.app.network.BooklookerSource
import de.buchradar.app.network.BookbotSource
import de.buchradar.app.network.BuonoSource
import de.buchradar.app.network.Buyers
import de.buchradar.app.network.EbayPriceSource
import de.buchradar.app.network.KleinanzeigenSource
import de.buchradar.app.network.MomoxCatalog
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * One real request per data source from the phone, in the separate test app with its own empty data (never against
 * the real app). Opt-in, because it reaches the live services:
 *
 *   adb shell am instrument -w -e class de.buchradar.app.SourcesLiveTest -e sourcesLive true \
 *     de.buchradar.app.devicetest.test/androidx.test.runner.AndroidJUnitRunner
 *
 * Results go to logcat (tag BuchRadar.Sources): source, outcome, duration; never a key.
 */
class SourcesLiveTest {
    private val isbn = "9783551354013"
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun everySourceAnswers() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("sourcesLive") == "true")
        AccessKeys.init(context)
        val checks = mutableListOf<Pair<String, suspend () -> Any?>>(
            "momox" to { MomoxCatalog.check(isbn).let { "${it.status} ${it.priceCents}" } },
            "booklooker" to { BooklookerSource.overview(context, isbn)?.let { if (it.value != null) "${it.value}" else "Fehler ${it.failure}" } },
            "ebay" to { EbayPriceSource.forApp(context).summary(isbn, "Harry Potter und der Stein der Weisen", "J. K. Rowling") },
            "kleinanzeigen" to { KleinanzeigenSource.search(context, isbn, isbn, "Harry Potter und der Stein der Weisen", "Rowling") },
            "buono" to { BuonoSource.lookup(context, isbn)?.size?.let { "$it Angebote" } },
            "bookbot" to { BookbotSource.estimate(context, isbn) })
        Buyers.all.filter { it !== KleinanzeigenSource && it !== BuonoSource && it !== BookbotSource }.forEach { buyer ->
            checks += buyer.id to { buyer.offers(context, listOf(isbn))?.get(isbn) }
        }
        val failed = mutableListOf<String>()
        for ((id, check) in checks) {
            val started = System.currentTimeMillis()
            // null: not set up, opt-in off, paused or no request made (e.g. Werzahltmehr without its own query): not "OK".
            val outcome = try { check()?.let { "OK $it" } ?: "OHNE ABRUF/ANTWORT" }
                catch (error: kotlinx.coroutines.CancellationException) { throw error }
                catch (error: Exception) { failed += id; "FEHLER ${error.javaClass.simpleName}" + ((error as? retrofit2.HttpException)?.let { " HTTP ${it.code()}" } ?: "") }
            Log.i("BuchRadar.Sources", "$id: $outcome (${System.currentTimeMillis() - started} ms)")
        }
        org.junit.Assert.assertTrue("Fehler bei: $failed", failed.isEmpty())
    }
}
