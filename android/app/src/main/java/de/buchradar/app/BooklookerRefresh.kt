package de.buchradar.app

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import de.buchradar.app.access.AccessKeys
import de.buchradar.app.data.BuchRadarDatabase
import de.buchradar.app.data.CheckHistory
import de.buchradar.app.network.Booklooker
import de.buchradar.app.network.BooklookerSource
import de.buchradar.app.network.BuyerSource
import de.buchradar.app.network.Buyers
import de.buchradar.app.network.WerzahltmehrBuyer
import de.buchradar.app.network.KleinanzeigenSource
import de.buchradar.app.network.BuonoSource
import de.buchradar.app.network.BookbotSource
import de.buchradar.app.network.WerzahltmehrSource
import de.buchradar.app.network.SourceStop
import de.buchradar.app.network.SourceGuard
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

/** Daily prices from further sources for unsold books with ISBN: rebuy buy-back offers and booklooker asking prices (only with a key). */
object BooklookerRefresh {
    private const val WORK_NAME = "booklooker-refresh"

    private fun settings(context: Context) = context.applicationContext.getSharedPreferences("buchradar_settings", Context.MODE_PRIVATE)

    /** Marketplaces and the Bookbot estimate stay opt-in: their switch decides whether they are asked at all. */
    fun isOptInSource(buyer: BuyerSource) = buyer == KleinanzeigenSource || buyer == BuonoSource || buyer == BookbotSource

    /** The switch in "Ankäufer anzeigen": for buy-back buyers it only shows or hides them; prices are fetched anyway. */
    fun enabled(context: Context, buyer: BuyerSource): Boolean = settings(context).getBoolean(buyer.prefKey, false)

    /**
     * Whether a source is asked. Sending ISBNs stays opt-in: a buy-back buyer is asked only once it has been switched on
     * at least once (consent, also taken over from the switch state of earlier versions); hiding it later keeps
     * fetching, a pause in Quellen stops it. Opt-in sources are asked only while switched on.
     */
    fun fetches(context: Context, buyer: BuyerSource): Boolean {
        if (isOptInSource(buyer)) return enabled(context, buyer)
        val prefs = settings(context)
        val consent = prefs.getBoolean("fetch_consent_${buyer.id}", false) || enabled(context, buyer)
        if (consent && !prefs.getBoolean("fetch_consent_${buyer.id}", false)) prefs.edit().putBoolean("fetch_consent_${buyer.id}", true).apply()
        return consent && !prefs.getBoolean("fetch_off_${buyer.id}", false)
    }

    /** eBay and booklooker run with their access by default; switched off they are neither asked nor shown. */
    val MARKETS = listOf(CheckHistory.SOURCE_EBAY to "eBay", CheckHistory.SOURCE_BOOKLOOKER to "booklooker")
    fun marketOn(context: Context, id: String): Boolean = settings(context).getBoolean("source_$id", true)
    fun setMarket(context: Context, id: String, on: Boolean) = settings(context).edit().putBoolean("source_$id", on).apply()

    fun setFetching(context: Context, id: String, on: Boolean) = settings(context).edit().putBoolean("fetch_off_$id", !on).apply()
    fun fetchingOff(context: Context, id: String) = settings(context).getBoolean("fetch_off_$id", false)

    /** Sources whose values are shown (hidden buyers disappear everywhere; Werzahltmehr values follow both switches). */
    fun shown(context: Context, source: String): Boolean {
        if (MARKETS.any { it.first == source } && !marketOn(context, source)) return false
        val direct = source.removePrefix("wzm-")
        val buyer = Buyers.all.firstOrNull { it.id == direct }
        if (buyer != null && !enabled(context, buyer)) return false
        return !source.startsWith("wzm-") || enabled(context, WerzahltmehrBuyer)
    }

    fun anyBuyer(context: Context) = Buyers.all.any { fetches(context, it) }

    /** Minimum sale value a buyer published, in cent (for the later sales plan). */
    fun minCents(context: Context, buyerId: String): Int? =
        context.applicationContext.getSharedPreferences("buchradar_diagnostics", Context.MODE_PRIVATE).getInt("buyer_min_$buyerId", 0).takeIf { it > 0 }

