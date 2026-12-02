package de.buchradar.app.domain

import java.text.Normalizer

/**
 * Titles and authors as stored: Unicode NFC (a decomposed "a + ◌̈" becomes "ä") and without invisible control or
 * format characters, which catalogs sometimes carry over from old library records (e.g. U+0098 before a word).
 * Normal spaces stay; runs of whitespace become one space.
 */
object BookText {
    private val invisible = Regex("[\\p{Cc}\\p{Cf}&&[^\\n\\t]]")

    fun clean(value: String?): String? = value?.let {
        Normalizer.normalize(it, Normalizer.Form.NFC).replace(invisible, "").replace(Regex("[\\s\\u00A0]+"), " ").trim()
    }?.takeIf(String::isNotEmpty)
}
