package de.buchradar.app

import de.buchradar.app.ui.BuyerColors
import org.junit.Assert.assertEquals
import org.junit.Test

class BuyerColorsTest {
    @Test fun everyBuyerHasItsOwnColourInLightAndDark() {
        val light = BuyerColors.table.values.map { it.light }
        val dark = BuyerColors.table.values.map { it.dark }
        assertEquals(light.size, light.distinct().size)
        assertEquals(dark.size, dark.distinct().size)
    }

    @Test fun directAndComparisonShareTheColour() {
        assertEquals(BuyerColors.pair("rebuy"), BuyerColors.pair("wzm-rebuy"))
        assertEquals(BuyerColors.pair("wzm-unbekannt"), BuyerColors.pair("wzm-unbekannt"))
    }
}
