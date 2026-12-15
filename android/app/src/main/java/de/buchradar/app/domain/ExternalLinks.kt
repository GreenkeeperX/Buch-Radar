package de.buchradar.app.domain

import java.text.Normalizer
import java.util.Locale

/**
 * Public pages to look at a book at a source, checked 01.12.2026 with ISBN 9783551354013 (BUONO book page 15.12.2026). Where a page cannot take
 * the ISBN from its address, the app opens the page and puts the ISBN on the clipboard ([copyIsbn]). No login,
 * basket or tracking parameters; marketplaces open their search, never a single ad.
 */
object ExternalLinks {
    data class Link(val name: String, val url: String, val copyIsbn: Boolean, val bulkPage: Boolean = false)

    private fun slug(text: String) = Normalizer.normalize(text.lowercase(Locale.GERMANY), Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "").replace("ß", "ss").replace(Regex("[^a-z0-9]+"), "-").trim('-').take(60)

    /** Pages that take several ISBNs at once (pasted from the clipboard; the app never fills a basket). */
    private val bulk = mapOf(
        "rebuy" to "https://www.rebuy.de/verkaufen/bulk-isbn",
        "buchmaxe" to "https://www.buchmaxe.de/de/Batchabfrage.aspx",
        "buchlando" to "https://buchlando-buchankauf.de/",
        "werzahltmehr" to "https://www.werzahltmehr.de/medienvergleich",
    )

    fun forSource(source: String, name: String, isbn: String?, title: String?, author: String?): Link? {
        val key = source.removePrefix("wzm-")
        return when {
            key == "momox" && isbn != null -> Link(name, "https://www.momox.de/offer/$isbn", false)
            key == "bookbot" && isbn != null -> Link(name, "https://bookbot.de/p/q/$isbn", false)
            key == "booklooker" && isbn != null -> Link(name, "https://www.booklooker.de/B%C3%BCcher/Angebote/isbn=$isbn", false)
            key == "booklooker" && title != null -> Link(name, "https://www.booklooker.de/B%C3%BCcher/Angebote/titel=" +
                java.net.URLEncoder.encode(title, "UTF-8") + (author?.let { "&autor=" + java.net.URLEncoder.encode(it, "UTF-8") } ?: ""), false)
            key == "kleinanzeigen" && title != null -> Link(name, "https://www.kleinanzeigen.de/s-buecher-zeitschriften/${slug(listOfNotNull(title, author?.substringBefore(',')).joinToString(" "))}/k0c76", false)
            isbn == null -> null
            key in bulk -> Link(name, bulk.getValue(key), true, bulkPage = true)
            key == "studibuch" -> Link(name, "https://verkauf.studibuch.de/", true)
            key == "zoxs" -> Link(name, "https://www.zoxs.de/verkaufen/buecher-ankauf.html", true)
            key == "1000books" -> Link(name, "https://ankauf.1000books.de/", true)
            key == "buono" -> Link(name, "https://getbuono.com/b/$isbn", false)
            key == "bonavendi" -> Link(name, "https://www.bonavendi.de/verkaufen/buecher/", true)
            // Buyers only known through Werzahltmehr: its comparison shows them.
            source.startsWith("wzm-") -> Link("Werzahltmehr", bulk.getValue("werzahltmehr"), true, bulkPage = true)
            else -> null
        }
    }

    /** Start page of a source, e.g. to clear a block there by hand (the app never takes over cookies from it). */
    fun home(source: String): String? = when (source.removePrefix("wzm-")) {
        "momox" -> "https://www.momox.de/"; "rebuy" -> "https://www.rebuy.de/verkaufen/buecher"; "studibuch" -> "https://verkauf.studibuch.de/"
        "buchlando" -> "https://buchlando-buchankauf.de/"; "buchmaxe" -> "https://www.buchmaxe.de/"; "werzahltmehr" -> "https://www.werzahltmehr.de/medienvergleich"
        "booklooker" -> "https://www.booklooker.de/"; "kleinanzeigen" -> "https://www.kleinanzeigen.de/"; "buono" -> "https://getbuono.com/"
        "bookbot" -> "https://bookbot.de/book-scanner"; "ebay" -> "https://www.ebay.de/"; else -> null
    }

    /** Section action in "Nach Ankäufer": a page for several ISBNs, else null (then only "ISBNs kopieren"). */
    fun bulkPage(source: String): String? = bulk[source.removePrefix("wzm-")] ?: if (source.startsWith("wzm-")) bulk["werzahltmehr"] else null
}
