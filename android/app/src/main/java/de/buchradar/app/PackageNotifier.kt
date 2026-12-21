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
import de.buchradar.app.data.BuchRadarDatabase

/** Runs [PackageNotificationRules] after a background source run that belongs to an automatic check. */
object PackageNotifier {
    const val EXTRA_BUYER = "open_buyer_section"
    private const val CHANNEL = "packages"
    private const val NOTIFICATION_ID = 4103

    suspend fun afterRun(context: Context) {
        val app = context.applicationContext
        val dao = BuchRadarDatabase.get(app).bookDao()
        // Only automatic runs: a check the user started in the app never notifies.
        if (dao.getRun()?.notify != true) return
        val prefs = app.getSharedPreferences("buchradar_settings", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val built = de.buchradar.app.domain.PlanBuilder.build(dao.getAll(), dao.latestBuyers().filter { BooklookerRefresh.shown(app, it.source) }, dao.offerMarks(),
            de.buchradar.app.domain.Staleness.limitMillis(BooklookerRefresh.intervalMillis(app)), now,
            { BooklookerRefresh.minCents(app, it) }, de.buchradar.app.network.Buyers::label)
        val packages = built.plan.totals.map { t ->
            PackageNotificationRules.Package(t.buyer, built.labels[t.buyer] ?: t.buyer, t.count, t.sumCents - t.shippingCents, t.reached)
        }
        val manager = NotificationManagerCompat.from(app)
        val permitted = (Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
            manager.areNotificationsEnabled()
        val decision = PackageNotificationRules.decide(packages, prefs.getStringSet("notify_packages_reported", emptySet()).orEmpty().toSet(),
            enabled = prefs.getBoolean("notifications", false) && prefs.getBoolean("notify_packages", true), permitted = permitted,
            minNetCents = PackageNotificationRules.minNetCents(prefs.getBoolean("notify_threshold", false), prefs.getInt("notify_threshold_cents", 1_000)))
        prefs.edit().putStringSet("notify_packages_reported", decision.reported).apply()
        val notice = decision.notice ?: return
        val system = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        system.createNotificationChannel(NotificationChannel(CHANNEL, "Lohnende Pakete", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(app, 1, Intent(app, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_BUYER, notice.buyer ?: "")
        }, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        try {
            manager.notify(NOTIFICATION_ID, NotificationCompat.Builder(app, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification).setContentTitle(notice.title)
                .setContentText(notice.text).setStyle(NotificationCompat.BigTextStyle().bigText(notice.text))
                .setContentIntent(open).setAutoCancel(true).build())
        } catch (denied: SecurityException) { return }
    }
}
