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

@Composable
@androidx.annotation.OptIn(androidx.camera.core.ExperimentalGetImage::class)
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
    val barcodeCallback by rememberUpdatedState(onBarcode)
    val textCallback by rememberUpdatedState(onTextConfirmed)
    val shelfCallback by rememberUpdatedState(onShelfConfirmed)
    val oldScriptCallback by rememberUpdatedState(onOldScriptPhoto)
    var oldScriptOffer by remember { mutableStateOf(false) }
    val oldScriptRequested = remember { java.util.concurrent.atomic.AtomicBoolean(false) }
    val preview = remember { PreviewView(context).apply { scaleType = PreviewView.ScaleType.FIT_CENTER; implementationMode = PreviewView.ImplementationMode.COMPATIBLE } }
    var mode by rememberSaveable(initialMode, correction?.groupId) {
        mutableStateOf(if (correction == null) initialMode else ScannerMode.SINGLE_BOOK)
    }
    val selection = remember(correction?.groupId) { ScannerSelection(mode, correction?.groupId) }
    val correctionCallback by rememberUpdatedState(correction?.confirm)
    var observed by remember(selection) { mutableStateOf("") }
    var shelf by remember(selection) { mutableStateOf(false) }
    var hint by remember(selection) { mutableStateOf("Buch ins Bild halten") }
    var finalizing by remember(selection) { mutableStateOf(false) }
    val close = { selection.close(); onClose() }
    BackHandler(onBack = close)
    DisposableEffect(selection) { onDispose { selection.close() } }
    ScannerLayout(
        mode = mode, correcting = correction != null, hint = hint, observed = observed,
        shelf = shelf, finalizing = finalizing, modifier = modifier,
        oldScriptSlot = onOldScriptPhoto != null && mode == ScannerMode.SINGLE_BOOK && correction == null,
        oldScriptOffer = oldScriptOffer && onOldScriptPhoto != null,
        onOldScript = { oldScriptRequested.set(true) },
        onConfirm = { selection.current?.manualText?.set(foldOcr(observed)) },
        onModeChange = {
            if (selection.select(it)) {
                mode = it
                observed = ""
                hint = "Buch ins Bild halten"
                shelf = false
                finalizing = false
            }
        },
        onClose = close
    ) { AndroidView(factory = { preview }, modifier = Modifier.fillMaxSize()) }

    LaunchedEffect(preview, owner, selection) {
        val executor = Executors.newSingleThreadExecutor()
        val worker = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val barcodeScanner = BarcodeScanning.getClient(BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_EAN_13, Barcode.FORMAT_QR_CODE).build())
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        var provider: ProcessCameraProvider? = null
        var previewUseCase: Preview? = null
        var analysis: ImageAnalysis? = null
        var capture: ImageCapture? = null
        var previousSample: IntArray? = null
        var lastAt = 0L
        var lastTextAt = 0L
        var shelfVotes = 0
        var singleVotes = 0
        var blankSince: Long? = null
        var lastPrintedIsbn: String? = null
        var sampleCount = 0
        var priorGeneration: ScanGeneration? = null
        var publishKey = ""
        var publishCount = 0
        var rotatedPieces = emptyList<OcrPiece>()
        var tapMismatchAt = -10_000L
        val stability = RecognitionStability()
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
            analyzer.setAnalyzer(executor) { proxy ->
                val frame = selection.current
                if (!worker.isActive || frame == null || frame.delivered.get() || SystemClock.elapsedRealtime() - lastAt < 400) proxy.close()
                else worker.launch(start = CoroutineStart.ATOMIC) {
                    var ownedFrame: Bitmap? = null
                    try {
                        ensureActive()
                        lastAt = SystemClock.elapsedRealtime()
                        val media = proxy.image ?: return@launch
                        val input = InputImage.fromMediaImage(media, proxy.imageInfo.rotationDegrees)
                        val barcodes = barcodeScanner.process(input).awaitCompletion()
                        ensureActive()
                        // EAN-13 barcodes and QR codes that carry exactly one ISBN.
                        val isbn = barcodes.mapNotNull { code -> code.rawValue?.let { BookIdentity.canonicalIsbn(it) ?: BookIdentity.unambiguousIsbn(it) } }
                            .distinct().singleOrNull()
                        if (selection.current !== frame) return@launch
                        val actualMode = frame.mode
                        if (frame !== priorGeneration) {
                            stability.reset()
                            shelfVotes = 0
                            singleVotes = 0
                            blankSince = null
                            lastPrintedIsbn = null
                            rotatedPieces = emptyList()
                            previousSample = null
                            publishKey = ""
                            publishCount = 0
                            sampleCount = 0
                            lastTextAt = 0
                            tapMismatchAt = -10_000L
                            priorGeneration = frame
                        }
                        // An ISBN always wins, in every mode: the user is pointing at a barcode or imprint.
                        if (isbn != null) {
                            withContext(Dispatchers.Main) {
                                if (selection.current === frame && frame.delivered.compareAndSet(false, true)) {
                                    val target = selection.correctionGroupId
                                    if (target != null) correctionCallback?.invoke(target, isbn) else barcodeCallback(isbn)
                                }
                            }
                            return@launch
                        }
                        val recognized = recognizer.process(input).awaitCompletion()
                        ensureActive()
                        // A printed ISBN (often small, inside imprint text) is checked in every frame, independent of
                        // stability and mode; two consecutive frames with the same checksum-valid number deliver it.
                        val printedIsbn = BookIdentity.unambiguousIsbn(recognized.text)
                        val confirmedPrinted = printedIsbn != null && printedIsbn == lastPrintedIsbn
                        lastPrintedIsbn = printedIsbn
                        if (confirmedPrinted) {
                            withContext(Dispatchers.Main) {
                                if (selection.current === frame && frame.delivered.compareAndSet(false, true)) {
                                    val target = selection.correctionGroupId
                                    if (target != null) correctionCallback?.invoke(target, printedIsbn!!) else barcodeCallback(printedIsbn!!)
                                }
                            }
                            return@launch
                        }
                        val raw = proxy.toBitmap()
                        val rotated = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, Matrix().apply { postRotate(proxy.imageInfo.rotationDegrees.toFloat()) }, true)
                        if (raw !== rotated) raw.recycle()
                        val scale = minOf(1f, 1920f / maxOf(rotated.width, rotated.height))
                        val image = if (scale < 1f) Bitmap.createScaledBitmap(rotated, (rotated.width * scale).toInt(), (rotated.height * scale).toInt(), true) else rotated
                        if (image !== rotated) rotated.recycle()
                        ownedFrame = image
                        val width = if (proxy.imageInfo.rotationDegrees % 180 == 0) proxy.width else proxy.height
                        val height = if (proxy.imageInfo.rotationDegrees % 180 == 0) proxy.height else proxy.width
                        val sample = imageSample(image)
                        val difference = previousSample?.let { old -> frameDifference(old, sample) } ?: 255.0
                        previousSample = sample
                        if (difference >= STEADY_DIFFERENCE) rotatedPieces = emptyList()
                        if (sampleCount % 3 == 0 && (actualMode == ScannerMode.SHELF || actualMode == ScannerMode.AUTOMATIC || recognized.text.length < 12)) {
                            val extra = mutableListOf<OcrPiece>()
                            for (degrees in listOf(90, 270)) {
                                val result = recognizer.process(InputImage.fromBitmap(image, degrees)).awaitCompletion()
                                ensureActive()
                                extra += result.toPieces().map { piece -> unrotatePiece(piece, degrees, image.width, image.height) }
                            }
                            rotatedPieces = extra
                        }
                        val nativePieces = recognized.toPieces().map { p -> p.copy(left = p.left * image.width / width, right = p.right * image.width / width, top = p.top * image.height / height, bottom = p.bottom * image.height / height) }
                        val pieces = (nativePieces + rotatedPieces).fold(mutableListOf<OcrPiece>()) { acc, piece ->
                            val duplicate = acc.any { old -> foldOcr(old.text) == foldOcr(piece.text) && abs(old.x - piece.x) < minOf(old.width, piece.width) * .5f && abs(old.y - piece.y) < minOf(old.height, piece.height) * .5f }
                            if (!duplicate) acc += piece
                            acc
                        }
                        val groups = groupSpines(pieces, image.width, image.height)
                        val looksShelf = groups.size >= 3 && groups.count { group -> group.any { abs(it.angle % 180) in 55f..125f } } >= 2
                        shelfVotes = (shelfVotes + if (looksShelf) 1 else -1).coerceIn(-4, 4)
                        // Positive evidence of one book: few horizontal text groups, over consecutive frames.
                        val looksSingle = groups.size in 1..2 && groups.none { group -> group.any { abs(it.angle % 180) in 55f..125f } }
                        singleVotes = if (looksSingle && difference < STEADY_DIFFERENCE) singleVotes + 1 else 0
                        val isShelf = actualMode == ScannerMode.SHELF || actualMode == ScannerMode.AUTOMATIC && shelfVotes >= 3
                        // Publisher and fragment filtering only applies to shelves: a single book whose
                        // readable text is just "ISBN 978…" must still reach the ISBN recognition.
                        val found = groups.map(::spineText).filter { if (isShelf) isUsefulSpineText(it) else it.isNotBlank() }
                        val text = if (isShelf) found.joinToString("\n") else found.joinToString("\n").take(2_000)
                        val edges = sample.indices.filter { it % 64 in 1..62 && it / 64 in 1..62 }
                            .map { abs(4 * sample[it] - sample[it-1] - sample[it+1] - sample[it-64] - sample[it+64]) }.average()
                        // Shelf texts of many spines vary slightly between frames; require less overlap there.
                        stability.minSimilarity = if (isShelf) .70f else .90f
                        val steady = difference < STEADY_DIFFERENCE
                        val ready = stability.observe(text, lastAt, steady, edges > 2.0)
                        val currentKey = foldOcr(text)
                        // Show (and allow manual reading of) text once two frames roughly agree.
                        if (currentKey == publishKey || isShelf && wordOverlap(currentKey, publishKey) >= .5f) publishCount++ else publishCount = 1
                        publishKey = currentKey
                        val shouldPublish = text.isNotBlank() && publishCount >= 2
                        // A steady, sharp image without any readable text: offer the old-script reader in Buch mode.
                        blankSince = if (text.isBlank() && steady && edges > 2.0) (blankSince ?: lastAt) else null
                        val offerOldScript = de.buchradar.app.fraktur.FrakturFallback.offerInCamera(actualMode,
                            selection.correctionGroupId != null, blankSince?.let { lastAt - it })
                        if (!offerOldScript) oldScriptRequested.set(false)
                        if (offerOldScript && oldScriptRequested.getAndSet(false) && frame.delivered.compareAndSet(false, true)) {
                            var photo = coverCopy(image)
                            try {
                                withContext(Dispatchers.Main) {
                                    val handed = photo
                                    if (selection.current === frame && handed != null) { photo = null; oldScriptCallback?.invoke(handed) }
                                }
                            } finally { photo?.recycle() }
                            return@launch
                        }
                        sampleCount++
                        if (sampleCount % 10 == 0) AppLog.add(context, "Kamera: ${width}×$height, ${groups.size} Textregionen, Bewegung=${difference.toInt()}, Konturen=${edges.toInt()}")
                        withContext(Dispatchers.Main) {
                            if (selection.current !== frame || frame.delivered.get()) return@withContext
                            oldScriptOffer = offerOldScript
                            if (shouldPublish || ready) {
                                shelf = isShelf
                                observed = text
                                lastTextAt = lastAt
                            } else if (lastAt - lastTextAt > 2_000) {
                                observed = ""
                            }
                            hint = when {
                                lastAt - tapMismatchAt < 2_500 -> "Bild hat sich verändert – bitte erneut tippen"
                                text.isBlank() -> "Näher heran – noch kein lesbarer Text"
                                edges <= 2.0 -> "Text noch unscharf – bitte neu ausrichten"
                                !steady -> "Noch ruhig halten"
                                isShelf -> "${found.size} Buchrücken – ruhig halten"
                                else -> "Text erkannt – Suche startet bei ruhigem Bild"
                            }
                        }
                        // A tap confirms the text on screen; if the camera moved on since, ask again instead of
                        // searching for text the user never saw.
                        if (selection.current !== frame) return@launch
                        val manualKey = frame.manualText.getAndSet(null)
                        val manualMatches = manualKey != null && wordOverlap(currentKey, manualKey) >= if (isShelf) .5f else .6f
                        if (manualKey != null && !manualMatches && !ready) {
                            tapMismatchAt = lastAt
                            withContext(Dispatchers.Main) {
                                if (selection.current === frame) hint = "Bild hat sich verändert – bitte erneut tippen"
                            }
                        }
                        if (text.isNotBlank() && (ready || manualMatches) && frame.delivered.compareAndSet(false, true)) {
                            val activeFrame = withContext(Dispatchers.Main) {
                                if (selection.current !== frame) return@withContext false
                                finalizing = true
                                if (isShelf) hint = "Buchrücken werden getrennt gelesen – einen Moment …"
                                true
                            }
                            if (!activeFrame) return@launch
                            val separated = if (isShelf) readShelfWithStill(context, capture, image, pieces, recognizer) else null
                            // Cover confirmation only for a single book in focus, never for shelves or corrections.
                            // The copy is made here on the worker; whoever does not hand it over recycles it.
                            val coverAllowed = !isShelf && coverEvidenceAllowed(actualMode, detectedSingleCover = singleVotes >= 2,
                                shelfCorrection = selection.correctionGroupId != null)
                            var cover = if (coverAllowed) coverCopy(image) else null
                            try {
                            ensureActive()
                            withContext(Dispatchers.Main) {
                                if (selection.current !== frame) return@withContext
                                val target = selection.correctionGroupId
                                if (target != null) correctionCallback?.invoke(target, BookIdentity.unambiguousIsbn(text) ?: text)
                                else if (isShelf) {
                                    val selected = separated?.texts?.filter(::isUsefulSpineText)?.takeIf { it.isNotEmpty() } ?: found
                                    val warning = when {
                                        separated == null -> "Buchgrenzen waren nicht eindeutig. Bitte die vorgeschlagenen Gruppen prüfen."
                                        separated.exhausted -> "Nicht alle Rücken konnten vollständig gelesen werden. Fehlende Bücher bitte näher scannen."
                                        separated.texts.size < separated.regions -> "${separated.regions - separated.texts.size} Bildbereiche waren nicht lesbar. Fehlende Bücher bitte näher scannen."
                                        else -> null
                                    }
                                    AppLog.add(context, "Regal: ${separated?.regions ?: 0} Bildregionen, ${selected.size} Texte, Zeitlimit=${separated?.exhausted ?: false}")
                                    shelfCallback(selected, warning)
                                } else {
                                    val handed = cover; cover = null
                                    textCallback(text, handed)
                                }
                            }
                            } finally { cover?.recycle() }
                        }
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (error: Exception) {
                        AppLog.add(context, "Kameraanalyse fehlgeschlagen (${error.javaClass.simpleName})")
                        frame.delivered.set(false)
                        withContext(Dispatchers.Main) {
                            if (selection.current === frame) {
                                finalizing = false
                                hint = "Erkennung unterbrochen – bitte erneut ausrichten"
                            }
                        }
                    } finally { ownedFrame?.recycle(); proxy.close() }
                }
            }
            withContext(Dispatchers.Main.immediate) {
                active.unbindAll()
                // FIT_CENTER exposes the full analysis region; share a viewport when it is ready.
                fun group(still: ImageCapture?) = UseCaseGroup.Builder().addUseCase(cameraPreview).addUseCase(analyzer)
                    .apply { still?.let { addUseCase(it) }; preview.viewPort?.let { setViewPort(it) } }.build()
                // A still image gives shelf reading more pixels than the analysis stream.
                val still = ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .setResolutionSelector(ResolutionSelector.Builder().setResolutionStrategy(ResolutionStrategy(Size(2592, 1944), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build()).build()
                try {
                    active.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, group(still))
                    capture = still
                } catch (unsupported: IllegalArgumentException) {
                    AppLog.add(context, "Kamera: kein zusätzliches Foto möglich, Regal nutzt Vorschaubild")
                    active.unbindAll()
                    active.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, group(null))
                }
            }
            awaitCancellation()
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { hint = "Kamera konnte nicht gestartet werden"; AppLog.add(context, "Kamerastart: ${error.javaClass.simpleName}") }
        finally {
            analysis?.clearAnalyzer()
            worker.cancel()
            withContext(NonCancellable) { worker.coroutineContext[Job]?.join() }
            // An earlier screen may finish cleanup after the next scanner has already bound.
            withContext(NonCancellable + Dispatchers.Main.immediate) {
                provider?.unbind(*listOfNotNull(previewUseCase, analysis, capture).toTypedArray())
            }
            barcodeScanner.close(); recognizer.close(); executor.shutdown()
        }
    }
}

