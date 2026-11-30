package de.buchradar.app.scanner

import de.buchradar.app.ui.ActionButtonHeight
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.shape.RoundedCornerShape
import android.content.res.Configuration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import de.buchradar.app.AppLog
import de.buchradar.app.domain.BookIdentity
import kotlinx.coroutines.*
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine
import kotlin.math.abs

class ShelfScanCorrection(val groupId: String, val confirm: (String, String) -> Unit)

/** Time budget for reading the separated spines of a shelf photo; shorter budgets lost spines on the reference shelf. */
private const val SHELF_BUDGET_MILLIS = 15_000L

/** ISBNs from barcodes: EAN-13 (978/979) first; QR codes only when no EAN carries an ISBN. */
internal fun codeIsbns(codes: List<Barcode>): List<String> {
    val ean = codes.filter { it.format == Barcode.FORMAT_EAN_13 }.mapNotNull { BookIdentity.isbnFromCode(it.rawValue, qr = false) }.distinct()
    return ean.ifEmpty { codes.filter { it.format == Barcode.FORMAT_QR_CODE }.mapNotNull { BookIdentity.isbnFromCode(it.rawValue, qr = true) }.distinct() }
}

/** Several real ISBNs on one photo (e.g. hardcover and paperback): the user chooses. */
internal class IsbnChoice(val isbns: List<String>)

/** Result of one still photo: either a single book's text or a shelf's spine texts. */
internal class PhotoReading(val text: String, val shelfTexts: List<String>?, val shelfWarning: String?, val singleCover: Boolean)

/**
 * Keeps the frozen photo of the scanner screen in memory until it is retaken, used or the screen closes.
 * It is never recycled by hand: the analysis, the display and copies may still read it, and the garbage
 * collector releases it safely once nothing refers to it any more.
 */
private class PhotoHolder {
    @Volatile var bitmap: Bitmap? = null
}

private const val LIVE_HINT = "Barcode oder ISBN zeigen"

