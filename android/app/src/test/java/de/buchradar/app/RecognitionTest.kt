package de.buchradar.app

import de.buchradar.app.scanner.*
import org.junit.Assert.*
import org.junit.Test

class RecognitionTest {
    @Test fun publisherAndFragmentGroupsAreNotBooks() {
        assertFalse(isUsefulSpineText("Hanser"))
        assertFalse(isUsefulSpineText("dty !"))
        assertFalse(isUsefulSpineText("BROCKHAUS LEIPZIG"))
        assertTrue(isUsefulSpineText("Tom Reiss"))
        assertTrue(isUsefulSpineText("DER ORIENTALIST\nHanser"))
        assertTrue(isUsefulSpineText("Hofstadter Gödel, Escher, Bach"))
    }
    @Test fun adjacentSpinesStaySeparateAndIdenticalNamesAreNotDeduplicated() {
        val pieces = listOf(
            OcrPiece("Hugo", 10f, 10f, 30f, 50f, 90f),
            OcrPiece("Notre Dame", 10f, 60f, 30f, 150f, 90f),
            OcrPiece("Hugo", 40f, 10f, 60f, 50f, 90f),
            OcrPiece("Les Misérables", 40f, 60f, 60f, 150f, 90f))
        val groups = groupSpines(pieces, 100, 300)
        assertEquals(2, groups.size)
        assertTrue(groups.all { group -> group.any { it.text == "Hugo" } })
    }

    @Test fun spineStutterIsRemovedButDistinctLinesStay() {
        assertEquals("NANSEN\nIN NACHT UND EIS", cleanSpineText("NANSEN NANSEN\nIN NACHT UND EIS"))
        assertEquals("Transhimalaja", cleanSpineText("Transhimalaa Transhimalaja"))
        assertEquals("Sven Hedin\nTranshimalaja", cleanSpineText("Sven Hedin\nHedin\nTranshimalaja"))
        assertEquals("Georg Christoph Lichtenberg\nWagnis der Aufklärung",
            cleanSpineText("Georg Christoph Lichtenberg\nWagnis der Aufklärung"))
        assertEquals("Band 1\nBand 2", cleanSpineText("Band 1\nBand 2"))
        assertEquals("Band 1\nBand 12", cleanSpineText("Band 1\nBand 12"))
        assertEquals("IT\nIllustrated Edition", cleanSpineText("IT\nIllustrated Edition"))
        assertEquals("ISBN 3125171547 3123171547", cleanSpineText("ISBN 3125171547 3123171547"))
    }
}
