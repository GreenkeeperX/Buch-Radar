package de.buchradar.app.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BuyerParsersTest {
    private fun fixture(name: String) = javaClass.classLoader!!.getResource(name)!!.readText()
    private val sample = "9783551354013"
    private val second = "9783423214124"

    @Test fun studibuchPriceInEuroString() {
        assertEquals(Rebuy.Offer(Rebuy.Status.BUYS, 4), BuyerParsers.studibuch(fixture("studibuch-price-sample.json"), sample))
        assertEquals(Rebuy.Status.NOT_BUYING, BuyerParsers.studibuch("""{"status":"ok","ean":"$sample","BP":"0.00"}""", sample)!!.status)
        assertEquals(Rebuy.Status.NOT_BUYING, BuyerParsers.studibuch("""{"status":"ok","ean":"$sample","BP":"1.00","blocked":true}""", sample)!!.status)
        assertEquals(Rebuy.Status.UNKNOWN, BuyerParsers.studibuch("""{"status":"notfound"}""", sample)!!.status)
        // Studibuch marks books it does not buy with BP "-1.00".
        assertEquals(Rebuy.Status.NOT_BUYING, BuyerParsers.studibuch("""{"status":"ok","ean":"$sample","BP":"-1.00","stock":0}""", sample)!!.status)
        assertEquals(Rebuy.Status.UNKNOWN, BuyerParsers.studibuch("""{"status":"ok","ean":"$second","BP":"2.00"}""", sample)!!.status)
        assertNull(BuyerParsers.studibuch("<html>", sample))
        assertEquals(1_000, BuyerParsers.studibuchMinCents("""{"settings":{"shipping_label_min_value":{"value":10,"type":"number"}}}"""))
    }

    @Test fun buchlandoBatch() {
        val offers = BuyerParsers.buchlando(fixture("buchlando-lookup-sample.json"), listOf(sample, second, "9780140328721"))!!
        assertEquals(Rebuy.Offer(Rebuy.Status.BUYS, 48), offers[sample])
        assertEquals(Rebuy.Status.NOT_BUYING, offers[second]!!.status)
        assertEquals(Rebuy.Status.UNKNOWN, offers["9780140328721"]!!.status)
        assertEquals(2_000, BuyerParsers.buchlandoMinCents("""{"minCartValue":20,"shippingInfo":"x"}"""))
        assertNull(BuyerParsers.buchlando("""{"error":"x"}""", listOf(sample)))
    }

    @Test fun buchmaxeFormAndResult() {
        val form = """<form><input type="hidden" name="__VIEWSTATE" id="v" value="a&amp;b" /><textarea name="ctl00${'$'}ctl00${'$'}cpContent${'$'}txtMassRequest"></textarea></form>"""
        val fields = BuyerParsers.buchmaxeForm(form, listOf(sample, second))!!
        assertEquals("a&b", fields["__VIEWSTATE"])
        assertEquals("$sample\n$second", fields["ctl00\$ctl00\$cpContent\$txtMassRequest"])
        assertNull(BuyerParsers.buchmaxeForm("<html>Wartung</html>", listOf(sample)))

        val offers = BuyerParsers.buchmaxe(fixture("buchmaxe-result-sample.html"), listOf(sample, second, "9780140328721"))!!
        assertEquals(Rebuy.Offer(Rebuy.Status.BUYS, 125), offers[second])
        assertEquals(Rebuy.Status.NOT_BUYING, offers[sample]!!.status)
        assertEquals(Rebuy.Status.UNKNOWN, offers["9780140328721"]!!.status)
        assertNull(BuyerParsers.buchmaxe("<html>Fehler</html>", listOf(sample)))
    }

    @Test fun blockPages() {
        assertTrue(BuyerParsers.looksBlocked("<html>Please complete the CAPTCHA</html>"))
        assertTrue(BuyerParsers.looksBlocked("<div id=\"cf-chl-widget\">"))
        assertFalse(BuyerParsers.looksBlocked(fixture("buchlando-lookup-sample.json")))
    }

    @Test fun euroStrings() {
        assertEquals(125, BuyerParsers.cents("1,25 €"))
        assertEquals(4, BuyerParsers.cents("0.04"))
        assertEquals(48, BuyerParsers.cents(0.48))
    }
}