@Composable
@androidx.annotation.OptIn(androidx.camera.core.ExperimentalGetImage::class, androidx.camera.view.TransformExperimental::class)
@OptIn(ExperimentalCoroutinesApi::class)
fun BookScannerView(
    onBarcode: (String) -> Unit,
    /** Recognised text and, only when cover evidence is allowed, a small in-memory frame copy the receiver must recycle. */
    onTextConfirmed: (String, Bitmap?) -> Unit,
    onShelfConfirmed: (List<String>, String?) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    initialMode: ScannerMode = ScannerMode.AUTOMATIC,
    correction: ShelfScanCorrection? = null,
    /** Photo of one book without readable text for the old-script reader; the receiver owns and recycles it. */
    onOldScriptPhoto: ((Bitmap) -> Unit)? = null
) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val barcodeCallback by rememberUpdatedState(onBarcode)
    val textCallback by rememberUpdatedState(onTextConfirmed)
    val shelfCallback by rememberUpdatedState(onShelfConfirmed)
    val oldScriptCallback by rememberUpdatedState(onOldScriptPhoto)
    val preview = remember { PreviewView(context).apply { scaleType = PreviewView.ScaleType.FILL_CENTER; implementationMode = PreviewView.ImplementationMode.COMPATIBLE } }
    var mode by rememberSaveable(initialMode, correction?.groupId) {
        mutableStateOf(if (correction == null) initialMode else ScannerMode.SINGLE_BOOK)
    }
    val selection = remember(correction?.groupId) { ScannerSelection(mode, correction?.groupId) }
    val correctionCallback by rememberUpdatedState(correction?.confirm)
    val recognizer = remember { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    // The bound camera, for zoom and focus; set when CameraX has bound the use cases.
    val camera = remember { java.util.concurrent.atomic.AtomicReference<androidx.camera.core.Camera?>(null) }
    var zoomed by remember { mutableStateOf(false) }
    // ML Kit suggests a zoom when a barcode is too small to decode; capped at 3x so the book stays in view.
    val barcodeScanner = remember {
        BarcodeScanning.getClient(BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_EAN_13, Barcode.FORMAT_QR_CODE)
            .setZoomSuggestionOptions(com.google.mlkit.vision.barcode.ZoomSuggestionOptions.Builder { ratio ->
                val control = camera.get()?.cameraControl ?: return@Builder false
                control.setZoomRatio(minOf(ratio, 3f)); true
            }.setMaxSupportedZoomRatio(3f).build()).build())
    }
    val photoHolder = remember { PhotoHolder() }
    var photo by remember(selection) { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
    var reading by remember(selection) { mutableStateOf<PhotoReading?>(null) }
    var hint by remember(selection) { mutableStateOf(LIVE_HINT) }
    var busy by remember(selection) { mutableStateOf(false) }
    var isbnChoice by remember(selection) { mutableStateOf<List<String>?>(null) }
    var isbnHighlight by remember(selection) { mutableStateOf<android.graphics.RectF?>(null) }
    var photoJob by remember { mutableStateOf<Job?>(null) }
    val capture = remember { mutableStateOf<ImageCapture?>(null) }
    val latestFrame = remember { java.util.concurrent.atomic.AtomicReference<Bitmap?>(null) }
    val close = { selection.close(); onClose() }
    BackHandler(onBack = close)
    DisposableEffect(selection) { onDispose { selection.close() } }
    // Detectors are closed in the camera effect's cleanup, after live analysis and photo reading have ended.
    DisposableEffect(Unit) { onDispose { photoJob?.cancel(); photoHolder.bitmap = null; latestFrame.set(null) } }
    fun confirmTouch() {
        view.performHapticFeedback(if (android.os.Build.VERSION.SDK_INT >= 30) android.view.HapticFeedbackConstants.CONFIRM else android.view.HapticFeedbackConstants.LONG_PRESS)
    }
    fun deliverIsbn(frame: ScanGeneration, isbn: String) {
        if (selection.current !== frame || !frame.delivered.compareAndSet(false, true)) return
        confirmTouch()
        val target = selection.correctionGroupId
        if (target != null) correctionCallback?.invoke(target, isbn) else barcodeCallback(isbn)
    }
    /** Shows a calm green frame where the ISBN was found, announces it, and takes it over after a short moment. */
    fun showAndDeliver(frame: ScanGeneration, isbn: String, box: android.graphics.RectF?) {
        if (selection.current !== frame || frame.delivered.get() || isbnHighlight != null) return
        isbnHighlight = box ?: android.graphics.RectF()
        view.announceForAccessibility("ISBN erkannt")
        scope.launch {
            delay(450)
            isbnHighlight = null
            deliverIsbn(frame, isbn)
        }
    }
    fun retake() {
        photoJob?.cancel()
        photo = null; reading = null; busy = false; hint = LIVE_HINT; isbnChoice = null
        photoHolder.bitmap = null
    }
    fun takePhoto() {
        val frame = selection.current ?: return
        if (busy) return
        busy = true
        hint = "Foto wird ausgewertet …"
        photoJob = scope.launch {
            try {
                // A full-resolution still; the latest analysis frame is the fallback when no still is possible.
                // Focus on the centre first (at most 600 ms), then take the still.
                camera.get()?.let { focusAt(it, preview, preview.width / 2f, preview.height / 2f, waitMillis = 600) }
                val still = capture.value?.let { captureStill(context, it, maxSide = 2560) }
                    ?: latestFrame.getAndSet(null)
                if (still == null) { hint = "Foto nicht möglich – bitte erneut versuchen"; return@launch }
                photoHolder.bitmap = still
                photo = still.asImageBitmap()
                val modeNow = frame.mode
                val result = withContext(Dispatchers.Default) { readPhoto(still, modeNow, selection.correctionGroupId != null, recognizer, barcodeScanner) }
                if (selection.current !== frame) return@launch
                when (result) {
                    is String -> deliverIsbn(frame, result)
                    is IsbnChoice -> { isbnChoice = result.isbns; hint = "${result.isbns.size} ISBNs gefunden – bitte wählen" }
                    is PhotoReading -> {
                        reading = result
                        hint = when {
                            result.shelfTexts != null -> "${result.shelfTexts.size} Buchrücken erkannt"
                            result.text.isBlank() -> "Kein Text erkannt"
                            else -> "Text erkannt – bitte prüfen"
                        }
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: OutOfMemoryError) {
                AppLog.add(context, "Foto-Auswertung: zu wenig Speicher")
                photo = null; photoHolder.bitmap = null
                hint = "Zu wenig Speicher – bitte „Foto aufnehmen“ erneut"
            } catch (error: Exception) {
                AppLog.add(context, "Foto-Auswertung fehlgeschlagen (${error.javaClass.simpleName})")
                hint = "Foto nicht lesbar – bitte „Nochmal“"
            } finally { busy = false }
        }
    }
    isbnChoice?.let { choices ->
        AlertDialog(
            onDismissRequest = { isbnChoice = null },
            title = { Text("Welche Ausgabe?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Auf dem Foto stehen mehrere ISBNs, zum Beispiel für gebundene Ausgabe und Taschenbuch.")
                    choices.forEach { isbn ->
                        OutlinedButton(onClick = { val frame = selection.current; isbnChoice = null; if (frame != null) deliverIsbn(frame, isbn) },
                            modifier = Modifier.fillMaxWidth().heightIn(min = de.buchradar.app.ui.ImportantButtonHeight)) {
                            Text(de.buchradar.app.domain.BookInputFormat.autoFormatIsbn(isbn))
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { isbnChoice = null }) { Text("Abbrechen") } }
        )
    }
    val current = reading
    val singleResult = current != null && current.shelfTexts == null
    ScannerLayout(
        mode = mode, correcting = correction != null, hint = hint,
        observed = current?.shelfTexts?.joinToString(" · ") ?: current?.text.orEmpty(),
        shelf = current?.shelfTexts != null, finalizing = busy, modifier = modifier,
        oldScriptSlot = onOldScriptPhoto != null && mode != ScannerMode.SHELF && correction == null,
        // Fraktur often yields letter salad rather than no text, so every frozen single-book photo may be read again.
        oldScriptOffer = de.buchradar.app.fraktur.FrakturFallback.offerOnPhoto(mode, photoTaken = photo != null, shelfResult = current?.shelfTexts != null,
            reading = current != null, busy = busy),
        hasPhoto = photo != null,
        onShutter = { if (photo != null) retake() else takePhoto() },
        onOldScript = {
            val frame = selection.current
            val still = photoHolder.bitmap
            if (frame != null && still != null && frame.delivered.compareAndSet(false, true)) scope.launch {
                val copy = withContext(Dispatchers.Default) { coverCopy(still) }
                if (copy != null && selection.current === frame) oldScriptCallback?.invoke(copy) else { copy?.recycle(); frame.delivered.set(false) }
            }
        },
        onConfirm = {
            val frame = selection.current
            val result = reading
            val still = photoHolder.bitmap
            if (frame != null && result != null && frame.delivered.compareAndSet(false, true)) {
                val target = selection.correctionGroupId
                when {
                    target != null -> correctionCallback?.invoke(target, BookIdentity.unambiguousIsbn(result.text) ?: result.text)
                    result.shelfTexts != null -> {
                        AppLog.add(context, "Regal-Foto: ${result.shelfTexts.size} Texte")
                        shelfCallback(result.shelfTexts, result.shelfWarning)
                    }
                    else -> scope.launch {
                        // Cover confirmation only for a single book in focus, never for shelves or corrections.
                        // The copy is made off the main thread.
                        val cover = if (still != null && coverEvidenceAllowed(frame.mode, result.singleCover, shelfCorrection = false))
                            withContext(Dispatchers.Default) { coverCopy(still) } else null
                        if (selection.current === frame) textCallback(result.text, cover) else cover?.recycle()
                    }
                }
            }
        },
        onModeChange = { if (selection.select(it)) { mode = it; retake() } },
        onClose = close,
        photo = photo,
        highlight = isbnHighlight,
        zoomed = zoomed,
        onZoom = {
            zoomed = !zoomed
            camera.get()?.cameraControl?.setZoomRatio(if (zoomed) 2f else 1f)
        }
    ) {
        AndroidView(factory = {
            preview.apply {
                // Tap on the preview focuses there (useful for small imprint text close up).
                setOnTouchListener { view, event ->
                    if (event.action == android.view.MotionEvent.ACTION_UP) {
                        camera.get()?.let { cam -> scope.launch { focusAt(cam, preview, event.x, event.y, waitMillis = 0) } }
                        view.performClick()
                    }
                    true
                }
            }
        }, modifier = Modifier.fillMaxSize())
    }

    LaunchedEffect(preview, owner, selection) {
        val executor = Executors.newSingleThreadExecutor()
        val worker = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        var provider: ProcessCameraProvider? = null
        var previewUseCase: Preview? = null
        var analysis: ImageAnalysis? = null
        var lastAt = 0L
        val printedWindow = ArrayDeque<String?>()
        val toViewTransform = androidx.camera.view.transform.ImageProxyTransformFactory().apply { isUsingRotationDegrees = true }
        val openedAt = SystemClock.elapsedRealtime()
        var gateGeneration: ScanGeneration? = null
        try {
            val future = ProcessCameraProvider.getInstance(context)
            val active = suspendCancellableCoroutine<ProcessCameraProvider> { continuation ->
                future.addListener({
                    if (continuation.isActive) try { continuation.resume(future.get()) } catch (error: Exception) { continuation.resumeWithException(error) }
                }, ContextCompat.getMainExecutor(context))
            }
            provider = active
            val cameraPreview = withContext(Dispatchers.Main.immediate) {
                Preview.Builder().build().also { it.surfaceProvider = preview.surfaceProvider }
            }
            previewUseCase = cameraPreview
            val analyzer = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setResolutionSelector(ResolutionSelector.Builder().setResolutionStrategy(ResolutionStrategy(Size(1920, 1440), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build()).build()
            analysis = analyzer
            // Live analysis only looks for an ISBN: barcode, QR code or printed number, in every mode and in the
            // whole image. It is light (one barcode and one text pass), so frames follow each other quickly.
            analyzer.setAnalyzer(executor) { proxy ->
                val frame = selection.current
                // Battery and heat: full pace for the first 90 s, then one frame per second; also slower when warm.
                val nowMs = SystemClock.elapsedRealtime()
                val warm = android.os.Build.VERSION.SDK_INT >= 29 &&
                    (context.getSystemService(android.os.PowerManager::class.java)?.currentThermalStatus ?: 0) >= android.os.PowerManager.THERMAL_STATUS_MODERATE
                val interval = if (warm || nowMs - openedAt > 90_000) 1_000L else 150L
                if (!worker.isActive || frame == null || frame.delivered.get() || photo != null || busy ||
                    nowMs - lastAt < interval) proxy.close()
                else worker.launch(start = CoroutineStart.ATOMIC) {
                    try {
                        ensureActive()
                        lastAt = SystemClock.elapsedRealtime()
                        val media = proxy.image ?: return@launch
                        val input = InputImage.fromMediaImage(media, proxy.imageInfo.rotationDegrees)
                        val barcodes = barcodeScanner.process(input).awaitCompletion()
                        ensureActive()
                        // EAN-13 barcodes and QR codes that carry exactly one ISBN.
                        val codeIsbns = codeIsbns(barcodes)
                        val isbn = codeIsbns.singleOrNull()
                        if (isbn != null) {
                            val box = barcodes.firstOrNull { code -> BookIdentity.isbnFromCode(code.rawValue, qr = code.format == Barcode.FORMAT_QR_CODE) == isbn }?.boundingBox
                            val source = toViewTransform.getOutputTransform(proxy)
                            withContext(Dispatchers.Main) { showAndDeliver(frame, isbn, mapToPreview(source, preview, box)) }
                            return@launch
                        }
                        if (codeIsbns.size > 1) {
                            withContext(Dispatchers.Main) { if (selection.current === frame && photo == null && !busy) hint = "Mehrere Barcodes – bitte Foto aufnehmen" }
                            return@launch
                        }
                        val recognized = recognizer.process(input).awaitCompletion()
                        ensureActive()
                        // A printed ISBN (often small, inside imprint text): two consecutive frames with the same
                        // checksum-valid number deliver it, no waiting for a steady image.
                        // Only 978/979 numbers or numbers after "ISBN" are taken live; seen in 2 of the last 3 frames.
                        val printed = BookIdentity.confidentIsbn(recognized.text)
                        if (frame !== gateGeneration) { printedWindow.clear(); gateGeneration = frame }
                        val taken = LiveIsbnGate.observe(printedWindow, printed)
                        if (taken != null) {
                            // The text line that holds the ISBN (digits compared without separators).
                            val box = recognized.textBlocks.flatMap { it.lines }.firstOrNull { line ->
                                line.text.filter(Char::isDigit).let { digits -> digits.isNotEmpty() && (taken.endsWith(digits.takeLast(10)) || digits.contains(taken.drop(3).dropLast(1))) }
                            }?.boundingBox
                            val source = toViewTransform.getOutputTransform(proxy)
                            withContext(Dispatchers.Main) { showAndDeliver(frame, taken, mapToPreview(source, preview, box)) }
                            return@launch
                        }
                        // Keep the newest frame as a fallback picture when the camera cannot take a still.
                        if (capture.value == null) {
                            val raw = proxy.toBitmap()
                            val upright = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, Matrix().apply { postRotate(proxy.imageInfo.rotationDegrees.toFloat()) }, true)
                            if (upright !== raw) raw.recycle()
                            latestFrame.getAndSet(upright)?.recycle()
                        }
                        withContext(Dispatchers.Main) {
                            if (selection.current === frame && photo == null && !busy)
                                hint = if (printed != null) "ISBN erkannt – kurz ruhig halten" else LIVE_HINT
                        }
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (error: Exception) { AppLog.add(context, "Kameraanalyse fehlgeschlagen (${error.javaClass.simpleName})") }
                    finally { proxy.close() }
                }
            }
            // Wait until the preview is laid out: its viewport crops analysis and still to exactly what is shown.
            withTimeoutOrNull(2_000) { while (preview.viewPort == null) delay(30) }
            withContext(Dispatchers.Main.immediate) {
                active.unbindAll()
                fun group(still: ImageCapture?) = UseCaseGroup.Builder().addUseCase(cameraPreview).addUseCase(analyzer)
                    .apply { still?.let { addUseCase(it) }; preview.viewPort?.let { setViewPort(it) } }.build()
                val still = ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .setResolutionSelector(ResolutionSelector.Builder().setResolutionStrategy(ResolutionStrategy(Size(2592, 1944), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build()).build()
                try {
                    camera.set(active.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, group(still)))
                    capture.value = still
                } catch (unsupported: IllegalArgumentException) {
                    AppLog.add(context, "Kamera: kein zusätzliches Foto möglich, Foto nutzt Vorschaubild")
                    active.unbindAll()
                    camera.set(active.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, group(null)))
                }
            }
            awaitCancellation()
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { hint = "Kamera konnte nicht gestartet werden"; AppLog.add(context, "Kamerastart: ${error.javaClass.simpleName}") }
        finally {
            analysis?.clearAnalyzer()
            worker.cancel()
            withContext(NonCancellable) { worker.coroutineContext[Job]?.join(); photoJob?.join() }
            barcodeScanner.close(); recognizer.close()
            withContext(NonCancellable + Dispatchers.Main.immediate) {
                provider?.unbind(*listOfNotNull(previewUseCase, analysis, capture.value).toTypedArray())
                capture.value = null
            }
            executor.shutdown()
        }
    }
}

/**
 * Reads one still photo: an ISBN (barcode, QR code or printed) wins and is returned as String; otherwise the
 * text in all orientations decides between one book and a shelf (Automatik), and a shelf is split into spines.
 */
internal suspend fun readPhoto(still: Bitmap, mode: ScannerMode, correcting: Boolean,
                               recognizer: com.google.mlkit.vision.text.TextRecognizer,
                               barcodeScanner: com.google.mlkit.vision.barcode.BarcodeScanner): Any {
    val upright = InputImage.fromBitmap(still, 0)
    val codes = codeIsbns(barcodeScanner.process(upright).awaitCompletion())
    codes.singleOrNull()?.let { return it }
    if (codes.size > 1) return IsbnChoice(codes)
    val recognized = recognizer.process(upright).awaitCompletion()
    // A printed ISBN anywhere in the photo wins over text; several real ones become a choice, never a text search.
    val ranked = BookIdentity.rankedIsbns(recognized.text)
    ranked.singleOrNull()?.let { return it }
    if (ranked.size > 1) return IsbnChoice(ranked)
    val upright0 = recognized.toPieces()
    // Rotated passes only when they can matter: not in Buch mode with readable text. Automatik needs them to
    // tell a shelf (vertical spines) from a cover or page.
    val uprightLetters = upright0.sumOf { p -> p.text.count(Char::isLetter) }
    val needRotations = when {
        correcting || mode == ScannerMode.SINGLE_BOOK -> uprightLetters < 8
        else -> true
    }
    val pieces = mutableListOf<OcrPiece>()
    for (piece in upright0 + if (!needRotations) emptyList() else listOf(90, 270).flatMap { degrees ->
        recognizer.process(InputImage.fromBitmap(still, degrees)).awaitCompletion().toPieces()
            .map { unrotatePiece(it, degrees, still.width, still.height) }
    }) {
        val duplicate = pieces.any { old -> foldOcr(old.text) == foldOcr(piece.text) && abs(old.x - piece.x) < minOf(old.width, piece.width) * .5f && abs(old.y - piece.y) < minOf(old.height, piece.height) * .5f }
        if (!duplicate) pieces += piece
    }
    val groups = groupSpines(pieces, still.width, still.height)
    val vertical = { group: List<OcrPiece> -> group.any { abs(it.angle % 180) in 55f..125f } }
    val isShelf = !correcting && (mode == ScannerMode.SHELF || mode == ScannerMode.AUTOMATIC && PhotoClassifier.looksLikeShelf(upright0, pieces, groups))
    if (isShelf) {
        val separated = readShelfRegions(still, recognizer, budgetMillis = SHELF_BUDGET_MILLIS, protectedPieces = pieces)
        val found = groups.map(::spineText).filter(::isUsefulSpineText)
        val texts = separated?.texts?.filter(::isUsefulSpineText)?.takeIf { it.isNotEmpty() } ?: found
        val warning = when {
            separated == null -> "Buchgrenzen waren nicht eindeutig. Bitte die vorgeschlagenen Gruppen prüfen."
            separated.exhausted -> "Nicht alle Rücken konnten vollständig gelesen werden. Fehlende Bücher bitte näher scannen."
            separated.texts.size < separated.regions -> "${separated.regions - separated.texts.size} Bildbereiche waren nicht lesbar. Fehlende Bücher bitte näher scannen."
            else -> null
        }
        return PhotoReading("", texts, warning, singleCover = false)
    }
    val text = groups.map(::spineText).filter(String::isNotBlank).joinToString("\n").take(2_000)
    // Positive evidence of one book: a few horizontal text groups.
    val singleCover = groups.size in 1..2 && groups.none(vertical)
    return PhotoReading(text, null, null, singleCover)
}

@Composable
internal fun ScannerLayout(
    mode: ScannerMode, correcting: Boolean, hint: String, observed: String, shelf: Boolean,
    finalizing: Boolean, onConfirm: () -> Unit, onModeChange: (ScannerMode) -> Unit, onClose: () -> Unit,
    modifier: Modifier = Modifier, panelModifier: Modifier = Modifier, oldScriptSlot: Boolean = false,
    oldScriptOffer: Boolean = false, onOldScript: () -> Unit = {}, hasPhoto: Boolean = false, onShutter: () -> Unit = {},
    photo: androidx.compose.ui.graphics.ImageBitmap? = null, highlight: android.graphics.RectF? = null,
    zoomed: Boolean = false, onZoom: (() -> Unit)? = null,
    preview: @Composable () -> Unit
) {
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val large = LocalConfiguration.current.fontScale >= 1.3f
    Column(modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).safeDrawingPadding()) {
        // The preview fills its whole area (FILL_CENTER with a shared viewport, so analysis and photo see exactly
        // what is shown); the frozen photo uses the same crop and position, and the shutter floats on it.
        Box(Modifier.fillMaxWidth().weight(1f).background(Color.Black)) {
            preview()
            if (photo != null) androidx.compose.foundation.Image(photo, contentDescription = "Aufgenommenes Foto",
                modifier = Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop, alignment = Alignment.Center)
            if (finalizing) CircularProgressIndicator(Modifier.align(Alignment.Center).size(64.dp))
            // Calm green frame around the found ISBN, drawn over the preview; it never changes the layout.
            if (highlight != null && !highlight.isEmpty) {
                val green = Color(0xFF2E7D32)
                androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
                    val pad = 12f
                    drawRoundRect(green, topLeft = androidx.compose.ui.geometry.Offset(highlight.left - pad, highlight.top - pad),
                        size = androidx.compose.ui.geometry.Size(highlight.width() + 2 * pad, highlight.height() + 2 * pad),
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(16f, 16f),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(width = 8f))
                }
            }
            if (onZoom != null && photo == null) FilterChip(selected = zoomed, onClick = onZoom,
                label = { Text(if (zoomed) "2× an" else "2×") },
                modifier = Modifier.align(Alignment.TopEnd).padding(8.dp).heightIn(min = 48.dp)
                    .semantics { contentDescription = if (zoomed) "Vergrößerung ausschalten" else "Zweifach vergrößern" })
            FilledTonalButton(onClick = onShutter, enabled = !finalizing,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp).heightIn(min = de.buchradar.app.ui.ImportantButtonHeight)) {
                if (hasPhoto) Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(20.dp))
                else Icon(androidx.compose.ui.res.painterResource(de.buchradar.app.R.drawable.ic_camera), contentDescription = null, modifier = Modifier.size(20.dp))
                Text(if (hasPhoto) "Nochmal" else "Foto aufnehmen", modifier = Modifier.padding(start = 8.dp))
            }
        }
        // Panel: text scrolls; buttons and mode bar are pinned and always visible, also at 200 %.
        Surface(modifier = panelModifier.widthIn(max = 560.dp).fillMaxWidth().align(Alignment.CenterHorizontally).padding(8.dp),
            shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(if (landscape) 4.dp else 8.dp)) {
                // Fixed line counts: the panel (and so the preview) keeps its height from live view to photo.
                Text(hint, style = MaterialTheme.typography.titleMedium, minLines = 1, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite })
                Text(observed, minLines = if (landscape) 1 else 3, maxLines = if (landscape) 1 else 3, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyLarge)
                // Before a photo there is nothing to search: one calm line of the same height instead of grey buttons.
                if (!hasPhoto) Box(Modifier.fillMaxWidth().heightIn(min = de.buchradar.app.ui.ImportantButtonHeight), contentAlignment = Alignment.Center) {
                    Text("Für Titel und Regal: Foto aufnehmen", style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                } else Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onConfirm, enabled = !finalizing && observed.isNotBlank(),
                        modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = de.buchradar.app.ui.ImportantButtonHeight)) {
                        Text(if (shelf) "Buchrücken suchen" else "Jetzt suchen", textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    }
                    // Fixed slot outside Regal mode; active only when the photo shows no readable text.
                    if (oldScriptSlot) OutlinedButton(onClick = onOldScript, enabled = oldScriptOffer && !finalizing,
                        modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = de.buchradar.app.ui.ImportantButtonHeight)) {
                        Text("Alte Schrift lesen", textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    }
                }
                ScannerModeBar(mode, onModeChange, !finalizing && !correcting, onClose)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun ScannerModeBar(mode: ScannerMode, onModeChange: (ScannerMode) -> Unit, enabled: Boolean, onClose: () -> Unit) {
    val modes = listOf(ScannerMode.AUTOMATIC to "Auto", ScannerMode.SINGLE_BOOK to "Buch", ScannerMode.SHELF to "Regal")
    // The mode switch is centred; an equally wide spacer balances the close button on the right.
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Spacer(Modifier.width(48.dp))
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
        SingleChoiceSegmentedButtonRow {
            modes.forEachIndexed { index, (choice, label) ->
                SegmentedButton(
                    selected = mode == choice,
                    onClick = { onModeChange(choice) },
                    enabled = enabled,
                    shape = SegmentedButtonDefaults.itemShape(index, modes.size),
                    modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).heightIn(min = ActionButtonHeight)
                ) { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        }
        }
        IconButton(onClick = onClose, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Filled.Close, contentDescription = "Kamera schließen")
        }
    }
}

/** Takes one picture, upright and scaled to [maxSide]; null on error or after four seconds. */
private suspend fun captureStill(context: android.content.Context, capture: ImageCapture, maxSide: Int): Bitmap? =
    // The picture is converted and its camera buffer released inside the timeout block: a proxy
    // handed over just before a timeout or cancellation must never be left open.
    withTimeoutOrNull(4_000) {
        val proxy = suspendCancellableCoroutine<ImageProxy?> { continuation ->
            capture.takePicture(ContextCompat.getMainExecutor(context), object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    // A late picture after timeout or closing must still be released, also when the
                    // waiting coroutine is cancelled after the hand-over.
                    if (continuation.isActive) continuation.resume(image) { _ -> image.close() } else image.close()
                }
                override fun onError(exception: ImageCaptureException) {
                    AppLog.add(context, "Regal-Foto fehlgeschlagen (${exception.imageCaptureError})")
                    if (continuation.isActive) continuation.resume(null)
                }
            })
        } ?: return@withTimeoutOrNull null
        try { withContext(Dispatchers.Default) {
            val raw = proxy.toBitmap()
            val scale = minOf(1f, maxSide.toFloat() / maxOf(raw.width, raw.height))
            val matrix = Matrix().apply { postRotate(proxy.imageInfo.rotationDegrees.toFloat()); postScale(scale, scale) }
            val upright = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true)
            if (upright !== raw) raw.recycle()
            upright
        } } catch (error: Exception) {
            if (error is CancellationException) throw error
            AppLog.add(context, "Foto nicht lesbar (${error.javaClass.simpleName})")
            null
        } finally { proxy.close() }
    }