class ShelfScanCorrection(val groupId: String, val confirm: (String, String) -> Unit)

@Composable
internal fun ScannerLayout(
    mode: ScannerMode, correcting: Boolean, hint: String, observed: String, shelf: Boolean,
    finalizing: Boolean, onConfirm: () -> Unit, onModeChange: (ScannerMode) -> Unit, onClose: () -> Unit,
    modifier: Modifier = Modifier, panelModifier: Modifier = Modifier, oldScriptSlot: Boolean = false,
    oldScriptOffer: Boolean = false, onOldScript: () -> Unit = {}, preview: @Composable () -> Unit
) {
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    BoxWithConstraints(modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).safeDrawingPadding().background(Color.Black)) {
        // Large fonts need a little more room so the mode bar stays visible; the preview stays at least as large as before.
        val panelLimit = maxHeight * if (LocalConfiguration.current.fontScale >= 1.3f) .45f else .4f
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.fillMaxWidth().weight(1f)) { preview() }
            // The panel's content has a fixed structure (hint 2 lines, text 3 lines, one button row, mode bar), so its
            // height never changes with recognised text and the preview keeps its size; capped for small windows.
            Box(Modifier.widthIn(max = 560.dp).fillMaxWidth().heightIn(max = panelLimit).padding(8.dp)) {
                Surface(modifier = panelModifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer) {
                    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(if (landscape) 4.dp else 8.dp)) {
                        Text(hint, style = MaterialTheme.typography.titleMedium, minLines = if (landscape) 1 else 2,
                            maxLines = if (landscape) 1 else 2, overflow = TextOverflow.Ellipsis)
                        val textLines = if (landscape) 1 else 3
                        Text(observed, minLines = textLines, maxLines = textLines,
                            overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                        val searchButton: @Composable (Modifier) -> Unit = { mod ->
                            Button(onClick = onConfirm, enabled = !finalizing && observed.isNotBlank(),
                                modifier = mod.heightIn(min = ActionButtonHeight),
                                colors = ButtonDefaults.buttonColors(
                                    disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                    disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant
                                )) {
                                Text(if (finalizing) "Buchrücken werden gelesen …" else if (shelf) "Buchrücken jetzt lesen" else "Jetzt suchen",
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                            }
                        }
                        // In Buch mode a fixed slot for "Alte Schrift lesen" is always reserved (disabled until a steady
                        // image shows no readable text), so nothing ever shifts under the user's finger.
                        if (oldScriptSlot) {
                            val oldScriptButton: @Composable (Modifier) -> Unit = { mod ->
                                OutlinedButton(onClick = onOldScript, enabled = oldScriptOffer && !finalizing && observed.isBlank(),
                                    modifier = mod.heightIn(min = ActionButtonHeight)) {
                                    Text("Alte Schrift lesen", textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                                }
                            }
                            // One row at every font size: labels may wrap, but the panel stays compact so the preview keeps its size.
                            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                searchButton(Modifier.weight(1f).fillMaxHeight()); oldScriptButton(Modifier.weight(1f).fillMaxHeight())
                            }
                        } else searchButton(Modifier.fillMaxWidth())
                        ScannerModeBar(mode, onModeChange, !finalizing && !correcting, onClose)
                    }
                }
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

/**
 * Reads shelf regions from a fresh still image when its framing matches the analysed frame;
 * otherwise, or if capturing fails or takes too long, from the analysed frame itself.
 */
private suspend fun readShelfWithStill(context: android.content.Context, capture: ImageCapture?, frame: Bitmap,
    pieces: List<OcrPiece>, recognizer: com.google.mlkit.vision.text.TextRecognizer): ShelfImageResult? {
    val still = capture?.let { captureStill(context, it, maxSide = 2560) }
    // Same framing is not enough: the picture is taken after the analysed frame, so the camera may
    // have moved. Only use it when its content still matches the frame the text positions come from.
    val sameScene = still != null && still.width > frame.width &&
        abs(still.width.toFloat() / still.height - frame.width.toFloat() / frame.height) <= .02f * frame.width / frame.height &&
        frameDifference(imageSample(frame), imageSample(still)).also { AppLog.add(context, "Regal: Foto-Abweichung ${it.toInt()}") } < STILL_MATCH_DIFFERENCE
    if (!sameScene) {
        still?.recycle()
        return readShelfRegions(frame, recognizer, protectedPieces = pieces)
    }
    still!!
    return try {
        val f = still.width.toFloat() / frame.width
        AppLog.add(context, "Regal: Foto ${still.width}×${still.height} statt ${frame.width}×${frame.height}")
        readShelfRegions(still, recognizer, protectedPieces = pieces.map { p ->
            p.copy(left = p.left * f, top = p.top * f, right = p.right * f, bottom = p.bottom * f)
        })
    } finally { still.recycle() }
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
        try {
            val raw = proxy.toBitmap()
            val scale = minOf(1f, maxSide.toFloat() / maxOf(raw.width, raw.height))
            val matrix = Matrix().apply { postRotate(proxy.imageInfo.rotationDegrees.toFloat()); postScale(scale, scale) }
            val upright = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true)
            if (upright !== raw) raw.recycle()
            upright
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            AppLog.add(context, "Regal-Foto nicht lesbar (${error.javaClass.simpleName})")
            null
        } finally { proxy.close() }
    }

/**
 * Mean brightness change per sample (0–255) still counted as a steady image. 8 was too strict
 * for a hand-held phone (and for screens, which flicker); 12 still rejects real movement.
 */
private const val STEADY_DIFFERENCE = 12
/** Still picture and analysis frame differ in exposure and processing, so allow twice the steady motion. */
private const val STILL_MATCH_DIFFERENCE = 24

/**
 * Mean per-sample change after removing the overall brightness shift, so exposure changes and
 * screen flicker do not count as movement; shifting content still does.
 */
internal fun frameDifference(old: IntArray, new: IntArray): Double {
    val shift = (new.sum() - old.sum()).toDouble() / old.size
    return old.indices.sumOf { abs(new[it] - old[it] - shift) } / old.size
}

private fun wordOverlap(a: String, b: String): Float {
    if (a.isBlank() || b.isBlank()) return 0f
    val x = a.split(' ').toSet(); val y = b.split(' ').toSet()
    return x.intersect(y).size.toFloat() / x.union(y).size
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

private fun imageSample(bitmap: Bitmap): IntArray {
    val small = Bitmap.createScaledBitmap(bitmap, 64, 64, true)
    return IntArray(4096) { index ->
        val color = small.getPixel(index % 64, index / 64)
        (android.graphics.Color.red(color) * 299 + android.graphics.Color.green(color) * 587 + android.graphics.Color.blue(color) * 114) / 1000
    }.also { if (small !== bitmap) small.recycle() }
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
