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
}
