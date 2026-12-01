package de.buchradar.app.data

import android.content.Context
import androidx.room.Room
import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(entities = [BookEntity::class, PendingCheck::class, CheckHistory::class, CheckRun::class, OfferMark::class], version = 9, exportSchema = true)
abstract class BuchRadarDatabase : RoomDatabase() {
    abstract fun bookDao(): BookDao

    companion object {
        @Volatile private var instance: BuchRadarDatabase? = null
        fun get(context: Context): BuchRadarDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext, BuchRadarDatabase::class.java, "buchradar.db")
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9)
                .build().also { instance = it }
        }
        /** Aggregate column for marketplace ads (Kleinanzeigen). */
        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) { db.execSQL("ALTER TABLE check_history ADD COLUMN detail TEXT") }
        }
        /** Per-book user decisions about other buyers' offers (ignore / confirm an unusual price). */
        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `offer_marks` (`isbn` TEXT NOT NULL, `source` TEXT NOT NULL, `mark` TEXT NOT NULL, `priceCents` INTEGER, PRIMARY KEY(`isbn`, `source`))")
            }
        }
        /**
         * Only changes are kept: consecutive equal results per ISBN and source collapse into their first row, whose
         * confirmedAt becomes the time of the last equal check. Prices and dates of changes stay, so the best
         * price and when it was last reached are unchanged.
         */
        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE check_history ADD COLUMN confirmedAt INTEGER")
                val drop = mutableListOf<Long>()
                val confirm = mutableMapOf<Long, Long>()
                db.query("SELECT id, isbn, source, status, priceCents, error, offers, buyer, checkedAt FROM check_history ORDER BY isbn, source, checkedAt, id").use { c ->
                    var keyOf: List<Any?>? = null
                    var keepId = -1L
                    while (c.moveToNext()) {
                        val key = listOf(c.getString(1), c.getString(2), c.getString(3), if (c.isNull(4)) null else c.getInt(4),
                            if (c.isNull(5)) null else c.getString(5), if (c.isNull(6)) null else c.getInt(6), if (c.isNull(7)) null else c.getString(7))
                        val id = c.getLong(0)
                        if (key == keyOf) { drop += id; confirm[keepId] = c.getLong(8) } else { keyOf = key; keepId = id }
                    }
                }
                confirm.forEach { (id, at) -> db.execSQL("UPDATE check_history SET confirmedAt = ? WHERE id = ?", arrayOf<Any>(at, id)) }
                drop.chunked(500).forEach { ids -> db.execSQL("DELETE FROM check_history WHERE id IN (${ids.joinToString(",")})") }
            }
        }
        /** Price source, buyer and offer count per history row; all existing rows are Momox checks. */
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE check_history ADD COLUMN source TEXT NOT NULL DEFAULT 'momox'")
                db.execSQL("ALTER TABLE check_history ADD COLUMN buyer TEXT")
                db.execSQL("ALTER TABLE check_history ADD COLUMN offers INTEGER")
            }
        }
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""CREATE TABLE books_new (isbn TEXT NOT NULL, title TEXT, author TEXT, publicationYear INTEGER, coverUrl TEXT, momoxStatus TEXT NOT NULL, currentPriceCents INTEGER, lastCheckedAt INTEGER, createdAt INTEGER NOT NULL, soldAt INTEGER, lastAttemptAt INTEGER, lastAttemptStatus TEXT, lastError TEXT, metadataSource TEXT, id TEXT NOT NULL PRIMARY KEY)""")
                db.execSQL("""INSERT INTO books_new SELECT isbn,title,author,publicationYear,coverUrl,momoxStatus,currentPriceCents,CASE WHEN momoxStatus = 'ERROR' THEN NULL ELSE lastCheckedAt END,createdAt,soldAt,lastCheckedAt,momoxStatus,NULL,NULL,'legacy:' || isbn FROM books""")
                db.execSQL("DROP TABLE books")
                db.execSQL("ALTER TABLE books_new RENAME TO books")
                db.execSQL("CREATE TABLE IF NOT EXISTS pending_checks (isbn TEXT NOT NULL PRIMARY KEY, bookCreatedAt INTEGER NOT NULL, requestedAt INTEGER NOT NULL, attempts INTEGER NOT NULL, nextAttemptAt INTEGER NOT NULL, requestId TEXT NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS check_history (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, isbn TEXT NOT NULL, checkedAt INTEGER NOT NULL, status TEXT NOT NULL, priceCents INTEGER, error TEXT)")
                db.execSQL("CREATE TABLE IF NOT EXISTS check_run (id INTEGER NOT NULL PRIMARY KEY, total INTEGER NOT NULL, completed INTEGER NOT NULL, available INTEGER NOT NULL, unavailable INTEGER NOT NULL, failed INTEGER NOT NULL, valueCents INTEGER NOT NULL, pausedReason TEXT, startedAt INTEGER NOT NULL, finishedAt INTEGER, notify INTEGER NOT NULL)")
            }
        }

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE books ADD COLUMN author TEXT")
                db.execSQL("ALTER TABLE books ADD COLUMN publicationYear INTEGER")
            }
        }
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE books ADD COLUMN coverUrl TEXT")
            }
        }
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE books ADD COLUMN soldAt INTEGER")
            }
        }
    }
}
