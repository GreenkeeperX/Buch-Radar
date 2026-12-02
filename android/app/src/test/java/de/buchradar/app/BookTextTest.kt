package de.buchradar.app

import de.buchradar.app.domain.BookText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BookTextTest {
    @Test fun controlCharacterFromCatalogIsRemoved() = assertEquals("Verdachtige Geliebte",
        BookText.clean("Verda\u0098chtige Geliebte"))

    @Test fun decomposedUmlautBecomesOneCharacter() = assertEquals("Verdächtige", BookText.clean("Verdächtige"))

    @Test fun spacesAreKeptAndTidied() = assertEquals("Der kleine Prinz", BookText.clean("  Der kleine ​ Prinz "))

    @Test fun emptyStaysNull() { assertNull(BookText.clean(" \u0098 ")); assertNull(BookText.clean(null)) }
}
