package de.buchradar.app.network

import de.buchradar.app.domain.BuyerMerge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WerzahltmehrTest {
    @Test fun pageConfigAndPackets() {
        val html = """...wzmWebSocketServerUrl:"https://broker.example/",wzmWebSocketAuthToken:"abc.def.ghi",pinia..."""
        assertEquals("abc.def.ghi" to "https://broker.example/", WerzahltmehrParse.pageConfig(html))
        assertNull(WerzahltmehrParse.pageConfig("<html>"))
        assertEquals("SID1", WerzahltmehrParse.handshakeSid("0{\"sid\":\"SID1\",\"pingInterval\":25000}"))
        val packets = WerzahltmehrParse.packets("40{\"sid\":\"x\"}\u001e42[\"session\",{\"sessionID\":\"S9\"}]\u001e2")
        assertEquals(3, packets.size)
        val (name, data) = WerzahltmehrParse.event(packets[1])!!
        assertEquals("session", name); assertEquals("S9", WerzahltmehrParse.sessionId(data))
    }

    @Test fun resultsLikeTheProbe() {
        val packet = """42["results",{"version":"1.0.0","productResults":[{"identifier":"9783551354013","providerPriceResults":[{"providerName":"medifanten.de","slug":"medifanten","price":1.8},{"providerName":"rebuy","slug":"rebuy","price":2.11},{"providerName":"Resell-Radar","slug":"resell-radar","price":0.2064},{"providerName":"ZOXS","slug":"zoxs","price":0.45},{"providerName":"X","slug":"x","price":0}]}]}]"""
        val (_, data) = WerzahltmehrParse.event(packet)!!
        val offers = WerzahltmehrParse.results(data)["9783551354013"]!!
        assertEquals(listOf("medifanten" to 180, "rebuy" to 211, "resell-radar" to 21, "zoxs" to 45), offers.map { it.slug to it.cents })
    }

    @Test fun oneRowPerBuyerDirectWinsWhileFresh() {
        val day = 86_400_000L; val now = 10 * day
        val rows = listOf(BuyerMerge.Row("rebuy", now - day, false), BuyerMerge.Row("wzm-rebuy", now, true), BuyerMerge.Row("wzm-zoxs", now, true))
        assertEquals(setOf("rebuy", "wzm-zoxs"), BuyerMerge.keep(rows, now))
        val stale = listOf(BuyerMerge.Row("rebuy", now - 3 * day, false), BuyerMerge.Row("wzm-rebuy", now, true))
        assertEquals(setOf("wzm-rebuy"), BuyerMerge.keep(stale, now))
        assertEquals(setOf("rebuy"), BuyerMerge.keep(listOf(BuyerMerge.Row("rebuy", now - 5 * day, false)), now))
    }

    @Test fun crossCheck() {
        assertTrue(BuyerMerge.disagree(211, 500))
        assertFalse(BuyerMerge.disagree(211, 250))
        assertFalse(BuyerMerge.disagree(40, 120))   // > 50 % but under 1 €
    }

    @Test fun emptyAnswerIsRecognised() {
        // Werzahltmehr answers books it does not know with an empty list (seen 21.12.2026).
        val (_, empty) = WerzahltmehrParse.event("42[\"results\",{\"version\":\"1.0.0\",\"productResults\":[]}]")!!
        assertTrue(WerzahltmehrParse.isEmptyResult(empty))
        assertTrue(WerzahltmehrParse.results(empty).isEmpty())
        val (_, full) = WerzahltmehrParse.event("42[\"results\",{\"productResults\":[{\"identifier\":\"9783596294312\",\"providerPriceResults\":[]}]}]")!!
        assertFalse(WerzahltmehrParse.isEmptyResult(full))
        assertFalse(WerzahltmehrParse.isEmptyResult(null))
    }
}
