package de.buchradar.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

/**
 * One fixed colour per source (no logos), based on the colour-blind-safe Okabe–Ito set; light and dark variants.
 * Used only for chart lines and chips, the "Nach Ankäufer" section heads and the dot before a buyer's name —
 * never for traffic-light meaning.
 */
object BuyerColors {
    data class Pair(val light: Long, val dark: Long)

    val table: Map<String, Pair> = linkedMapOf(
        "momox" to Pair(0xFF0072B2, 0xFF6CB6E8),
        "rebuy" to Pair(0xFFC2410C, 0xFFF4A261),
        "studibuch" to Pair(0xFF007A5A, 0xFF4CC9A0),
        "buchlando" to Pair(0xFFA3447E, 0xFFE08BC0),
        "buchmaxe" to Pair(0xFF8A5A00, 0xFFE6B450),
        "booklooker" to Pair(0xFF6B4F2A, 0xFFC9A77A),
        "kleinanzeigen" to Pair(0xFF4D7C0F, 0xFFA3D46A),
        "buono" to Pair(0xFF5F6368, 0xFFBDC1C6), // grey: violet means "uncertain"
        "ebay" to Pair(0xFF00727F, 0xFF5CCFDC),
        "wzm-zoxs" to Pair(0xFF1E6FA8, 0xFF8CC8F0),
        "wzm-medifanten" to Pair(0xFF8E2C3C, 0xFFE58A9A),
        "wzm-resell-radar" to Pair(0xFF3D5A80, 0xFF98B4DA),
    )
    private val fallback = listOf(0xFF455A64 to 0xFFB0BEC5, 0xFF6D4C41 to 0xFFBCAAA4, 0xFF33691E to 0xFFAED581, 0xFF827717 to 0xFFDCE775) // no violet: it means "uncertain"

    /** Direct buyers and the same buyer through Werzahltmehr share one colour. */
    fun key(source: String): String = when {
        source.startsWith("wzm-") && source.removePrefix("wzm-") in table -> source.removePrefix("wzm-")
        else -> source
    }

    fun pair(source: String): Pair = table[key(source)] ?: fallback[Math.floorMod(source.hashCode(), fallback.size)].let { Pair(it.first, it.second) }

    @Composable
    // Follows the app's own light/dark choice (not only the system setting), so names stay readable on its background.
    fun of(source: String): Color = pair(source).let {
        Color(if (androidx.compose.material3.MaterialTheme.colorScheme.surface.luminance() < 0.5f) it.dark else it.light)
    }
}