/** Keep ImageProxy alive until ML Kit is finished, even when the screen closes. */
internal suspend fun <T> Task<T>.awaitCompletion(): T = withContext(NonCancellable) {
    suspendCoroutine { continuation -> addOnCompleteListener { task ->
        if (task.isSuccessful) continuation.resume(task.result)
        else continuation.resumeWithException(task.exception ?: CancellationException("ML task cancelled"))
    } }
}

internal fun Text.toPieces(): List<OcrPiece> = textBlocks.flatMap { it.lines }.mapNotNull { line ->
    line.boundingBox?.let { box -> OcrPiece(line.text, box.left.toFloat(), box.top.toFloat(), box.right.toFloat(), box.bottom.toFloat(), line.angle) }
}

internal fun unrotatePiece(piece: OcrPiece, degrees: Int, width: Int, height: Int): OcrPiece {
    val points = listOf(piece.left to piece.top, piece.right to piece.top, piece.left to piece.bottom, piece.right to piece.bottom)
        .map { (x, y) -> if (degrees == 90) y to (height - x) else (width - y) to x }
    var angle = piece.angle - degrees
    while (angle < -180) angle += 360
    return piece.copy(left = points.minOf { it.first }, right = points.maxOf { it.first }, top = points.minOf { it.second }, bottom = points.maxOf { it.second }, angle = angle)
}

