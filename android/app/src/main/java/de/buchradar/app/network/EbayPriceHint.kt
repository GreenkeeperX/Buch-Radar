package de.buchradar.app.network

import java.text.NumberFormat
import java.text.Normalizer
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Pure evaluation of eBay asking prices (used books, one ISBN) into a calm hint. Asking prices are not sale
 * prices, so the hint only says that offering the book elsewhere might be worth it.
 */
object EbayPriceHint {
    /** A price is named only from this many comparable used offers of the exact ISBN. */
    const val MIN_COMPARABLE = 5
    /** The lower quartile must be at least this much above the Momox offer (or above 0 without offer). */
    const val MIN_GAP_CENTS = 500

    private val lotWords = Regex("(?i)konvolut|\\bpaket\\b|sammlung|\\bset\\b|\\d+\\s*(x\\s*)?bücher|bücherpaket|\\blot\\b")

    private val lotWords2 = Regex("(?i)\\b\\d+\\s*x\\s*[a-zäöü]|\\b(zwei|drei|vier|fünf)\\s+bücher")
    /** Study aids, audio books and films share title and author with the book but are something else. */
    private val otherWords = Regex("(?i)interpretation|lektüreschlüssel|erläuterung|lektürehilfe|lösung|unterrichtsmaterial|arbeitsheft|hörbuch|hörspiel|\\bcd\\b|\\bdvd\\b|blu-?ray|poster")

    /** Lots and bundles are not comparable with one book. */
    fun isLot(title: String?): Boolean = title != null && (lotWords.containsMatchIn(title) || lotWords2.containsMatchIn(title))

    /** [byTitle]: found by title and author, not by the exact ISBN; the edition is not certainly the same. */
    data class Summary(val count: Int, val lowCents: Int, val highCents: Int, val medianCents: Int, val byTitle: Boolean = false)

    private fun words(text: String?): List<String> = Normalizer.normalize(text.orEmpty().lowercase(Locale.GERMANY), Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "").replace("ß", "ss").split(Regex("[^a-z0-9]+")).filter { it.length >= 3 }

    private fun tokens(text: String?): List<String> = Normalizer.normalize(text.orEmpty().lowercase(Locale.GERMANY), Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "").replace("ß", "ss").split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }

    /** Genre words in subtitles that listings usually leave out. */
    private val genericWords = setOf("roman", "romane", "erzahlung", "erzahlungen", "novelle", "thriller", "krimi", "kriminalroman",
        "taschenbuch", "ausgabe", "gedichte", "und", "ein", "eine", "the", "and")
    private val romanNumeral = Regex("[ivxlc]+")

    /**
     * Words of the whole title, subtitle included (it often names the book in a series), without genre words;
     * short words such as "Es" and numbers stay.
     */
    fun titleWords(title: String?): List<String> = tokens(title).filter { it.length >= 2 || it.all(Char::isDigit) || romanNumeral.matches(it) }
        .filter { it !in genericWords }.distinct()

    /** Surname from "Vorname Nachname" or "Nachname, Vorname"; null without author. */
    fun surname(author: String?): String? {
        val first = author?.split(';', '/', '&')?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val name = if (first.contains(',')) first.substringBefore(',') else first.substringAfterLast(' ')
        return words(name).lastOrNull()
    }

    /**
     * Title-search offers that plausibly are the same work: every significant word of the book title (before a
     * subtitle) and the author's surname appear in the offer title; lots, study aids and audio books are left out.
     */
    fun similar(title: String?, author: String?, items: List<EbayItem>): List<EbayItem> {
        val titleWords = titleWords(title).toSet()
        val surname = surname(author)
        if (titleWords.isEmpty() || surname == null) return emptyList()
        return items.filter { item ->
            val offer = tokens(item.title).toSet()
            offer.containsAll(titleWords) && surname in offer && !isLot(item.title) && !otherWords.containsMatchIn(item.title.orEmpty())
        }
    }

    /** Quartiles and median after removing outliers (1.5 × IQR); null without prices. */
    fun summarize(pricesCents: List<Int>): Summary? {
        val sorted = pricesCents.filter { it > 0 }.sorted()
        if (sorted.isEmpty()) return null
        if (sorted.size < MIN_COMPARABLE) return Summary(sorted.size, sorted.first(), sorted.last(), median(sorted))
        val q1 = quantile(sorted, 0.25); val q3 = quantile(sorted, 0.75); val iqr = q3 - q1
        val kept = sorted.filter { it >= q1 - 1.5 * iqr && it <= q3 + 1.5 * iqr }
        return Summary(kept.size, quantile(kept, 0.25).roundToInt(), quantile(kept, 0.75).roundToInt(), median(kept))
    }

    /**
     * Text for the book details, or null when nothing is worth saying. With enough offers it names the lower
     * quartile ("ab etwa"), and only when that is clearly above what Momox pays.
     */
    fun hint(summary: Summary?, momoxOfferCents: Int?, seenAt: Long? = null): String? {
        if (summary == null) return null
        val stand = seenAt?.let { " Stand " + java.text.SimpleDateFormat("dd.MM.", Locale.GERMANY).format(java.util.Date(it)) } ?: ""
        val kind = if (summary.byTitle) "ähnliche Angebote, Ausgabe nicht sicher gleich" else "Angebotspreise"
        if (summary.count < MIN_COMPARABLE) return if (momoxOfferCents == null)
            (if (summary.byTitle) "Bei eBay vereinzelt ähnlich angeboten." else "Bei eBay vereinzelt angeboten.") + stand else null
        if (summary.lowCents < (momoxOfferCents ?: 0) + MIN_GAP_CENTS) return null
        return "Bei eBay gebraucht ${summary.count} Angebote ab etwa ${euro(summary.lowCents / 100 * 100)} ohne Versand ($kind).$stand Woanders anbieten lohnt sich vielleicht."
    }

    /** Ask eBay only for books with an ISBN that Momox does not buy or pays little for (below 3 €). */
    fun worthAsking(hasIsbn: Boolean, momoxOfferCents: Int?): Boolean = hasIsbn && (momoxOfferCents == null || momoxOfferCents < 300)

    private fun median(sorted: List<Int>) = quantile(sorted, 0.5).roundToInt()

    private fun quantile(sorted: List<Int>, q: Double): Double {
        val position = (sorted.size - 1) * q
        val lower = sorted[position.toInt()]; val upper = sorted[minOf(sorted.size - 1, position.toInt() + 1)]
        return lower + (upper - lower) * (position - position.toInt())
    }

    private fun euro(cents: Int) = NumberFormat.getCurrencyInstance(Locale.GERMANY).apply { maximumFractionDigits = 0 }
        .format(cents / 100.0).replace(' ', ' ')
}