    /** [now] replaces a waiting run (after "Jetzt erneut versuchen" or an app update lifted a pause). */
    /** Due interval of every source: the "Automatische Prüfung" setting (daily or weekly). */
    fun intervalMillis(context: Context): Long =
        context.applicationContext.getSharedPreferences("buchradar_settings", Context.MODE_PRIVATE).getInt("auto_check_days", 7).coerceIn(1, 30) * 86_400_000L

    private fun automatic(context: Context) =
        context.applicationContext.getSharedPreferences("buchradar_settings", Context.MODE_PRIVATE).getBoolean("auto_check", false)

    /**
     * [now]: the user asked for it (switch, retry, a check they started). Without it, nothing runs while the
     * automatic check is off.
     */
    fun schedule(context: Context, now: Boolean = false) {
        AccessKeys.init(context)
        if (!now && !automatic(context)) return
        val lifted = SourceGuard.liftFormatPausesAfterUpdate(context, SourceHealth.SOURCES.map { it.first })
        if (!(BooklookerSource.enabled() && marketOn(context, CheckHistory.SOURCE_BOOKLOOKER)) && !anyBuyer(context) &&
            !(de.buchradar.app.network.EbayPriceSource.forApp(context).enabled && marketOn(context, CheckHistory.SOURCE_EBAY))) return
        val builder = OneTimeWorkRequestBuilder<BooklookerWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 5, TimeUnit.MINUTES)
        // A run the user asked for (switch on, "Jetzt erneut versuchen") should not wait for Android's flexible scheduling.
        if ((now || lifted) && android.os.Build.VERSION.SDK_INT >= 31) builder.setExpedited(androidx.work.OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
        val request = builder.build()
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(WORK_NAME,
            if (now || lifted) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP, request)
    }

    /** Returns true when books are left for a later run. */
    suspend fun run(context: Context): Boolean {
        AccessKeys.init(context)
        SourceGuard.liftFormatPausesAfterUpdate(context, SourceHealth.SOURCES.map { it.first })
        // Early builds read Studibuch's "-1.00" (not bought) as 1 €; those rows are dropped once and fetched again.
        val diagnostics = context.applicationContext.getSharedPreferences("buchradar_diagnostics", Context.MODE_PRIVATE)
        if (!diagnostics.getBoolean("studibuch_sign_fix", false)) {
            BuchRadarDatabase.get(context).bookDao().deleteSource("studibuch")
            diagnostics.edit().putBoolean("studibuch_sign_fix", true).apply()
        }
        // Test builds of 15.12.2026 stored eBay prices with shipping; dropped once and fetched again without it.
        if (!diagnostics.getBoolean("ebay_without_shipping", false)) {
            BuchRadarDatabase.get(context).bookDao().deleteSource(CheckHistory.SOURCE_EBAY)
            diagnostics.edit().putBoolean("ebay_without_shipping", true).apply()
        }
        // Different platforms do not compete, so each source runs in its own coroutine with its own limits (gap, batch,
        // backoff stay unchanged). At most PARALLEL sources at once keeps the phone's connection calm.
        val jobs = mutableListOf<Pair<String, suspend () -> Boolean>>()
        for (buyer in Buyers.all) if (fetches(context, buyer) && buyer != WerzahltmehrBuyer && !isOptInSource(buyer))
            jobs += buyer.id to { runBuyer(context, buyer) }
        if (fetches(context, KleinanzeigenSource)) jobs += KleinanzeigenSource.id to { runKleinanzeigen(context) }
        if (fetches(context, BuonoSource)) jobs += BuonoSource.id to { runBuono(context) }
        if (fetches(context, BookbotSource)) jobs += BookbotSource.id to { runBookbot(context) }
        if (fetches(context, WerzahltmehrBuyer)) jobs += WerzahltmehrBuyer.id to { runWerzahltmehr(context) }
        if (marketOn(context, CheckHistory.SOURCE_EBAY)) jobs += CheckHistory.SOURCE_EBAY to { runEbay(context) }
        if (marketOn(context, CheckHistory.SOURCE_BOOKLOOKER)) jobs += CheckHistory.SOURCE_BOOKLOOKER to { runBooklooker(context) }
        val gate = kotlinx.coroutines.sync.Semaphore(PARALLEL)
        val started = System.currentTimeMillis()
        val left = kotlinx.coroutines.coroutineScope {
            jobs.map { (id, job) ->
                async {
                    gate.withPermit {
                        try { job() } catch (cancelled: CancellationException) { throw cancelled }
                        catch (error: Exception) { AppLog.add(context, "$id: Lauf abgebrochen (${SourceHealth.kind(error)})"); true }
                    }
                }
            }.awaitAll().any { it }
        }
        AppLog.add(context, "Weitere Quellen: Lauf in ${(System.currentTimeMillis() - started) / 1000} s" + if (left) ", Rest folgt" else "")
        return left
    }

