package de.buchradar.app.network

import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import java.text.Normalizer
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Pure rules for booklooker answers (official REST API 2.0). booklooker shows asking prices of other sellers,
 * not buy-back offers, so every text says "Angebotspreise".
 */
object Booklooker {
    /** Asking prices for one ISBN; "used" covers every condition except new (including free-text conditions). */
    data class Overview(val total: Int, val usedCount: Int, val usedMinCents: Int?)
    data class Hit(val title: String, val author: String?, val priceCents: Int)

    /** NOK answers the source distinguishes. */
    enum class Failure { TOKEN, QUOTA, BLOCKED, SERVER, INVALID, UNREADABLE }
    class Answer<T>(val value: T?, val failure: Failure?, val code: String? = null)

    /** At least this many used offers before a price is named in the list. */
    const val MIN_OFFERS = 5
    /** The cheapest used offer must be at least this much above the Momox offer (or above 0 without one). */
    const val MIN_GAP_CENTS = 500

    private val moshi = Moshi.Builder().build()
    private val mapAdapter = moshi.adapter<Map<String, Any?>>(Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java))

    private fun envelope(body: String?): Pair<String?, Any?>? {
        val map = runCatching { mapAdapter.fromJson(body.orEmpty()) }.getOrNull() ?: return null
        return (map["status"] as? String) to map["returnValue"]
    }

    private fun failure(code: Any?): Failure = when (code) {
        "TOKEN_EXPIRED", "TOKEN_UNKNOWN", "TOKEN_MISSING", "AUTHENTICATION_FAILED", "API_KEY_MISSING" -> Failure.TOKEN
        "QUOTA_EXCEEDED" -> Failure.QUOTA
        "TEMPORARILY_BLOCKED" -> Failure.BLOCKED
        "SERVER_DOWN" -> Failure.SERVER
        "INVALID_PARAMETERS" -> Failure.INVALID
        else -> Failure.UNREADABLE
    }

    private fun cents(value: Any?): Int? = when (value) {
        is Number -> (value.toDouble() * 100).roundToInt()
        is String -> value.trim().replace(',', '.').toDoubleOrNull()?.let { (it * 100).roundToInt() }
        else -> null
    }?.takeIf { it > 0 }

    fun parseToken(body: String?): Answer<String> {
        val (status, value) = envelope(body) ?: return Answer(null, Failure.UNREADABLE)
        return if (status == "OK" && value is String && value.isNotBlank()) Answer(value, null)
        else Answer(null, failure(value), value as? String)
    }

    fun parseOverview(body: String?): Answer<Overview> {
        val (status, value) = envelope(body) ?: return Answer(null, Failure.UNREADABLE)
        if (status != "OK") return Answer(null, failure(value), value as? String)
        // An empty answer for one ISBN means "no offers", not a changed format.
        if (value == null || value == "" || (value as? List<*>)?.isEmpty() == true) return Answer(Overview(0, 0, null), null)
        val map = value as? Map<*, *> ?: return Answer(null, Failure.UNREADABLE, value.javaClass.simpleName)
        val total = (map["offers"] as? Number)?.toInt() ?: return Answer(null, Failure.UNREADABLE, "ohne offers")
        val used = (map["conditions"] as? List<*>).orEmpty().mapNotNull { it as? Map<*, *> }
            .filter { (it["condition"] as? Number)?.toInt() != 0 }
        val usedCount = used.sumOf { (it["offers"] as? Number)?.toInt() ?: 0 }
        val usedMin = used.filter { ((it["offers"] as? Number)?.toInt() ?: 0) > 0 }.mapNotNull { cents(it["minPrice"]) }.minOrNull()
        return Answer(Overview(total, usedCount, usedMin), null)
    }

    /**
     * Search hits. The documentation only calls the list "self-explanatory", so field names are matched
     * case-insensitively; hits without a recognisable title or price are dropped.
     */
    fun parseSearch(body: String?): Answer<List<Hit>> {
        val (status, value) = envelope(body) ?: return Answer(null, Failure.UNREADABLE)
        if (status != "OK") return Answer(null, failure(value), value as? String)
        val rows = when (value) {
            is List<*> -> value
            is Map<*, *> -> value.values.firstOrNull { it is List<*> } as? List<*> ?: value.values.toList()
            "", null -> emptyList<Any>()
            // A text instead of a list (e.g. a note that nothing was found, or JSON in a string): no hits for this
            // book, never a reason to stop the whole source; the shape is kept for Diagnose.
            // booklooker sends the hits as JSON inside a text, e.g. {"Book":[{"Author":…,"Title":…}]}.
            is String -> when (val inner = runCatching { moshi.adapter(Any::class.java).fromJson(value) }.getOrNull()) {
                is List<*> -> inner
                is Map<*, *> -> inner.values.firstOrNull { it is List<*> } as? List<*> ?: emptyList<Any>()
                else -> return Answer(emptyList(), null, "Text: " + value.take(120))
            }
            else -> return Answer(emptyList(), null, value.javaClass.simpleName)
        }
        val hits = rows.mapNotNull { row ->
            val fields = (row as? Map<*, *>)?.entries?.associate { (k, v) -> k.toString().lowercase(Locale.ROOT) to v } ?: return@mapNotNull null
            val title = (fields["title"] as? String)?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            val price = (fields["price"] ?: fields["priceeur"] ?: fields["preis"] ?: fields["pricegross"] ?: fields["totalprice"]).let(::cents) ?: return@mapNotNull null
            Hit(title.trim(), (fields["author"] as? String)?.trim()?.takeIf(String::isNotEmpty), price)
        }
        return Answer(hits, null)
    }

    private fun words(text: String?): List<String> = Normalizer.normalize(text.orEmpty().lowercase(Locale.GERMANY), Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "").replace("ß", "ss").split(Regex("[^a-z0-9]+")).filter { it.length >= 3 }

    /**
     * Hits that plausibly are the same work: every significant title word of the book appears in the hit title,
     * and the author's surname appears in the hit author. Without a known author nothing matches.
     */
    fun similar(title: String?, author: String?, hits: List<Hit>): List<Hit> {
        val titleWords = words(title).toSet()
        val surname = words(author?.substringBefore(',')?.trim()?.split(' ')?.let { if (author.contains(',')) it.first() else it.last() }).lastOrNull()
        if (titleWords.isEmpty() || surname == null) return emptyList()
        return hits.filter { hit -> words(hit.title).toSet().containsAll(titleWords) && surname in words(hit.author) }
    }

    /** Detail line for a book with ISBN. */
    fun detail(overview: Overview): String = when {
        overview.usedMinCents == null || overview.usedCount == 0 -> "Bei booklooker derzeit keine gebrauchten Angebote."
        else -> "Bei booklooker ${offers(overview.usedCount)} gebraucht ab ${euro(overview.usedMinCents)} (Angebotspreise ohne Versand)."
    }

    /** "N ähnliche Angebote, X–Y €" for a book without ISBN; the edition is not certainly the same. */
    fun similarDetail(count: Int, minCents: Int, maxCents: Int? = null): String =
        "Bei booklooker ${if (count == 1) "1 ähnliches Angebot" else "$count ähnliche Angebote"} " +
            (if (maxCents != null && maxCents > minCents) "${euro(minCents)} bis ${euro(maxCents)}" else "ab ${euro(minCents)}") +
            " (Angebotspreise; Ausgabe nicht sicher gleich)."

    /** Detail line for a book without ISBN; null when no hit matches title and author. */
    fun similarDetail(matches: List<Hit>): String? {
        if (matches.isEmpty()) return null
        val min = matches.minOf { it.priceCents }
        val max = matches.maxOf { it.priceCents }
        return similarDetail(matches.size, min, max)
    }

    /** Whether booklooker asking prices are clearly above Momox (same thresholds as the eBay hint). */
    fun clearlyAbove(overview: Overview?, momoxOfferCents: Int?): Boolean {
        val min = overview?.usedMinCents ?: return false
        return overview.usedCount >= MIN_OFFERS && min >= (momoxOfferCents ?: 0) + MIN_GAP_CENTS
    }

    /** The same check from a stored lookup; older than [maxAgeMillis] counts as unknown. */
    fun clearlyAbove(checkedAt: Long, offers: Int?, minCents: Int?, momoxOfferCents: Int?, now: Long, maxAgeMillis: Long = 3 * 86_400_000L): Boolean =
        now - checkedAt <= maxAgeMillis && clearlyAbove(Overview(offers ?: 0, offers ?: 0, minCents), momoxOfferCents)

    /** History key for a book without ISBN (title-and-author matches); never mixed with ISBN rows. */
    fun bookKey(bookId: String) = "book:$bookId"

    /** ISBNs of unsold books whose last booklooker lookup is missing or at least [intervalMillis] old. */
    fun due(books: List<Pair<String, Long?>>, lastChecked: Map<String, Long>, now: Long, intervalMillis: Long = 86_400_000L): List<String> =
        books.filter { (isbn, soldAt) -> isbn.isNotBlank() && soldAt == null }.map { it.first }.distinct()
            .filter { isbn -> lastChecked[isbn]?.let { now - it >= intervalMillis } ?: true }
            // Oldest first, never checked at the very front: a long list rotates instead of always the same books.
            .sortedBy { lastChecked[it] ?: Long.MIN_VALUE }

    private fun offers(count: Int) = if (count == 1) "1 Angebot" else "$count Angebote"

    fun euro(cents: Int): String = NumberFormat.getCurrencyInstance(Locale.GERMANY).format(cents / 100.0).replace('\u202F', '\u00A0').replace(' ', '\u00A0')
}

/** Sliding-window limiter well below booklooker's 50 calls per 10 minutes, with a gap between calls. */
class CallLimiter(private val maxCalls: Int = 30, private val windowMillis: Long = 10 * 60_000L, private val gapMillis: Long = 3_000L) {
    private val calls = ArrayDeque<Long>()

    /** Milliseconds to wait before the next call may start at [now]. */
    @Synchronized
    fun waitMillis(now: Long): Long {
        while (calls.isNotEmpty() && now - calls.first() >= windowMillis) calls.removeFirst()
        val byGap = calls.lastOrNull()?.let { it + gapMillis - now } ?: 0L
        val byWindow = if (calls.size >= maxCalls) calls.first() + windowMillis - now else 0L
        return maxOf(0L, byGap, byWindow)
    }

    @Synchronized
    fun record(now: Long) { calls.addLast(now) }
}
