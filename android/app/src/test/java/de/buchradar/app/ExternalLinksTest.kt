package de.buchradar.app

import de.buchradar.app.domain.ExternalLinks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalLinksTest {
    private val isbn = "9783551354013"

    @Test fun directPagesWithIsbn() {
        assertEquals("https://www.momox.de/offer/$isbn", ExternalLinks.forSource("momox", "Momox", isbn, null, null)!!.url)
        assertEquals("https://bookbot.de/p/q/$isbn", ExternalLinks.forSource("bookbot", "Bookbot", isbn, null, null)!!.url)
        assertEquals("https://getbuono.com/b/$isbn", ExternalLinks.forSource("buono", "BUONO", isbn, null, null)!!.url)
        assertFalse(ExternalLinks.forSource("momox", "Momox", isbn, null, null)!!.copyIsbn)
    }

    @Test fun pagesWithoutIsbnInTheAddressCopyIt() {
        val rebuy = ExternalLinks.forSource("rebuy", "rebuy", isbn, null, null)!!
        assertTrue(rebuy.copyIsbn); assertTrue(rebuy.bulkPage)
        assertEquals("Werzahltmehr", ExternalLinks.forSource("wzm-resell-radar", "Resell-Radar", isbn, null, null)!!.name)
        assertEquals("https://www.rebuy.de/verkaufen/bulk-isbn", ExternalLinks.forSource("wzm-rebuy", "rebuy", isbn, null, null)!!.url)
    }

    @Test fun marketplacesSearchNeverAnAd() {
        assertEquals("https://www.kleinanzeigen.de/s-buecher-zeitschriften/harry-potter-und-der-stein-der-weisen-rowling/k0c76",
            ExternalLinks.forSource("kleinanzeigen", "Kleinanzeigen", isbn, "Harry Potter und der Stein der Weisen", "Rowling, J. K.")!!.url)
        assertNull(ExternalLinks.forSource("studibuch", "Studibuch", null, "T", "A"))
        assertNull(ExternalLinks.bulkPage("studibuch"))
        assertEquals("https://www.buchmaxe.de/de/Batchabfrage.aspx", ExternalLinks.bulkPage("buchmaxe"))
    }
}