    private const val PARALLEL = 5

    private suspend fun runBuyer(context: Context, buyer: BuyerSource): Boolean {
        if (System.currentTimeMillis() < buyer.pausedUntil(context)) return false
        val dao = BuchRadarDatabase.get(context).bookDao()
        val latest = dao.latest(buyer.id).associate { it.isbn to it.seenAt }
        val due = Booklooker.due(dao.getAll().map { it.isbn to it.soldAt }, latest, System.currentTimeMillis(), intervalMillis(context))
            .filter { de.buchradar.app.domain.BookIdentity.canonicalIsbn(it) == it }
        if (due.isEmpty()) return false
        val deadline = System.currentTimeMillis() + 4 * 60_000L
        try {
            if (minCents(context, buyer.id) == null) buyer.minCents(context)?.let {
                context.applicationContext.getSharedPreferences("buchradar_diagnostics", Context.MODE_PRIVATE).edit().putInt("buyer_min_${buyer.id}", it).apply()
            }
            for (batch in due.chunked(buyer.batch)) {
                if (System.currentTimeMillis() > deadline) return true
                val offers = buyer.offers(context, batch) ?: return true
                val at = System.currentTimeMillis()
                offers.forEach { (isbn, offer) ->
                    dao.insertHistory(CheckHistory(isbn = isbn, checkedAt = at, status = offer.status.name, priceCents = offer.priceCents,
                        source = buyer.id, buyer = buyer.label))
                }
                if (offers.size < batch.size) return true
            }
        } catch (stop: SourceStop) {
            AppLog.add(context, "${stop.message}" + if (stop.pauseMillis > 0) "; Pause" else ""); return false
        }
        dao.pruneHistory(); AppLog.add(context, "${buyer.label}: ${due.size} Bücher abgefragt")
        return false
    }

    /**
     * Werzahltmehr: one comparison per ISBN, stored per buyer as "wzm-<slug>". Buyers that are queried directly
     * (and Momox) are skipped there, so nothing is counted twice; a buyer missing from a new answer no longer buys.
     */
    private suspend fun runWerzahltmehr(context: Context): Boolean {
        if (System.currentTimeMillis() < WerzahltmehrSource.pausedUntil(context)) return false
        val dao = BuchRadarDatabase.get(context).bookDao()
        val latest = dao.latest(WerzahltmehrSource.ID).associate { it.isbn to it.seenAt }
        val due = Booklooker.due(dao.getAll().map { it.isbn to it.soldAt }, latest, System.currentTimeMillis(), intervalMillis(context))
            .filter { de.buchradar.app.domain.BookIdentity.canonicalIsbn(it) == it }
        if (due.isEmpty()) return false
        val directIds = Buyers.all.filter { it != WerzahltmehrBuyer }.map { it.id }.toSet()
        var done = 0
        val results = try {
            WerzahltmehrSource.offers(context, due.take(WerzahltmehrBuyer.batch)) { isbn, offers ->
                // Each answer is stored at once, so a run cut short by Android keeps what it got.
                val at = System.currentTimeMillis()
                done++
                // Momox is checked by its own queue; every other buyer is kept, direct ones serve as fallback and cross-check.
                val kept = offers.filter { it.slug != "momox" }
                kept.filter { it.slug in directIds }.forEach { o ->
                    val directRow = dao.lastHistory(isbn, o.slug)
                    val sameDay = directRow != null && kotlin.math.abs(directRow.seenAt - at) < 86_400_000L
                    if (sameDay && directRow!!.status == "BUYS" && de.buchradar.app.domain.BuyerMerge.disagree(directRow.priceCents ?: 0, o.cents))
                        AppLog.add(context, "Gegenprobe ${o.name}: direkt ${(directRow.priceCents ?: 0) / 100.0} €, über Werzahltmehr ${o.cents / 100.0} €")
                }
                kept.forEach { o -> dao.insertHistory(CheckHistory(isbn = isbn, checkedAt = at, status = "BUYS", priceCents = o.cents,
                    source = WerzahltmehrBuyer.sourceOf(o.slug), buyer = o.name)) }
                val now = kept.map { WerzahltmehrBuyer.sourceOf(it.slug) }.toSet()
                dao.sourcesLike(isbn, "wzm-%").filter { it !in now }.forEach { gone ->
                    dao.insertHistory(CheckHistory(isbn = isbn, checkedAt = at, status = "NOT_BUYING", priceCents = null, source = gone,
                        buyer = dao.lastHistory(isbn, gone)?.buyer))
                }
                dao.insertHistory(CheckHistory(isbn = isbn, checkedAt = at, status = "CHECKED", priceCents = null, offers = kept.size, source = WerzahltmehrSource.ID))
            }
        } catch (stop: SourceStop) { AppLog.add(context, "${stop.message}" + if (stop.pauseMillis > 0) "; Pause" else ""); return false } ?: return false
        dao.pruneHistory(); AppLog.add(context, "Werzahltmehr: $done von ${results.size.coerceAtLeast(done)} Büchern mit Antwort")
        return due.size > done
    }

