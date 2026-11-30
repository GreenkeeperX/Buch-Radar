package de.buchradar.app

import de.buchradar.app.scanner.OcrPiece
import de.buchradar.app.scanner.PhotoClassifier
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoClassifierTest {
    private fun piece(text: String, x: Float, angle: Float) = OcrPiece(text, x, 100f, x + 40f, 600f, angle)
    private fun line(text: String, y: Float) = OcrPiece(text, 100f, y, 900f, y + 30f, 0f)

    @Test fun imprintWithAFewVerticalMisreadsIsNoShelf() {
        val imprint = listOf("Originalausgabe", "© 2019 Beispielverlag", "Alle Rechte vorbehalten", "Druck: Beispieldruck",
            "ISBN 978-3-12-517154-1", "www.beispielverlag.de").mapIndexed { i, t -> line(t, 100f + i * 40) }
        val misreads = listOf(piece("lliI", 50f, 90f), piece("Il", 980f, 270f))
        val all = imprint + misreads
        assertTrue(PhotoClassifier.looksLikeBookPage(imprint))
        assertFalse(PhotoClassifier.looksLikeShelf(imprint, all, all.map { listOf(it) }))
    }

    @Test fun spinesStandingUpAreAShelf() {
        val spines = listOf("Der Vorleser Schlink", "Effi Briest Fontane", "Momo Michael Ende", "Krabat Preußler")
            .mapIndexed { i, t -> piece(t, 100f + i * 120, 90f) }
        assertTrue(PhotoClassifier.looksLikeShelf(emptyList(), spines, spines.map { listOf(it) }))
    }

    @Test fun twoVerticalGroupsAreNotEnough() {
        val spines = listOf(piece("Der Vorleser", 100f, 90f), piece("Effi Briest", 300f, 90f))
        assertFalse(PhotoClassifier.looksLikeShelf(emptyList(), spines, spines.map { listOf(it) }))
    }
}
