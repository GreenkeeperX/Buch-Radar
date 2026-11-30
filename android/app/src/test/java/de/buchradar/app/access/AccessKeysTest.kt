package de.buchradar.app.access

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AccessKeysTest {
    private class FakeCipher : AccessCipher {
        override fun seal(plain: String) = "sealed:" + plain.reversed()
        override fun open(sealed: String) = sealed.removePrefix("sealed:").takeIf { sealed.startsWith("sealed:") }?.reversed()
    }

    @Test fun deviceValueWinsOverBuildValue() {
        assertEquals("device", AccessRules.resolve("device", "build"))
        assertEquals("device", AccessRules.resolve("  device \n", "build"))
        assertEquals(AccessOrigin.DEVICE, AccessRules.origin("device", "build"))
    }

    @Test fun buildValueAppliesWithoutDeviceValue() {
        assertEquals("build", AccessRules.resolve(null, "build"))
        assertEquals("build", AccessRules.resolve("   ", "build"))
        assertEquals(AccessOrigin.BUILD, AccessRules.origin("", "build"))
        assertEquals("", AccessRules.resolve(null, ""))
        assertEquals(AccessOrigin.NONE, AccessRules.origin(null, " "))
    }

    @Test fun storeKeepsOnlySealedValuesAndDropsUnreadableOnes() {
        val prefs = mutableMapOf<String, String>()
        val store = AccessStore({ prefs[it] }, { k, v -> if (v == null) prefs.remove(k) else prefs[k] = v }, FakeCipher())
        store.save(Access.BOOKLOOKER, "  geheim-123 ")
        assertFalse(prefs.values.any { "geheim-123" in it })
        assertEquals(mapOf(Access.BOOKLOOKER to "geheim-123"), store.load())

        prefs[Access.MOMOX.prefKey] = "kaputt"
        assertEquals(setOf(Access.BOOKLOOKER), store.load().keys)
        assertNull(prefs[Access.MOMOX.prefKey])

        store.save(Access.BOOKLOOKER, "  ")
        assertTrue(prefs.isEmpty())
    }

    @Test fun logLinesNeverContainValues() {
        val values = listOf("abcd-SECRET-1234", "ebay-cert-9999", "", "x")
        val line = "Fehler bei https://example.org/?key=abcd-SECRET-1234 mit ebay-cert-9999 (x)"
        val redacted = AccessRules.redact(line, values)
        values.filter { it.length >= 4 }.forEach { assertFalse(it in redacted) }
        assertTrue("(x)" in redacted)
    }

    @Test fun redactionWithoutStoredValuesKeepsText() {
        assertEquals("Momox-Prüfung fertig", AccessRules.redact("Momox-Prüfung fertig", listOf("", " ")))
    }

    @Test fun accessValuesAreExcludedFromBackupAndTransfer() {
        val xml = File("src/main/res/xml")
        listOf("backup_rules.xml", "data_extraction_rules.xml").forEach { name ->
            val text = File(xml, name).readText()
            val rules = Regex("""<exclude domain="sharedpref" path="${AccessKeys.PREFS}\.xml" />""").findAll(text).count()
            assertEquals(name, if (name == "backup_rules.xml") 1 else 2, rules)
        }
    }

    @Test fun checkResultsFromAnswers() {
        assertEquals(AccessCheckResult.WORKS, AccessCheck.fromHttp(200))
        assertEquals(AccessCheckResult.REJECTED, AccessCheck.fromHttp(401))
        assertEquals(AccessCheckResult.REJECTED, AccessCheck.fromHttp(400))
        assertEquals(AccessCheckResult.UNCLEAR, AccessCheck.fromHttp(500))
        assertEquals(AccessCheckResult.WORKS, AccessCheck.fromBooklooker(200, """{"status":"OK","returnValue":"t"}"""))
        assertEquals(AccessCheckResult.REJECTED, AccessCheck.fromBooklooker(200, """{"status":"NOK","returnValue":"AUTHENTICATION_FAILED"}"""))
        assertEquals(AccessCheckResult.UNCLEAR, AccessCheck.fromBooklooker(200, """{"status":"NOK","returnValue":"QUOTA_EXCEEDED"}"""))
        assertEquals(AccessCheckResult.UNCLEAR, AccessCheck.fromBooklooker(200, "kein json"))
    }
}
