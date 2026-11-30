package de.buchradar.app.network

import android.content.Context
import de.buchradar.app.data.BookEntity

/** Title-and-author lookup at booklooker for books without ISBN; at most once a day per book. */
object BooklookerSimilar {
    private const val PREFS = "buchradar_booklooker_similar"
    private const val DAY = 86_400_000L

    /** Detail line or null; cached per book, so opening the details again makes no request. */
    suspend fun line(context: Context, book: BookEntity): String? {
        val title = book.title?.takeIf(String::isNotBlank) ?: return null
        val author = book.author?.takeIf(String::isNotBlank) ?: return null
        if (!BooklookerSource.enabled()) return null
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val cacheKey = "${book.id}|$title|$author".hashCode().toString()
        prefs.getString(cacheKey, null)?.split('|', limit = 2)?.let { (at, line) ->
            if (System.currentTimeMillis() - (at.toLongOrNull() ?: 0L) < DAY) return line.ifEmpty { null }
        }
        val answer = try { BooklookerSource.search(context, title, author) } catch (_: BooklookerStop) { null } ?: return null
        val hits = answer.value ?: return null
        val line = Booklooker.similarDetail(Booklooker.similar(title, author, hits))
        prefs.edit().putString(cacheKey, "${System.currentTimeMillis()}|${line.orEmpty()}").apply()
        return line
    }
}
