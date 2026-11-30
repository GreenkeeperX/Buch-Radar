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
import de.buchradar.app.network.Rebuy
import de.buchradar.app.network.RebuySource
import de.buchradar.app.network.SourceStop
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

/** Daily prices from further sources for unsold books with ISBN: rebuy buy-back offers and booklooker asking prices (only with a key). */
object BooklookerRefresh {
    private const val WORK_NAME = "booklooker-refresh"

    /** Opt-in setting for the unofficial buy-back comparison (rebuy); off until switched on in the settings. */
    fun otherBuyers(context: Context): Boolean =
        context.applicationContext.getSharedPreferences("buchradar_settings", Context.MODE_PRIVATE).getBoolean("other_buyers", false)

    fun schedule(context: Context) {
        AccessKeys.init(context)
        if (!BooklookerSource.enabled() && !otherBuyers(context)) return
        val request = OneTimeWorkRequestBuilder<BooklookerWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 5, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.KEEP, request)
    }

    /** Returns true when books are left for a later run. */
    suspend fun run(context: Context): Boolean {
        AccessKeys.init(context)
        val rebuyLeft = if (otherBuyers(context)) runRebuy(context) else false
        return runBooklooker(context) || rebuyLeft
    }

    private suspend fun runRebuy(context: Context): Boolean {
        if (System.currentTimeMillis() < RebuySource.pausedUntil(context)) return false
        val dao = BuchRadarDatabase.get(context).bookDao()
        val latest = dao.latest(CheckHistory.SOURCE_REBUY).associate { it.isbn to it.checkedAt }
        val due = Booklooker.due(dao.getAll().map { it.isbn to it.soldAt }, latest, System.currentTimeMillis())
            .filter { de.buchradar.app.domain.BookIdentity.canonicalIsbn(it) == it }
        val deadline = System.currentTimeMillis() + 4 * 60_000L
        for (batch in due.chunked(Rebuy.BATCH)) {
            if (System.currentTimeMillis() > deadline) return true
            val offers = try { RebuySource.offers(context, batch) } catch (stop: SourceStop) {
                AppLog.add(context, "${stop.message}; Pause"); return false
            } ?: return true
            val at = System.currentTimeMillis()
            offers.forEach { (isbn, offer) ->
                dao.insertHistory(CheckHistory(isbn = isbn, checkedAt = at, status = offer.status.name, priceCents = offer.priceCents,
                    source = CheckHistory.SOURCE_REBUY, buyer = "rebuy"))
            }
        }
        if (due.isNotEmpty()) { dao.pruneHistory(); AppLog.add(context, "rebuy: ${due.size} Bücher abgefragt") }
        return false
    }

    private suspend fun runBooklooker(context: Context): Boolean {
        if (!BooklookerSource.enabled() || System.currentTimeMillis() < BooklookerSource.pausedUntil(context)) return false
        val dao = BuchRadarDatabase.get(context).bookDao()
        val latest = dao.latest(CheckHistory.SOURCE_BOOKLOOKER).associate { it.isbn to it.checkedAt }
        val due = Booklooker.due(dao.getAll().map { it.isbn to it.soldAt }, latest, System.currentTimeMillis())
        val deadline = System.currentTimeMillis() + 8 * 60_000L
        for ((index, isbn) in due.withIndex()) {
            if (System.currentTimeMillis() > deadline) return true
            val answer = try {
                BooklookerSource.overview(context, isbn)
            } catch (stop: SourceStop) {
                AppLog.add(context, "${stop.message}; Pause")
                return false
            } ?: return index < due.size
            val overview = answer.value
            dao.insertHistory(CheckHistory(isbn = isbn, checkedAt = System.currentTimeMillis(),
                status = when { overview == null -> "INVALID"; overview.usedCount > 0 -> "OFFERS"; else -> "NO_OFFERS" },
                priceCents = overview?.usedMinCents, offers = overview?.usedCount, source = CheckHistory.SOURCE_BOOKLOOKER))
        }
        if (due.isNotEmpty()) { dao.pruneHistory(); AppLog.add(context, "booklooker: ${due.size} Bücher abgefragt") }
        return false
    }
}

class BooklookerWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        if (BooklookerRefresh.run(applicationContext)) Result.retry() else Result.success()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        AppLog.add(applicationContext, "booklooker-Abfrage unterbrochen (${error.javaClass.simpleName})")
        Result.retry()
    }
}