    /** Kleinanzeigen: one search per book (ISBN, else title and author), stored as an aggregate under ISBN or "book:<id>". */
    private suspend fun runKleinanzeigen(context: Context): Boolean {
        if (System.currentTimeMillis() < KleinanzeigenSource.pausedUntil(context)) return false
        val dao = BuchRadarDatabase.get(context).bookDao()
        val latest = dao.latest(CheckHistory.SOURCE_KLEINANZEIGEN).associate { it.isbn to it.seenAt }
        val now = System.currentTimeMillis()
        val due = dao.getAll().filter { it.soldAt == null && (it.isbn.isNotBlank() || (!it.title.isNullOrBlank() && !it.author.isNullOrBlank())) }
            .map { it to it.isbn.ifBlank { Booklooker.bookKey(it.id) } }
            .filter { (_, key) -> latest[key]?.let { now - it >= intervalMillis(context) } ?: true }
            .sortedBy { (_, key) -> latest[key] ?: Long.MIN_VALUE }
        var done = 0
        for ((book, key) in due.take(KleinanzeigenSource.batch)) {
            val summary = try { KleinanzeigenSource.search(context, key, book.isbn.takeIf(String::isNotBlank), book.title, book.author) }
                catch (stop: SourceStop) { AppLog.add(context, "${stop.message}" + if (stop.pauseMillis > 0) "; Pause" else ""); return false }
            dao.insertHistory(CheckHistory(isbn = key, checkedAt = System.currentTimeMillis(), status = if (summary == null || summary.count == 0) "NO_OFFERS" else "OFFERS",
                priceCents = summary?.minCents?.takeIf { summary.count > 0 }, offers = summary?.count ?: 0, source = CheckHistory.SOURCE_KLEINANZEIGEN, detail = summary?.encode()))
            done++
        }
        if (done > 0) AppLog.add(context, "Kleinanzeigen: $done Bücher gesucht")
        return due.size > done
    }

    /** BUONO: shop and Vinted asking prices per ISBN, stored like booklooker (count and cheapest used offer). */
    private suspend fun runBuono(context: Context): Boolean {
        if (System.currentTimeMillis() < BuonoSource.pausedUntil(context) && !BuonoSource.fallbackUsable(context)) return false
        val dao = BuchRadarDatabase.get(context).bookDao()
        val latest = dao.latest(BuonoSource.id).associate { it.isbn to it.seenAt }
        val due = Booklooker.due(dao.getAll().map { it.isbn to it.soldAt }, latest, System.currentTimeMillis(), intervalMillis(context))
            .filter { de.buchradar.app.domain.BookIdentity.canonicalIsbn(it) == it }
        var done = 0
        for (isbn in due.take(BuonoSource.batch)) {
            val offers = try { BuonoSource.lookup(context, isbn) } catch (stop: SourceStop) { AppLog.add(context, "${stop.message}" + if (stop.pauseMillis > 0) "; Pause" else ""); return false } ?: return true
            val used = offers.filter { it.used }
            dao.insertHistory(CheckHistory(isbn = isbn, checkedAt = System.currentTimeMillis(), status = if (used.isEmpty()) "NO_OFFERS" else "OFFERS",
                priceCents = used.minOfOrNull { it.cents }, offers = used.size, source = BuonoSource.id, detail = de.buchradar.app.network.Buono.encode(offers)))
            done++
        }
        if (done > 0) AppLog.add(context, "BUONO: $done Bücher abgefragt")
        return due.size > done
    }

