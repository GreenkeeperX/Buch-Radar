package de.buchradar.app

import android.app.NotificationManager
import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import de.buchradar.app.data.BookEntity
import de.buchradar.app.data.BuchRadarDatabase
import de.buchradar.app.data.CheckRun
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Opt-in (-e notificationTest true): the queue worker's notification in the separate test app with its own
 * database and settings; no Momox call (the queue must be empty). Grant POST_NOTIFICATIONS to the test app from
 * the host before (`pm grant`) and revoke it afterwards (`pm revoke`; revoking kills the running process).
 */
class MomoxNotificationDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext.also { check(it.packageName == "de.buchradar.app.devicetest") }


    @Test fun notifiesOnceAndOnErrors() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("notificationTest") == "true")
        val dao = BuchRadarDatabase.get(context).bookDao()
        assumeTrue("Prüfwarteschlange der Test-App muss leer sein", dao.nextCheck() == null)
        val prefs = context.getSharedPreferences("buchradar_settings", Context.MODE_PRIVATE)
        val savedPrefs = prefs.all.toMap()
        val savedRun = dao.getRun()
        val now = System.currentTimeMillis()
        val seeded = listOf(
            BookEntity("9783446230504", "Benachrichtigungstest Eins", momoxStatus = "AVAILABLE", currentPriceCents = 350, lastCheckedAt = now),
            BookEntity("9783596905352", "Benachrichtigungstest Zwei", momoxStatus = "AVAILABLE", currentPriceCents = 900, lastCheckedAt = now))
        val manager = context.getSystemService(NotificationManager::class.java)
        try {
            seeded.forEach { book -> dao.findByIsbn(book.isbn)?.let { dao.deleteBook(it.id) }; dao.insert(book) }
            check(androidx.core.app.NotificationManagerCompat.from(context).areNotificationsEnabled()) { "Benachrichtigungen für die Test-App nicht erlaubt" }
            prefs.edit().clear().putBoolean("notifications", true).apply()
            dao.saveRun(CheckRun(total = 2, completed = 2, available = 2, startedAt = now - 1_000, finishedAt = now, notify = true))
            manager.cancel(MomoxQueueWorker.NOTIFICATION_ID)

            fun runWorker() = runBlocking { TestListenableWorkerBuilder<MomoxQueueWorker>(context).build().doWork() }
            assertEquals(ListenableWorker.Result.success(), runWorker())
            val first = manager.activeNotifications.firstOrNull { it.id == MomoxQueueWorker.NOTIFICATION_ID }
            assertNotNull("Benachrichtigung erwartet", first)
            val extras = first!!.notification.extras
            assertEquals("Bücher-Radar: Momox kauft an", extras.getCharSequence("android.title")?.toString())
            assertEquals(MomoxQueueWorker.CHANNEL, first.notification.channelId)
            assertNotNull("Tippen öffnet die App", first.notification.contentIntent)

            // Same result again: no second notification.
            manager.cancel(MomoxQueueWorker.NOTIFICATION_ID)
            runWorker()
            assertNull(manager.activeNotifications.firstOrNull { it.id == MomoxQueueWorker.NOTIFICATION_ID })

            // An access problem reports at once.
            dao.saveRun(CheckRun(total = 2, completed = 1, failed = 1, pausedReason = "Momox verweigert die Anfrage (HTTP 401)", startedAt = now - 1_000, notify = true))
            runWorker()
            val error = manager.activeNotifications.firstOrNull { it.id == MomoxQueueWorker.NOTIFICATION_ID }
            assertEquals("Momox-Prüfung klappt nicht", error?.notification?.extras?.getCharSequence("android.title")?.toString())
        } finally {
            manager.cancel(MomoxQueueWorker.NOTIFICATION_ID)
            seeded.forEach { book -> dao.findByIsbn(book.isbn)?.let { dao.deleteBook(it.id) } }
            savedRun?.let { dao.saveRun(it) }
            prefs.edit().clear().apply {
                savedPrefs.forEach { (key, value) -> when (value) {
                    is Boolean -> putBoolean(key, value); is Int -> putInt(key, value); is Long -> putLong(key, value)
                    is String -> putString(key, value); is Float -> putFloat(key, value) } }
            }.apply()
        }
    }
}
