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
import de.buchradar.app.network.BooklookerStop
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

/** Daily booklooker asking prices for the user's unsold books with ISBN. Nothing happens without an API key. */
object BooklookerRefresh {
    private const val WORK_NAME = "booklooker-refresh"

    fun schedule(context: Context) {
        AccessKeys.init(context)
        if (!BooklookerSource.enabled()) return
        val request = OneTimeWorkRequestBuilder<BooklookerWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 5, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.KEEP, request)
    }

    /** Returns true when books are left for a later run. */
    suspend fun run(context: Context): Boolean {
        AccessKeys.init(context)
        if (!BooklookerSource.enabled() || System.currentTimeMillis() < BooklookerSource.pausedUntil(context)) return false
        val dao = BuchRadarDatabase.get(context).bookDao()
        val latest = dao.latest(CheckHistory.SOURCE_BOOKLOOKER).associate { it.isbn to it.checkedAt }
        val due = Booklooker.due(dao.getAll().map { it.isbn to it.soldAt }, latest, System.currentTimeMillis())
        val deadline = System.currentTimeMillis() + 8 * 60_000L
        for ((index, isbn) in due.withIndex()) {
            if (System.currentTimeMillis() > deadline) return true
            val answer = try {
                BooklookerSource.overview(context, isbn)
            } catch (stop: BooklookerStop) {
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
