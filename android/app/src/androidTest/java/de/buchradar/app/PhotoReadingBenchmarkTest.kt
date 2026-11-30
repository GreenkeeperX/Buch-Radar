package de.buchradar.app

import android.graphics.BitmapFactory
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import de.buchradar.app.scanner.PhotoReading
import de.buchradar.app.scanner.ScannerMode
import de.buchradar.app.scanner.readPhoto
import de.buchradar.app.scanner.awaitCompletion
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Opt-in: runs the scanner's photo reading on local fixtures in cache/photo-benchmark (never committed). */
class PhotoReadingBenchmarkTest {
    @Test fun measure() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("photoBenchmark") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.cacheDir, "photo-benchmark")
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        val barcodes = BarcodeScanning.getClient(BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_EAN_13, Barcode.FORMAT_QR_CODE).build())
        val report = JSONArray()
        for (file in directory.listFiles().orEmpty().filter { it.name.endsWith(".jpg") }.sortedBy { it.name }) {
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, options)
            var sample = 1
            while (maxOf(options.outWidth, options.outHeight) / (sample * 2) >= 2560) sample *= 2
            val bitmap = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
            for (mode in listOf(ScannerMode.AUTOMATIC, ScannerMode.SHELF)) {
                val started = SystemClock.elapsedRealtime()
                val result = readPhoto(bitmap, mode, false, recognizer, barcodes)
                report.put(JSONObject().put("file", file.name).put("mode", mode.name).put("ms", SystemClock.elapsedRealtime() - started)
                    .put("isbn", result as? String ?: "").put("shelf", (result as? PhotoReading)?.shelfTexts?.size ?: -1)
                    .put("textLength", (result as? PhotoReading)?.text?.length ?: 0))
            }
            bitmap.recycle()
        }
        recognizer.close(); barcodes.close()
        File(directory, "report.json").writeText(report.toString())
    }

    /** Per-frame cost of the live loop: new (barcode + one text pass) vs. old (plus two rotated text passes). */
    @Test fun liveFrameCost() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("photoBenchmark") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.cacheDir, "photo-benchmark")
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        val barcodes = BarcodeScanning.getClient(BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_EAN_13, Barcode.FORMAT_QR_CODE).build())
        val report = JSONArray()
        for (file in directory.listFiles().orEmpty().filter { it.name.endsWith(".jpg") }.sortedBy { it.name }) {
            val full = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = 2 })
            val scale = minOf(1f, 1920f / maxOf(full.width, full.height))
            val frame = android.graphics.Bitmap.createScaledBitmap(full, (full.width * scale).toInt(), (full.height * scale).toInt(), true)
            val input = com.google.mlkit.vision.common.InputImage.fromBitmap(frame, 0)
            repeat(2) { // warm-up and measured run
                val t0 = SystemClock.elapsedRealtime()
                barcodes.process(input).awaitCompletion(); recognizer.process(input).awaitCompletion()
                val t1 = SystemClock.elapsedRealtime()
                for (d in listOf(90, 270)) recognizer.process(com.google.mlkit.vision.common.InputImage.fromBitmap(frame, d)).awaitCompletion()
                val t2 = SystemClock.elapsedRealtime()
                if (it == 1) report.put(JSONObject().put("file", file.name).put("newMs", t1 - t0).put("oldMs", t2 - t0))
            }
            frame.recycle(); full.recycle()
        }
        recognizer.close(); barcodes.close()
        File(directory, "live.json").writeText(report.toString())
    }

    /**
     * Small printed ISBNs in synthetic imprint pages (rendered at 4000 px, no private data): text recognition
     * on the full view (1x) vs. the centre half (2x zoom), both scaled to the 1920 px analysis frame.
     */
    @Test fun smallIsbnZoom() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("photoBenchmark") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        val isbns = listOf("978-3-12-517154-1", "978-0-14-032872-1", "978-3-446-23050-4", "978-3-596-90535-2")
        val report = JSONArray()
        for (textPx in listOf(18f, 24f, 32f, 44f)) for (isbn in isbns) {
            val page = android.graphics.Bitmap.createBitmap(3000, 4000, android.graphics.Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(page); canvas.drawColor(android.graphics.Color.WHITE)
            val paint = android.graphics.Paint().apply { color = android.graphics.Color.BLACK; textSize = textPx; isAntiAlias = true }
            var y = 1500f
            for (line in listOf("Originalausgabe", "© 2019 Beispielverlag GmbH, München", "Alle Rechte vorbehalten",
                    "Druck und Bindung: Beispieldruck", "9 8 7 6 5 4 3 2 1  2023 2022 2021", "ISBN $isbn", "www.beispielverlag.de")) {
                canvas.drawText(line, 1100f, y, paint); y += textPx * 1.6f
            }
            fun ocr(src: android.graphics.Bitmap): String? {
                val scale = 1920f / maxOf(src.width, src.height)
                val frame = android.graphics.Bitmap.createScaledBitmap(src, (src.width * scale).toInt(), (src.height * scale).toInt(), true)
                val text = kotlinx.coroutines.runBlocking { recognizer.process(com.google.mlkit.vision.common.InputImage.fromBitmap(frame, 0)).awaitCompletion().text }
                return de.buchradar.app.domain.BookIdentity.confidentIsbn(text)
            }
            val wide = ocr(page)
            val zoomed = ocr(android.graphics.Bitmap.createBitmap(page, 750, 1000, 1500, 2000))
            val want = de.buchradar.app.domain.BookIdentity.canonicalIsbn(isbn)
            report.put(JSONObject().put("textPx", textPx).put("wide", wide == want).put("zoom2x", zoomed == want))
            page.recycle()
        }
        recognizer.close()
        File(context.cacheDir, "photo-benchmark").mkdirs()
        File(context.cacheDir, "photo-benchmark/zoom.json").writeText(report.toString())
    }
}
