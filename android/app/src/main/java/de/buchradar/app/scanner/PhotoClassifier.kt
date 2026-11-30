package de.buchradar.app.scanner

import kotlin.math.abs

/** Pure rules that decide, on a still photo, between one book (cover or page) and a shelf of spines. */
internal object PhotoClassifier {
    private val pageWords = Regex("(?i)\\b(auflage|alle rechte|rechte vorbehalten|copyright|verlag|druck|gedruckt|isbn|printed|edition)\\b|©")

    private fun isVertical(piece: OcrPiece) = abs(piece.angle % 180) in 55f..125f

    /**
     * Upright text of a book page or imprint (many horizontal lines, typical imprint words) or a cover with
     * clearly horizontal text: such a photo is never a shelf, and rotated passes are not needed.
     */
    fun looksLikeBookPage(upright: List<OcrPiece>): Boolean {
        val horizontal = upright.filterNot(::isVertical)
        if (horizontal.any { pageWords.containsMatchIn(it.text) }) return true
        return horizontal.size >= 6 && horizontal.sumOf { p -> p.text.count(Char::isLetter) } >= 60
    }

    /**
     * A shelf needs most text (by letters) standing vertically in at least three separate groups. A page or
     * imprint is mostly horizontal text, so a few vertical misreadings no longer turn it into a shelf.
     */
    fun looksLikeShelf(upright: List<OcrPiece>, all: List<OcrPiece>, groups: List<List<OcrPiece>>): Boolean {
        val letters = { p: OcrPiece -> p.text.count(Char::isLetter) }
        val total = all.sumOf(letters).coerceAtLeast(1)
        val verticalShare = all.filter(::isVertical).sumOf(letters).toFloat() / total
        val verticalGroups = groups.count { group -> group.count(::isVertical) * 2 >= group.size }
        return verticalShare >= 0.6f && verticalGroups >= 3
    }
}
