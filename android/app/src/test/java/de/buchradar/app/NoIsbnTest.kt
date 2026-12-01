package de.buchradar.app

import de.buchradar.app.data.BookEntity
import de.buchradar.app.data.CheckRun
import de.buchradar.app.domain.BookListQuery
import de.buchradar.app.domain.SaleList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NoIsbnTest {
    private val now = 1_800_000_000_000L
    // A stray status on a book without ISBN must never count as a Momox result.
    private val noIsbn = BookEntity(isbn = "", title = "Vereinsschrift", momoxStatus = "AVAILABLE", currentPriceCents = 500, lastCheckedAt = now, lastAttemptStatus = "ERROR")
    private val withIsbn = BookEntity(isbn = "9780140328721", title = "T", momoxStatus = "AVAILABLE", currentPriceCents = 350, lastCheckedAt = now)

    @Test fun notEligibleForMomox() {
        assertFalse(BookListQuery.momoxEligible(noIsbn))
        assertEquals(listOf(withIsbn), SaleList.eligibleForCheck(listOf(noIsbn, withIsbn)))
    }
    @Test fun noPriceNoErrorNotUnchecked() {
        assertNull(BookListQuery.offeredCents(noIsbn))
        assertFalse(BookListQuery.matchesStatus(noIsbn, BookListQuery.FILTER_ERROR))
        assertFalse(BookListQuery.matchesStatus(noIsbn.copy(lastCheckedAt = null), BookListQuery.FILTER_UNCHECKED))
        assertFalse(BookListQuery.matchesStatus(noIsbn, BookListQuery.FILTER_AVAILABLE))
    }
    @Test fun ownFilterAndStillInAll() {
        assertTrue(BookListQuery.matchesStatus(noIsbn, BookListQuery.FILTER_NO_ISBN))
        assertFalse(BookListQuery.matchesStatus(withIsbn, BookListQuery.FILTER_NO_ISBN))
        assertTrue(BookListQuery.matchesStatus(noIsbn, BookListQuery.FILTER_ALL))
        assertEquals(1, BookListQuery.apply(listOf(noIsbn, withIsbn), "Vereinsschrift", BookListQuery.FILTER_ALL, BookListQuery.SORT_RECENT, false).size)
    }
    @Test fun notInTotals() {
        val totals = BookListQuery.totals(listOf(noIsbn, withIsbn))
        assertEquals(1, totals.availableCount); assertEquals(350L, totals.availableValueCents); assertEquals(0, totals.errorCount)
    }
    @Test fun notInNotifications() {
        val run = CheckRun(total = 1, completed = 1, finishedAt = now, notify = true)
        val decision = MomoxNotificationRules.decide(run, listOf(noIsbn), MomoxNotificationRules.Settings(true, true, false, 1_000), MomoxNotificationRules.State(), now)
        assertNull(decision.notice)
    }
}
