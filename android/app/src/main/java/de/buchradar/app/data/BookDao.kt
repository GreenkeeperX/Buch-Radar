package de.buchradar.app.data

import androidx.room.*
import kotlinx.coroutines.flow.Flow

/** [BookDao.updateBook] result: the new ISBN belongs to another entry. */
const val ISBN_TAKEN = -1
/** Ids per statement, below SQLite's 999 bound values. */
const val SQL_CHUNK = 500

@Dao
interface BookDao {
    @Query("SELECT * FROM books WHERE soldAt IS NULL ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<BookEntity>>

    @Query("SELECT * FROM books WHERE soldAt IS NULL ORDER BY createdAt DESC")
    suspend fun getAll(): List<BookEntity>

    @Query("SELECT * FROM books ORDER BY createdAt DESC")
    suspend fun getIncludingSold(): List<BookEntity>

    @Query("SELECT * FROM books WHERE soldAt IS NOT NULL ORDER BY soldAt DESC")
    fun observeSold(): Flow<List<BookEntity>>

    @Query("SELECT * FROM books WHERE isbn = :isbn LIMIT 1")
    suspend fun findByIsbn(isbn: String): BookEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertRaw(book: BookEntity): Long

    @Transaction
    suspend fun insert(book: BookEntity): Long {
        if (book.isbn.isNotBlank() && findByIsbn(book.isbn) != null) return -1
        return insertRaw(book.copy(title = de.buchradar.app.domain.BookText.clean(book.title), author = de.buchradar.app.domain.BookText.clean(book.author)))
    }

    @Query("SELECT * FROM books WHERE id = :id")
    suspend fun findById(id: String): BookEntity?

    @Query("SELECT * FROM books WHERE id = :id")
    fun observeById(id: String): Flow<BookEntity?>


    @Query("""UPDATE books SET
        momoxStatus = CASE WHEN isbn = :newIsbn THEN momoxStatus ELSE 'UNKNOWN' END,
        currentPriceCents = CASE WHEN isbn = :newIsbn THEN currentPriceCents ELSE NULL END,
        lastCheckedAt = CASE WHEN isbn = :newIsbn THEN lastCheckedAt ELSE NULL END,
        lastAttemptAt = CASE WHEN isbn = :newIsbn THEN lastAttemptAt ELSE NULL END,
        lastAttemptStatus = CASE WHEN isbn = :newIsbn THEN lastAttemptStatus ELSE NULL END,
        lastError = CASE WHEN isbn = :newIsbn THEN lastError ELSE NULL END,
        coverUrl = CASE WHEN isbn = :newIsbn THEN coverUrl ELSE NULL END,
        publicationYear = CASE WHEN isbn = :newIsbn THEN publicationYear ELSE NULL END,
        metadataSource = CASE WHEN isbn = :newIsbn THEN metadataSource ELSE NULL END,
        isbn = :newIsbn, title = :title, author = :author WHERE id = :id""")
    suspend fun updateBookRow(id: String, newIsbn: String, title: String?, author: String?): Int

    /**
     * Edits a book. Returns 1 on success, 0 if the row is gone and [ISBN_TAKEN] if another row
     * already has [newIsbn]. The duplicate check runs in the same transaction as the write, so a
     * scan finishing in between cannot leave two rows with one ISBN.
     */
    @Transaction
    suspend fun updateBook(id: String, newIsbn: String, title: String?, author: String?): Int =
        updateBookClean(id, newIsbn, de.buchradar.app.domain.BookText.clean(title), de.buchradar.app.domain.BookText.clean(author))

    @Transaction
    suspend fun updateBookClean(id: String, newIsbn: String, title: String?, author: String?): Int {
        val original = findById(id) ?: return 0
        if (newIsbn.isNotBlank() && newIsbn != original.isbn && findByIsbn(newIsbn)?.let { it.id != id } == true) return ISBN_TAKEN
        if (original.isbn != newIsbn && pendingFor(original.isbn) != null) {
            removePending(original.isbn)
            getRun()?.takeIf { it.finishedAt == null }?.let { run ->
                val remaining = pendingCount()
                saveRun(run.copy(
                    total = (run.total - 1).coerceAtLeast(run.completed),
                    pausedReason = if (remaining == 0) null else run.pausedReason,
                    finishedAt = if (remaining == 0) System.currentTimeMillis() else null
                ))
            }
        }
        return updateBookRow(id, newIsbn, title, author)
    }

    @Query("DELETE FROM books WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("SELECT COUNT(*) FROM books WHERE isbn = :isbn")
    suspend fun countWithIsbn(isbn: String): Int

    /** Removes a book and its queued Momox check; returns the row as it was deleted. */
    @Transaction
    suspend fun deleteBook(id: String): BookEntity? {
        val book = findById(id) ?: return null
        deleteById(id)
        if (book.isbn.isNotBlank() && countWithIsbn(book.isbn) == 0 && pendingFor(book.isbn) != null) {
            removePending(book.isbn)
            getRun()?.takeIf { it.finishedAt == null }?.let { run ->
                val remaining = pendingCount()
                saveRun(run.copy(
                    total = (run.total - 1).coerceAtLeast(run.completed),
                    pausedReason = if (remaining == 0) null else run.pausedReason,
                    finishedAt = if (remaining == 0) System.currentTimeMillis() else null
                ))
            }
        }
        return book
    }

    @Query("""UPDATE books SET
        momoxStatus = CASE WHEN :status = 'ERROR' THEN momoxStatus ELSE :status END,
        currentPriceCents = CASE WHEN :status = 'ERROR' THEN currentPriceCents ELSE :price END,
        lastCheckedAt = CASE WHEN :status = 'ERROR' THEN lastCheckedAt ELSE :checkedAt END,
        lastAttemptAt = :checkedAt, lastAttemptStatus = :status
        WHERE isbn = :isbn AND (lastAttemptAt IS NULL OR lastAttemptAt <= :checkedAt)""")
    suspend fun updateCheck(isbn: String, status: String, price: Int?, checkedAt: Long)

    @Query("UPDATE books SET soldAt = :soldAt WHERE id IN (:ids)")
    suspend fun updateSoldStatusRaw(ids: List<String>, soldAt: Long?): Int

    @Query("SELECT * FROM books WHERE id IN (:ids)")
    suspend fun getByIds(ids: List<String>): List<BookEntity>

    @Query("UPDATE books SET soldAt = NULL WHERE id IN (:ids) AND soldAt = :soldAt")
    suspend fun clearSoldAtRaw(ids: List<String>, soldAt: Long): Int

    /** Sets or clears [soldAt] for any number of books; SQLite allows only 999 bound values per statement. */
    @Transaction
    suspend fun updateSoldStatus(ids: List<String>, soldAt: Long?): Int =
        ids.distinct().chunked(SQL_CHUNK).sumOf { updateSoldStatusRaw(it, soldAt) }

    /**
     * Marks active books sold at [soldAt] and returns the ids actually changed; a book sold
     * meanwhile keeps its own date. With [expectedCents] (id to the offer shown when the user
     * chose) the sale is all or nothing: if any book is gone, sold or at another offer, nothing
     * is written and null comes back, so the user decides again on current prices.
     */
    @Transaction
    suspend fun markSold(ids: List<String>, soldAt: Long, expectedCents: Map<String, Int?>? = null): List<String>? {
        val wanted = ids.distinct()
        val rows = wanted.chunked(SQL_CHUNK).flatMap { getByIds(it) }
        if (expectedCents != null) {
            val byId = rows.associateBy { it.id }
            val unchanged = wanted.all { id ->
                val book = byId[id] ?: return@all false
                book.soldAt == null && book.currentPriceCents?.takeIf { book.momoxStatus == "AVAILABLE" && it > 0 } == expectedCents[id]
            }
            if (!unchanged) return null
        }
        val ready = rows.filter { it.soldAt == null }.map { it.id }
        ready.chunked(SQL_CHUNK).forEach { updateSoldStatusRaw(it, soldAt) }
        return ready
    }

    /** Undo of sales (id to that sale's date) in one transaction: only rows still carrying that date return. */
    @Transaction
    suspend fun undoSales(sold: Map<String, Long>): Int =
        sold.entries.groupBy({ it.value }, { it.key }).entries.sumOf { (soldAt, ids) ->
            ids.chunked(SQL_CHUNK).sumOf { clearSoldAtRaw(it, soldAt) }
        }

    @Query("UPDATE books SET lastError = :message WHERE isbn = :isbn")
    suspend fun setCheckError(isbn: String, message: String?)

    @Query("UPDATE books SET title = :title, author = :author, publicationYear = :year, coverUrl = :cover, metadataSource = :source WHERE isbn = :isbn")
    suspend fun updateMetadataRaw(isbn: String, title: String?, author: String?, year: Int?, cover: String?, source: String?)

    @Query("""UPDATE books SET title = COALESCE(NULLIF(title, ''), :title),
        author = COALESCE(NULLIF(author, ''), :author),
        publicationYear = COALESCE(publicationYear, :year),
        coverUrl = COALESCE(NULLIF(coverUrl, ''), :cover),
        metadataSource = COALESCE(metadataSource, :source)
        WHERE id = :id AND isbn = :expectedIsbn""")
    suspend fun fillMissingMetadataRaw(id: String, expectedIsbn: String, title: String?, author: String?, year: Int?, cover: String?, source: String?): Int

    suspend fun fillMissingMetadata(id: String, expectedIsbn: String, title: String?, author: String?, year: Int?, cover: String?, source: String?): Int =
        fillMissingMetadataRaw(id, expectedIsbn, de.buchradar.app.domain.BookText.clean(title), de.buchradar.app.domain.BookText.clean(author), year, cover, source)

    @Query("UPDATE books SET title = :title, author = :author WHERE id = :id")
    suspend fun setText(id: String, title: String?, author: String?)

    /** One-time repair of rows stored before [de.buchradar.app.domain.BookText] existed; returns the number fixed. */
    @Transaction
    suspend fun cleanStoredText(): Int = getIncludingSold().count { book ->
        val title = de.buchradar.app.domain.BookText.clean(book.title); val author = de.buchradar.app.domain.BookText.clean(book.author)
        (title != book.title || author != book.author).also { changed -> if (changed) setText(book.id, title, author) }
    }

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun enqueue(check: PendingCheck): Long
    @Query("SELECT * FROM pending_checks ORDER BY nextAttemptAt, requestedAt, isbn LIMIT 1")
    suspend fun nextCheck(): PendingCheck?
    @Query("SELECT * FROM pending_checks WHERE isbn = :isbn")
    suspend fun pendingFor(isbn: String): PendingCheck?
    @Query("SELECT isbn FROM pending_checks")
    fun observePendingIsbns(): Flow<List<String>>
    @Query("SELECT COUNT(*) FROM pending_checks")
    suspend fun pendingCount(): Int
    @Query("DELETE FROM pending_checks WHERE isbn = :isbn")
    suspend fun removePending(isbn: String)
    @Query("DELETE FROM pending_checks")
    suspend fun clearPending()
    @Query("UPDATE pending_checks SET attempts = :attempts, nextAttemptAt = :nextAttemptAt WHERE isbn = :isbn AND requestId = :requestId")
    suspend fun postpone(isbn: String, requestId: String, attempts: Int, nextAttemptAt: Long)
    @Query("UPDATE pending_checks SET attempts = 0, nextAttemptAt = 0")
    suspend fun resetRetries()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveRun(run: CheckRun)
    @Query("SELECT * FROM check_run WHERE id = 1")
    suspend fun getRun(): CheckRun?
    @Query("SELECT * FROM check_run WHERE id = 1")
    fun observeRun(): Flow<CheckRun?>
    @Insert
    suspend fun insertHistoryRow(check: CheckHistory)
    @Query("SELECT * FROM check_history WHERE isbn = :isbn AND source = :source ORDER BY checkedAt DESC, id DESC LIMIT 1")
    suspend fun lastHistory(isbn: String, source: String): CheckHistory?
    @Query("UPDATE check_history SET confirmedAt = :at WHERE id = :id")
    suspend fun confirmHistory(id: Long, at: Long)

    /** Stores only changes per ISBN and source: an equal result just moves the last row's confirmation time. */
    @androidx.room.Transaction
    suspend fun insertHistory(check: CheckHistory) {
        val last = lastHistory(check.isbn, check.source)
        if (last != null && last.sameResultAs(check) && check.checkedAt >= last.seenAt) confirmHistory(last.id, check.checkedAt)
        else insertHistoryRow(check)
    }
    @Query("SELECT * FROM check_history WHERE isbn = :isbn AND source = 'momox' ORDER BY checkedAt DESC LIMIT 30")
    fun observeHistory(isbn: String): Flow<List<CheckHistory>>
    /** Successful offers of all books, for the best-price marker in the list. */
    @Query("SELECT * FROM check_history WHERE status = 'AVAILABLE' AND priceCents > 0 AND source = 'momox'")
    fun observeOffers(): Flow<List<CheckHistory>>
    /** Newest row per ISBN of one source, e.g. booklooker asking prices. */
    @Query("SELECT * FROM check_history WHERE source = :source AND id IN (SELECT MAX(id) FROM check_history WHERE source = :source GROUP BY isbn)")
    fun observeLatest(source: String): Flow<List<CheckHistory>>
    @Query("SELECT * FROM check_history WHERE source = :source AND id IN (SELECT MAX(id) FROM check_history WHERE source = :source GROUP BY isbn)")
    suspend fun latest(source: String): List<CheckHistory>
    /** Books per source with a result since [since] (progress of the current cycle across all sources). */
    @Query("SELECT source, COUNT(DISTINCT isbn) AS books FROM check_history WHERE COALESCE(confirmedAt, checkedAt) >= :since AND status != 'ERROR' GROUP BY source")
    suspend fun sourceProgress(since: Long): List<SourceCount>
    /** Books per source with any answer ever (never-asked books are what is still missing after a big import). */
    @Query("SELECT source, COUNT(DISTINCT isbn) AS books FROM check_history WHERE status != 'ERROR' AND isbn IN (SELECT isbn FROM books WHERE soldAt IS NULL AND isbn != '') GROUP BY source")
    fun observeEverAsked(): Flow<List<SourceCount>>
    @Query("SELECT * FROM offer_marks")
    fun observeOfferMarks(): Flow<List<OfferMark>>
    @Query("SELECT * FROM offer_marks")
    suspend fun offerMarks(): List<OfferMark>
    @androidx.room.Upsert
    suspend fun setOfferMark(mark: OfferMark)
    @Query("DELETE FROM offer_marks WHERE isbn = :isbn AND source = :source")
    suspend fun clearOfferMark(isbn: String, source: String)
    /** Full stored history of one ISBN for several sources, oldest first (price chart). */
    @Query("SELECT * FROM check_history WHERE isbn = :isbn AND source IN (:sources) ORDER BY checkedAt")
    fun observeHistoryOf(isbn: String, sources: List<String>): Flow<List<CheckHistory>>
    /** Newest row per buyer and ISBN of every further cash buyer (all sources except Momox and marketplaces). */
    @Query("SELECT * FROM check_history WHERE source NOT IN ('momox', 'booklooker', 'ebay', 'werzahltmehr', 'kleinanzeigen', 'buono', 'bookbot') AND id IN (SELECT MAX(id) FROM check_history WHERE source NOT IN ('momox', 'booklooker', 'ebay', 'werzahltmehr', 'kleinanzeigen', 'buono', 'bookbot') GROUP BY source, isbn)")
    fun observeLatestBuyers(): Flow<List<CheckHistory>>
    @Query("SELECT * FROM check_history WHERE source NOT IN ('momox', 'booklooker', 'ebay', 'werzahltmehr', 'kleinanzeigen', 'buono', 'bookbot') AND id IN (SELECT MAX(id) FROM check_history WHERE source NOT IN ('momox', 'booklooker', 'ebay', 'werzahltmehr', 'kleinanzeigen', 'buono', 'bookbot') GROUP BY source, isbn)")
    suspend fun latestBuyers(): List<CheckHistory>
    /** Per source the oldest "last seen" over unsold books (how stale the rotation is). */
    @Query("""SELECT source, MIN(COALESCE(confirmedAt, checkedAt)) AS oldest, COUNT(*) AS books FROM check_history
        WHERE id IN (SELECT MAX(id) FROM check_history GROUP BY source, isbn)
        AND (isbn IN (SELECT isbn FROM books WHERE soldAt IS NULL) OR isbn LIKE 'book:%') GROUP BY source""")
    suspend fun oldestPerSource(): List<SourceAge>
    /** Full history of one ISBN except Momox (price chart). */
    @Query("SELECT * FROM check_history WHERE isbn = :isbn AND source NOT IN ('momox', 'werzahltmehr') ORDER BY checkedAt")
    fun observeOtherHistory(isbn: String): Flow<List<CheckHistory>>
    @Query("SELECT DISTINCT source FROM check_history WHERE isbn = :isbn AND source LIKE :prefix")
    suspend fun sourcesLike(isbn: String, prefix: String): List<String>
    /** Newest row per buyer and ISBN for several sources (further cash buyers). */
    @Query("SELECT * FROM check_history WHERE source IN (:sources) AND id IN (SELECT MAX(id) FROM check_history WHERE source IN (:sources) GROUP BY source, isbn)")
    fun observeLatestOf(sources: List<String>): Flow<List<CheckHistory>>
    @Query("DELETE FROM check_history WHERE source = :source")
    suspend fun deleteSource(source: String)

    @Query("DELETE FROM check_history WHERE isbn IN (:isbns)")
    suspend fun deleteHistoryFor(isbns: List<String>)
    /** Per ISBN and source at most [HISTORY_PER_SOURCE] changes and nothing older than three years. */
    @Query("""DELETE FROM check_history WHERE checkedAt < :cutoff OR id IN (SELECT h.id FROM check_history h WHERE
        (SELECT COUNT(*) FROM check_history n WHERE n.isbn = h.isbn AND n.source = h.source AND
         (n.checkedAt > h.checkedAt OR (n.checkedAt = h.checkedAt AND n.id > h.id))) >= 200)""")
    suspend fun pruneHistoryBefore(cutoff: Long)
    suspend fun pruneHistory() = pruneHistoryBefore(System.currentTimeMillis() - 3L * 365 * 86_400_000L)
}