    /**
     * eBay: used asking prices (with shipping) per ISBN through the official Browse API, once both keys are entered.
     * Stored like the other marketplaces (lower quartile as price, number of comparable offers, "title" in detail when
     * only the title search found offers); never part of the sales plan. A failure stores nothing: timeouts, 429 and
     * 5xx end the run through the shared source pauses, so the last valid price stays. 25 books per run stays far
     * below the daily limit of 5000 calls.
     */
    private suspend fun runEbay(context: Context): Boolean {
        val ebay = de.buchradar.app.network.EbayPriceSource.forApp(context)
        if (!ebay.enabled || System.currentTimeMillis() < SourceGuard.pausedUntil(context, CheckHistory.SOURCE_EBAY)) return false
        val dao = BuchRadarDatabase.get(context).bookDao()
        val books = dao.getAll()
        val latest = dao.latest(CheckHistory.SOURCE_EBAY).associate { it.isbn to it.seenAt }
        val due = Booklooker.due(books.map { it.isbn to it.soldAt }, latest, System.currentTimeMillis(), intervalMillis(context))
            .filter { de.buchradar.app.domain.BookIdentity.canonicalIsbn(it) == it }
        var done = 0
        for (isbn in due.take(EBAY_BATCH)) {
            // The details screen may have hit a limit meanwhile: honour its pause before every request.
            if (System.currentTimeMillis() < SourceGuard.pausedUntil(context, CheckHistory.SOURCE_EBAY)) break
            val asked = try {
                de.buchradar.app.network.EbayPriceSource.alone(isbn) {
                    // The details screen may have stored an answer meanwhile, or the book changed.
                    val now = dao.findByIsbn(isbn)
                    val fresh = dao.lastHistory(isbn, CheckHistory.SOURCE_EBAY)?.let { System.currentTimeMillis() - it.seenAt < intervalMillis(context) } == true
                    if (now != null && now.soldAt == null && !fresh) dao.insertHistory(ebayRow(isbn, ebay.summary(isbn, now.title, now.author)))
                }
            } catch (error: kotlinx.coroutines.CancellationException) { throw error }
                catch (stop: SourceStop) { AppLog.add(context, "${stop.message}" + if (stop.pauseMillis > 0) "; Pause" else ""); return false }
                catch (error: Exception) { AppLog.add(context, "eBay: Abfrage fehlgeschlagen (${error.javaClass.simpleName}); später erneut"); return false }
            // Skipped: the details screen is asking for this book right now and stores its answer.
            if (asked) done++
        }
        if (done > 0) AppLog.add(context, "eBay: $done Bücher abgefragt")
        return due.size > done
    }

    /** Check-history row for one eBay result: only ISBN, price, number of offers and date. */
    fun ebayRow(isbn: String, summary: de.buchradar.app.network.EbayPriceHint.Summary?, at: Long = System.currentTimeMillis()) =
        CheckHistory(isbn = isbn, checkedAt = at, status = if (summary == null) "NO_OFFERS" else "OFFERS", priceCents = summary?.lowCents,
            offers = summary?.count ?: 0, source = CheckHistory.SOURCE_EBAY,
            detail = if (summary?.byTitle == true) de.buchradar.app.network.EbayPriceSource.DETAIL_BY_TITLE else null)

    private const val EBAY_BATCH = 25

    /** Bookbot: commission estimate per ISBN, stored as "want|min|max" (never a buy-back price). */
    private suspend fun runBookbot(context: Context): Boolean {
        if (System.currentTimeMillis() < BookbotSource.pausedUntil(context)) return false
        val dao = BuchRadarDatabase.get(context).bookDao()
        val latest = dao.latest(BookbotSource.id).associate { it.isbn to it.seenAt }
        val due = Booklooker.due(dao.getAll().map { it.isbn to it.soldAt }, latest, System.currentTimeMillis(), intervalMillis(context))
            .filter { de.buchradar.app.domain.BookIdentity.canonicalIsbn(it) == it }
        var done = 0
        for (isbn in due.take(BookbotSource.batch)) {
            val e = try { BookbotSource.estimate(context, isbn) } catch (stop: SourceStop) { AppLog.add(context, "${stop.message}" + if (stop.pauseMillis > 0) "; Pause" else ""); return false } ?: return true
            dao.insertHistory(CheckHistory(isbn = isbn, checkedAt = System.currentTimeMillis(), status = if (e.want) "ESTIMATE" else "NOT_BUYING",
                priceCents = e.minCents, source = BookbotSource.id, detail = de.buchradar.app.network.Bookbot.encode(e)))
            done++
        }
        if (done > 0) AppLog.add(context, "Bookbot: $done Bücher geschätzt")
        return due.size > done
    }

