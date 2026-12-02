package de.buchradar.app

import de.buchradar.app.data.BookEntity
import de.buchradar.app.domain.BookListQuery
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CrossSourceFilterTest {
    private val momoxNo = BookEntity("9783125171541", "A", null, null, momoxStatus = "NOT_AVAILABLE", lastCheckedAt = 1, id = "a")
    private val unchecked = BookEntity("9780140328721", "B", null, null, id = "b")

    @After fun reset() { BookListQuery.buyableIds = emptySet(); BookListQuery.answeredIsbns = emptySet(); BookListQuery.buyingIsbns = emptySet(); BookListQuery.failedIsbns = emptySet() }

    @Test fun anotherBuyerMakesItBoughtNotNoBuy() {
        BookListQuery.buyableIds = setOf("a"); BookListQuery.buyingIsbns = setOf(momoxNo.isbn); BookListQuery.answeredIsbns = setOf(momoxNo.isbn)
        assertTrue(BookListQuery.matchesStatus(momoxNo, BookListQuery.FILTER_AVAILABLE))
        assertFalse(BookListQuery.matchesStatus(momoxNo, BookListQuery.FILTER_UNAVAILABLE))
    }

    @Test fun noBuyOnlyWhenNobodyBuys() = assertTrue(BookListQuery.matchesStatus(momoxNo, BookListQuery.FILTER_UNAVAILABLE))

    @Test fun answerFromAnyBuyerEndsUnchecked() {
        assertTrue(BookListQuery.matchesStatus(unchecked, BookListQuery.FILTER_UNCHECKED))
        BookListQuery.answeredIsbns = setOf(unchecked.isbn)
        assertFalse(BookListQuery.matchesStatus(unchecked, BookListQuery.FILTER_UNCHECKED))
    }

    @Test fun failureOfAnySourceShowsUnderErrors() {
        BookListQuery.failedIsbns = setOf(unchecked.isbn)
        assertTrue(BookListQuery.matchesStatus(unchecked, BookListQuery.FILTER_ERROR))
    }
}
