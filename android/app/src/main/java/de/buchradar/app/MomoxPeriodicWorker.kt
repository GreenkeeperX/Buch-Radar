package de.buchradar.app

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import de.buchradar.app.data.BuchRadarDatabase
import kotlinx.coroutines.CancellationException

/** Periodic work only produces tasks; the same queue is used by manual checks. */
class MomoxPeriodicWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        if (!applicationContext.getSharedPreferences("buchradar_settings", Context.MODE_PRIVATE).getBoolean("auto_check", false)) return Result.success()
        val books = BuchRadarDatabase.get(applicationContext).bookDao().getAll()
        val now = System.currentTimeMillis()
        val due = books.filter { it.isbn.isNotBlank() && (it.lastCheckedAt == null || now - it.lastCheckedAt >= 86_400_000 || it.lastAttemptStatus == "ERROR") }
        if (due.isNotEmpty()) MomoxCheckCoordinator.enqueue(applicationContext, due, notify = true)
        return Result.success()
    }
}

class MomoxQueueWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        de.buchradar.app.access.AccessKeys.init(applicationContext)
        if (MomoxCheckCoordinator.drain(applicationContext)) Result.retry()
        else {
            notifyResult()
            BooklookerRefresh.schedule(applicationContext, now = true)
            Result.success()
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        AppLog.add(applicationContext, "Prüflauf unterbrochen (${error.javaClass.simpleName}); Fortschritt bleibt erhalten")
        Result.retry()
    }

    private suspend fun notifyResult() {
        val prefs = applicationContext.getSharedPreferences("buchradar_settings", Context.MODE_PRIVATE)
        val dao = BuchRadarDatabase.get(applicationContext).bookDao()
        val manager = NotificationManagerCompat.from(applicationContext)
        val permitted = (Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(applicationContext, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
            manager.areNotificationsEnabled()
        val state = MomoxNotificationRules.State(
            knownIsbns = prefs.getStringSet("notify_known_isbns", emptySet()).orEmpty().toSet(),
            aboveThreshold = prefs.getBoolean("notify_above_threshold", false),
            failStreak = prefs.getInt("notify_fail_streak", 0),
            errorReported = prefs.getBoolean("notify_error_reported", false),
            lastSuccessAt = prefs.getLong("notify_last_success_at", 0L).takeIf { it > 0 })
        val ignored = dao.offerMarks().filter { it.source == "momox" && it.mark == de.buchradar.app.data.OfferMark.IGNORE }.map { it.isbn }.toSet()
        val decision = MomoxNotificationRules.decide(dao.getRun(), dao.getAll().filter { it.isbn !in ignored }, MomoxNotificationRules.Settings(
            enabled = prefs.getBoolean("notifications", false), permitted = permitted,
            thresholdOn = prefs.getBoolean("notify_threshold", false), thresholdCents = prefs.getInt("notify_threshold_cents", 1_000)
        ), state, System.currentTimeMillis())
        val saved = decision.state
        prefs.edit().putStringSet("notify_known_isbns", saved.knownIsbns).putBoolean("notify_above_threshold", saved.aboveThreshold)
            .putInt("notify_fail_streak", saved.failStreak).putBoolean("notify_error_reported", saved.errorReported)
            .apply { saved.lastSuccessAt?.let { putLong("notify_last_success_at", it) } }
            .remove("last_notification_signature").apply()
        val notice = decision.notice ?: return
        val system = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        system.createNotificationChannel(NotificationChannel(CHANNEL, "Momox-Prüfungen", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(applicationContext, 0, Intent(applicationContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        try {
            manager.notify(NOTIFICATION_ID, NotificationCompat.Builder(applicationContext, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification).setContentTitle(notice.title)
                .setContentText(notice.text).setStyle(NotificationCompat.BigTextStyle().bigText(notice.text))
                .setContentIntent(open).setAutoCancel(true).build())
        } catch (denied: SecurityException) { return }
    }

    companion object {
        const val CHANNEL = "momox_checks"
        const val NOTIFICATION_ID = 4102
    }
}
