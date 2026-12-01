package de.buchradar.app

import de.buchradar.app.domain.BuyerGroups
import de.buchradar.app.network.Booklooker
import org.junit.Assert.assertEquals
import org.junit.Test

class BuyerGroupsTest {
    @Test fun groupsByBestBuyerThenMarketplaceThenNone() {
        val best = mapOf("a" to BuyerGroups.Best("momox", "Momox", 300), "b" to BuyerGroups.Best("buchlando", "Buchlando", 800),
            "c" to BuyerGroups.Best("momox", "Momox", 600))
        val groups = BuyerGroups.of(listOf("a", "b", "c", "d", "e"), { best[it] }) { it == "d" }
        assertEquals(listOf("momox", "buchlando", BuyerGroups.MARKET, BuyerGroups.NONE), groups.map { it.key })
        assertEquals(listOf("c", "a"), groups[0].items)
        assertEquals(900, groups[0].sumCents)
    }

    @Test fun rotationTakesOldestFirst() {
        val due = Booklooker.due(listOf("A" to null, "B" to null, "C" to null), mapOf("A" to 50L, "B" to 10L), now = 200_000_000L)
        assertEquals(listOf("C", "B", "A"), due)
    }
}
