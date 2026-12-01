package de.buchradar.app.domain

import net.creativecouple.validation.isbn.ISBN

object BookIdentity {
    fun canonicalIsbn(value: String?): String? = value?.let {
        runCatching { ISBN.valueOf(it.trim()).toCompactString() }.getOrNull()
    }

    // Up to two separators between digits: OCR often reads a hyphen as '.' or '–', or adds a
    // space next to it ("3-12.5 17154-7"). The check digit rejects accidental joins.
    private const val SEP = "[ \\t.\\-–]{0,2}"
    private val isbnPattern = Regex(
        "(?<![0-9Xx])(?:97[89]$SEP(?:[0-9]$SEP){9}[0-9]|(?:[0-9]$SEP){9}[0-9Xx])(?![0-9Xx])"
    )

    // Characters that barcode stripes and OCR confusions produce in the printed EAN line.
    // One character class including the space: a repeated group here recursed per repetition in
    // java.util.regex and overflowed the stack on long stripe noise.
    private val barcodeRun = Regex("[0-9OoIl|!gSB\"'` ]+")

    private val isbnLabel = Regex("(?i)\\bISBN(?:-1[03])?\\b")

    /** One ISBN found in text; [labelled] when "ISBN" stands before it in the same line. */
    data class IsbnCandidate(val isbn: String, val labelled: Boolean, val printedAs13: Boolean)

    /**
     * All plausible ISBNs in [text], line by line (never joined across lines). An ISBN-10 without the
     * "ISBN" label must be written without spaces (contiguous or hyphenated): print-run lines such as
     * "9 8 7 6 5 4 3 2 1 2020" otherwise yield checksum-valid numbers about one time in ten.
     */
    fun isbnCandidates(text: String): List<IsbnCandidate> = text.take(4_000).lineSequence().flatMap { line ->
        val labelAt = isbnLabel.find(line)?.range?.first
        val direct = isbnPattern.findAll(line).mapNotNull { match ->
            val digits = match.value.filter { it.isDigit() || it == 'X' || it == 'x' }.uppercase()
            val labelled = labelAt != null && labelAt < match.range.first
            if (digits.length == 10 && !labelled && match.value.any(Char::isWhitespace)) return@mapNotNull null
            canonicalIsbn(digits)?.let { IsbnCandidate(it, labelled, printedAs13 = digits.length == 13) }
        }.toList()
        // A line can hold a printed ISBN and a barcode line of another edition; keep both.
        (direct + barcodeLineIsbns(line).map { IsbnCandidate(it, labelled = labelAt != null, printedAs13 = true) }).asSequence()
    }.groupBy { it.isbn }.map { (isbn, found) -> IsbnCandidate(isbn, found.any { it.labelled }, found.any { it.printedAs13 }) }

    /**
     * Candidates of the best tier: labelled ISBNs win; without a label, 978/979 numbers win over bare
     * ISBN-10s. Several entries in the result are real alternatives (e.g. hardcover and paperback).
     */
    fun rankedIsbns(text: String): List<String> {
        val all = isbnCandidates(text)
        val tier = all.filter { it.labelled }.ifEmpty { all.filter { it.printedAs13 }.ifEmpty { all } }
        return tier.map { it.isbn }
    }

    fun isbnsInText(text: String): List<String> = isbnCandidates(text).map { it.isbn }

    /** An ISBN worth taking without asking: 978/979 or labelled, and the only one of the best tier. */
    fun confidentIsbn(text: String): String? {
        val all = isbnCandidates(text)
        val tier = all.filter { it.labelled }.ifEmpty { all.filter { it.printedAs13 } }
        return tier.singleOrNull()?.isbn
    }

    /**
     * The ISBN encoded in a barcode or QR code: an EAN-13 must be 978/979; a QR code counts only with a
     * 13-digit 978/979 number or an explicit "isbn" parameter, never with an arbitrary ID.
     */
    fun isbnFromCode(raw: String?, qr: Boolean): String? {
        if (raw == null) return null
        val compact = canonicalIsbn(raw)?.takeIf { it.startsWith("978") || it.startsWith("979") }
        if (!qr) return compact
        return compact ?: Regex("(?i)isbn[=:/ ]*([0-9Xx-]{10,17})").find(raw)?.groupValues?.get(1)?.let(::canonicalIsbn)
            ?: Regex("(?<![0-9])97[89][0-9]{10}(?![0-9])").findAll(raw).map { it.value }.distinct().singleOrNull()?.let(::canonicalIsbn)
    }

    /**
     * Recovers an EAN-13 from the human-readable line under a barcode, e.g. `9ll783125171541`
     * (stripes read as `l`) or `g"780863"815805`. A candidate is one or more whole, adjacent
     * space-separated groups (`9 780863 815805`) that map to exactly 13 digits; a valid number
     * inside a longer identifier (`197801403287219`) is never cut out. Only runs with at least
     * nine real digits are considered, and only 978/979 numbers with a valid check digit count.
     */
    internal fun barcodeLineIsbns(line: String): List<String> = barcodeRun.findAll(line).flatMap { run ->
        if (run.value.count(Char::isDigit) < 9) return@flatMap emptySequence()
        val groups = run.value.split(' ').filter(String::isNotEmpty)
        fun mapped(group: String, stripesAsOne: Boolean) = buildString {
            for (c in group) when (c) {
                in '0'..'9' -> append(c)
                'O', 'o' -> append('0')
                'g' -> append('9')
                'S' -> append('5')
                'B' -> append('8')
                'I', 'l', '|', '!' -> if (stripesAsOne) append('1')
                else -> Unit
            }
        }
        sequenceOf(false, true).flatMap { stripesAsOne ->
            // Groups without digits (pure stripe noise) are dropped first, so every window step adds
            // at least one digit and a window never grows past 13: linear in the line length.
            val digits = groups.map { mapped(it, stripesAsOne) }.filter(String::isNotEmpty)
            val found = mutableListOf<String>()
            for (start in digits.indices) {
                val window = StringBuilder()
                for (end in start until digits.size) {
                    window.append(digits[end])
                    if (window.length > 13) break
                    if (window.length == 13 && (window.startsWith("978") || window.startsWith("979"))) {
                        canonicalIsbn(window.toString())?.let(found::add)
                        break
                    }
                }
            }
            found.asSequence()
        }
    }.distinct().toList()

    fun unambiguousIsbn(text: String): String? = rankedIsbns(text).singleOrNull()
}
