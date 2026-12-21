package de.buchradar.app

import de.buchradar.app.PackageNotificationRules.Package
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PackageNotificationRulesTest {
    private val rebuy = Package("rebuy", "rebuy", 12, 1_430, reached = true)
    private val studibuch = Package("studibuch", "Studibuch", 3, 610, reached = true)

    @Test fun firstWorthwhilePackageIsReported() {
        val d = PackageNotificationRules.decide(listOf(rebuy), emptySet(), enabled = true, permitted = true)
        assertEquals("Paket für rebuy lohnt sich", d.notice!!.title)
        assertEquals("12 Bücher, 14,30 €", d.notice!!.text)
        assertEquals("rebuy", d.notice!!.buyer)
        assertEquals(setOf("rebuy"), d.reported)
    }

    @Test fun repeatedRunStaysQuiet() =
        assertNull(PackageNotificationRules.decide(listOf(rebuy), setOf("rebuy"), true, true).notice)

    @Test fun droppingBelowAllowsANewReport() {
        val below = PackageNotificationRules.decide(listOf(rebuy.copy(reached = false)), setOf("rebuy"), true, true)
        assertNull(below.notice); assertEquals(emptySet<String>(), below.reported)
        assertEquals("rebuy", PackageNotificationRules.decide(listOf(rebuy), below.reported, true, true).notice!!.buyer)
    }

    @Test fun severalAtOnceBecomeOneSummary() {
        val d = PackageNotificationRules.decide(listOf(rebuy, studibuch), emptySet(), true, true)
        assertEquals("2 Pakete lohnen sich", d.notice!!.title)
        assertNull(d.notice!!.buyer)
        assertEquals(setOf("rebuy", "studibuch"), d.reported)
    }

    @Test fun momoxShippingEatenOrSwitchedOffNeverReport() {
        assertNull(PackageNotificationRules.decide(listOf(Package("momox", "Momox", 20, 3_000, true)), emptySet(), true, true).notice)
        assertNull(PackageNotificationRules.decide(listOf(studibuch.copy(netCents = 0)), emptySet(), true, true).notice)
        val off = PackageNotificationRules.decide(listOf(rebuy), emptySet(), enabled = false, permitted = true)
        assertNull(off.notice); assertEquals(emptySet<String>(), off.reported)
    }

    @Test fun centsAreNotWorthwhile() {
        // 21.12.2026: "Paket lohnt sich" for a payout of 0,02 € after shipping.
        assertNull(PackageNotificationRules.decide(listOf(rebuy.copy(netCents = 2)), emptySet(), true, true).notice)
        assertNull(PackageNotificationRules.decide(listOf(rebuy.copy(netCents = 499)), emptySet(), true, true).notice)
        assertEquals("rebuy", PackageNotificationRules.decide(listOf(rebuy.copy(netCents = 500)), emptySet(), true, true).notice!!.buyer)
    }

    @Test fun mindestwertSettingAppliesToPackages() {
        assertEquals(1_500, PackageNotificationRules.minNetCents(thresholdOn = true, thresholdCents = 1_500))
        assertEquals(500, PackageNotificationRules.minNetCents(thresholdOn = false, thresholdCents = 1_500))
        val min = PackageNotificationRules.minNetCents(true, 1_500)
        assertNull(PackageNotificationRules.decide(listOf(rebuy), emptySet(), true, true, min).notice)  // 14,30 €
        assertEquals("rebuy", PackageNotificationRules.decide(listOf(rebuy.copy(netCents = 1_500)), emptySet(), true, true, min).notice!!.buyer)
    }
}
