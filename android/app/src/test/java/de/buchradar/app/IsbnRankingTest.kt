package de.buchradar.app

import de.buchradar.app.domain.BookIdentity
import de.buchradar.app.scanner.LiveIsbnGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class IsbnRankingTest {
    @Test fun printRunLinesAreNoIsbn() {
        // Several print-run lines that contain checksum-valid digit sequences when spaces are ignored.
        listOf("9 8 7 6 5 4 3 2 1  2020 2019", "6 5 4 3 2 1  2020", "10 9 8 7 6 5 4 3 2 1").forEach {
            assertEquals(it, emptyList<String>(), BookIdentity.isbnsInText(it))
        }
    }

    @Test fun labelledIsbn10MayContainSpaces() =
        assertEquals(1, BookIdentity.isbnsInText("ISBN 3 12 517154 7").size)

    @Test fun labelledBeatsBareNumber() =
        assertEquals(listOf("9783125171541"), BookIdentity.rankedIsbns("Bestellnr. 0140328726\nISBN 978-3-12-517154-1"))

    @Test fun twoLabelledEditionsAreAChoice() =
        assertEquals(2, BookIdentity.rankedIsbns("ISBN 978-3-12-517154-1 (geb.)\nISBN 978-0-14-032872-1 (TB)").size)

    @Test fun confidentNeedsLabelOr978() {
        assertNull(BookIdentity.confidentIsbn("Tel. 0140328726"))
        assertEquals("9780140328721", BookIdentity.confidentIsbn("978-0-14-032872-1"))
    }

    @Test fun qrNeedsIsbnParameterOr978() {
        assertNull(BookIdentity.isbnFromCode("https://example.org/item/0140328726", qr = true))
        assertEquals("9780140328721", BookIdentity.isbnFromCode("https://example.org/?isbn=9780140328721", qr = true))
        assertEquals("9780140328721", BookIdentity.isbnFromCode("9780140328721", qr = false))
        assertNull(BookIdentity.isbnFromCode("4006381333931", qr = false))
    }

    @Test fun gateTakesTwoOfThree() {
        val window = ArrayDeque<String?>()
        assertNull(LiveIsbnGate.observe(window, "9780140328721"))
        assertNull(LiveIsbnGate.observe(window, null))
        assertEquals("9780140328721", LiveIsbnGate.observe(window, "9780140328721"))
    }

    @Test fun gateNeedsTheSameNumber() {
        val window = ArrayDeque<String?>()
        assertNull(LiveIsbnGate.observe(window, "9780140328721"))
        assertNull(LiveIsbnGate.observe(window, "9783125171541"))
        assertNull(LiveIsbnGate.observe(window, null))
    }
}