/** Copy for cover confirmation and old-script reading (max. 1600 px side, as measured); the analysis frame itself is recycled. */
private fun coverCopy(image: Bitmap): Bitmap? = runCatching {
    val scale = minOf(1f, 1600f / maxOf(image.width, image.height))
    Bitmap.createScaledBitmap(image, (image.width * scale).toInt().coerceAtLeast(1), (image.height * scale).toInt().coerceAtLeast(1), true)
        .let { if (it === image) image.copy(Bitmap.Config.ARGB_8888, false) else it }
}.getOrNull()

/** Focuses (and meters) at a point of the preview; optionally waits up to [waitMillis] for the result. */
private suspend fun focusAt(camera: androidx.camera.core.Camera, preview: PreviewView, x: Float, y: Float, waitMillis: Long) {
    runCatching {
        val point = preview.meteringPointFactory.createPoint(x, y)
        val action = androidx.camera.core.FocusMeteringAction.Builder(point,
            androidx.camera.core.FocusMeteringAction.FLAG_AF or androidx.camera.core.FocusMeteringAction.FLAG_AE)
            .setAutoCancelDuration(4, java.util.concurrent.TimeUnit.SECONDS).build()
        val future = camera.cameraControl.startFocusAndMetering(action)
        if (waitMillis > 0) withTimeoutOrNull(waitMillis) {
            suspendCancellableCoroutine<Unit> { continuation ->
                future.addListener({ if (continuation.isActive) continuation.resume(Unit) }, Runnable::run)
            }
        }
    }
}

/** Maps a rectangle from the analysed (upright) image to preview view coordinates; null when unknown. */
@androidx.annotation.OptIn(androidx.camera.view.TransformExperimental::class)
private suspend fun mapToPreview(source: androidx.camera.view.transform.OutputTransform, preview: PreviewView, box: android.graphics.Rect?): android.graphics.RectF? {
    if (box == null) return null
    val target = withContext(Dispatchers.Main) { preview.outputTransform } ?: return null
    return runCatching {
        android.graphics.RectF(box).also { androidx.camera.view.transform.CoordinateTransform(source, target).mapRect(it) }
    }.getOrNull()
}
