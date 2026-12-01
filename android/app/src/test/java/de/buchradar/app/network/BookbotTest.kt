package de.buchradar.app.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BookbotTest {
    @Test fun estimateFromScannerAnswer() {
        val body = """{"isbn":"9783551354013","want":true,"info":{"expectedPriceRange":{"currency":"EUR","min":0.38,"max":0.91}},
            "infos":[{"want":true,"buyBackPriceRange":{"currency":"EUR","min":0.38,"max":0.91},"estimatedValue":4.39}]}"""
        val e = Bookbot.parse(body)!!
        assertEquals(Bookbot.Estimate(true, 38, 91), e)
        assertEquals("Bookbot (geschätzt): 0,38\u00A0€ bis 0,91\u00A0€ nach Verkauf auf Provision.", Bookbot.detail(Bookbot.encode(e)))
        assertEquals("Bookbot (geschätzt): nimmt dieses Buch derzeit nicht.", Bookbot.detail(Bookbot.encode(Bookbot.Estimate(false, null, null))))
        assertNull(Bookbot.parse("<html>"))
    }
}
