package de.buchradar.app

import de.buchradar.app.fraktur.FrakturFallback.offerOnPhoto
import de.buchradar.app.scanner.ScannerMode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OldScriptPhotoOfferTest {
    @Test fun anySingleBookPhotoInAutoOrBook() {
        assertTrue(offerOnPhoto(ScannerMode.AUTOMATIC, photoTaken = true, shelfResult = false, reading = true, busy = false))
        assertTrue(offerOnPhoto(ScannerMode.SINGLE_BOOK, photoTaken = true, shelfResult = false, reading = true, busy = false))
    }
    @Test fun neverForShelves() {
        assertFalse(offerOnPhoto(ScannerMode.SHELF, true, shelfResult = false, reading = true, busy = false))
        assertFalse(offerOnPhoto(ScannerMode.AUTOMATIC, true, shelfResult = true, reading = true, busy = false))
    }
    @Test fun notBeforeOrWhileReading() {
        assertFalse(offerOnPhoto(ScannerMode.AUTOMATIC, photoTaken = false, shelfResult = false, reading = false, busy = false))
        assertFalse(offerOnPhoto(ScannerMode.AUTOMATIC, photoTaken = true, shelfResult = false, reading = false, busy = true))
    }
}