    private suspend fun runBooklooker(context: Context): Boolean {
        if (!BooklookerSource.enabled() || System.currentTimeMillis() < BooklookerSource.pausedUntil(context)) return false
        val dao = BuchRadarDatabase.get(context).bookDao()
        val latest = dao.latest(CheckHistory.SOURCE_BOOKLOOKER).associate { it.isbn to it.seenAt }
        val due = Booklooker.due(dao.getAll().map { it.isbn to it.soldAt }, latest, System.currentTimeMillis(), intervalMillis(context))
        val deadline = System.currentTimeMillis() + 8 * 60_000L
        for ((index, isbn) in due.withIndex()) {
            if (System.currentTimeMillis() > deadline) return true
            val answer = try {
                BooklookerSource.overview(context, isbn)
            } catch (stop: SourceStop) {
                AppLog.add(context, "${stop.message}" + if (stop.pauseMillis > 0) "; Pause" else "")
                return false
            } ?: return index < due.size
            val overview = answer.value
            dao.insertHistory(CheckHistory(isbn = isbn, checkedAt = System.currentTimeMillis(),
                status = when { overview == null -> "INVALID"; overview.usedCount > 0 -> "OFFERS"; else -> "NO_OFFERS" },
                priceCents = overview?.usedMinCents, offers = overview?.usedCount, source = CheckHistory.SOURCE_BOOKLOOKER))
        }
        if (due.isNotEmpty()) { dao.pruneHistory(); AppLog.add(context, "booklooker: ${due.size} Bücher abgefragt") }
        return runBooklookerWithoutIsbn(context, latest, deadline)
    }

    /** Books without ISBN: daily title-and-author search, at most [NO_ISBN_PER_RUN] per run, stored under "book:<id>". */
    private suspend fun runBooklookerWithoutIsbn(context: Context, latest: Map<String, Long>, deadline: Long): Boolean {
        val dao = BuchRadarDatabase.get(context).bookDao()
        val now = System.currentTimeMillis()
        val due = dao.getAll().filter { it.isbn.isBlank() && it.soldAt == null && !it.title.isNullOrBlank() && !it.author.isNullOrBlank() }
            .filter { book -> latest[Booklooker.bookKey(book.id)]?.let { now - it >= intervalMillis(context) } ?: true }
        for (book in due.take(NO_ISBN_PER_RUN)) {
            if (System.currentTimeMillis() > deadline) return true
            val answer = try { BooklookerSource.search(context, book.title!!, book.author!!, maxWaitMillis = 60_000L) }
                catch (stop: SourceStop) { AppLog.add(context, "${stop.message}" + if (stop.pauseMillis > 0) "; Pause" else ""); return false } ?: return true
            answer.code?.let { AppLog.add(context, "booklooker-Suche: Antwort ohne Trefferliste (${it.take(120)}), als keine Treffer gewertet") }
            val hits = answer.value ?: continue
            val matches = Booklooker.similar(book.title, book.author, hits)
            dao.insertHistory(CheckHistory(isbn = Booklooker.bookKey(book.id), checkedAt = System.currentTimeMillis(),
                status = if (matches.isEmpty()) "NO_OFFERS" else "OFFERS", priceCents = matches.minOfOrNull { it.priceCents },
                offers = matches.size, source = CheckHistory.SOURCE_BOOKLOOKER))
        }
        if (due.isNotEmpty()) AppLog.add(context, "booklooker: ${minOf(due.size, NO_ISBN_PER_RUN)} Bücher ohne ISBN gesucht")
        return due.size > NO_ISBN_PER_RUN
    }

    private const val NO_ISBN_PER_RUN = 10
}

class BooklookerWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        val left = BooklookerRefresh.run(applicationContext)
        PackageNotifier.afterRun(applicationContext)
        if (left) Result.retry() else Result.success()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        AppLog.add(applicationContext, "booklooker-Abfrage unterbrochen (${error.javaClass.simpleName})")
        Result.retry()
    }
}
