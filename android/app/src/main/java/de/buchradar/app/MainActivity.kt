@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package de.buchradar.app

import de.buchradar.app.ui.ActionButtonHeight
import de.buchradar.app.ui.ImportantButtonHeight
import androidx.room.withTransaction
import androidx.compose.ui.input.key.type

import androidx.compose.ui.input.key.onPreviewKeyEvent

import androidx.compose.ui.input.key.key

import androidx.compose.ui.input.key.KeyEventType

import androidx.compose.ui.input.key.Key

import kotlinx.coroutines.withTimeoutOrNull

import androidx.compose.foundation.verticalScroll

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.ui.unit.Dp

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.foundation.selection.triStateToggleable
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import de.buchradar.app.data.BookEntity
import de.buchradar.app.data.ISBN_TAKEN
import de.buchradar.app.data.BuchRadarDatabase
import de.buchradar.app.domain.BookIdentity
import de.buchradar.app.domain.BookInputFormat
import de.buchradar.app.domain.BookListQuery
import de.buchradar.app.domain.catchingOperation
import de.buchradar.app.domain.BookInput
import de.buchradar.app.domain.SaleList
import kotlinx.coroutines.delay
import de.buchradar.app.scanner.BookScannerView
import de.buchradar.app.scanner.ShelfScanCorrection
import de.buchradar.app.scanner.ScannerMode
import de.buchradar.app.ui.BuchRadarTheme
import de.buchradar.app.ui.InfoBanner
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    /** Buyer section a "Paket lohnt sich" notification asked for ("" = list by buyer without a section). */
    private val openBuyer = androidx.compose.runtime.mutableStateOf<String?>(null)
    private var bookListStateHolder: androidx.compose.foundation.lazy.LazyListState? = null

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(PackageNotifier.EXTRA_BUYER)?.let { openBuyer.value = it }
    }

    @OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) intent?.getStringExtra(PackageNotifier.EXTRA_BUYER)?.let { openBuyer.value = it }
        de.buchradar.app.access.AccessKeys.init(applicationContext)
        BooklookerRefresh.schedule(applicationContext)
        setContent {
            val context = LocalContext.current
            var themeMode by rememberSaveable {
                mutableStateOf(context.getSharedPreferences("buchradar_settings", MODE_PRIVATE).getString("theme", "system") ?: "system")
            }
            val darkMode = when (themeMode) {
                "dark" -> true
                "light" -> false
                else -> isSystemInDarkTheme()
            }
            BuchRadarTheme(darkTheme = darkMode) {
                val colorScheme = MaterialTheme.colorScheme
                val view = LocalView.current
                SideEffect {
                    window.statusBarColor = colorScheme.surface.toArgb()
                    window.navigationBarColor = colorScheme.surfaceContainer.toArgb()
                    WindowInsetsControllerCompat(window, view).apply {
                        isAppearanceLightStatusBars = !darkMode
                        isAppearanceLightNavigationBars = !darkMode
                    }
                }
                val database = remember(context) { BuchRadarDatabase.get(context) }
                val dao = remember(database) { database.bookDao() }
                LaunchedEffect(Unit) { catchingOperation { MomoxCheckCoordinator.resumeIfAccessArrived(context) } }
                // Once: titles and authors stored before text cleaning (NFC, no control characters).
                LaunchedEffect(Unit) {
                    val prefs = context.getSharedPreferences("buchradar_diagnostics", android.content.Context.MODE_PRIVATE)
                    if (!prefs.getBoolean("text_clean_v1", false)) catchingOperation {
                        val fixed = de.buchradar.app.data.BuchRadarDatabase.get(context).bookDao().cleanStoredText()
                        if (fixed > 0) AppLog.add(context, "Titel bereinigt: $fixed")
                        prefs.edit().putBoolean("text_clean_v1", true).apply()
                    }
                }
                val books by dao.observeAll().collectAsState(initial = emptyList())
                val soldBooks by dao.observeSold().collectAsState(initial = emptyList())
                val pendingIsbns by dao.observePendingIsbns().collectAsState(initial = emptyList())
                val pendingSet = remember(pendingIsbns) { pendingIsbns.toSet() }
                val offerHistory by dao.observeOffers().collectAsState(initial = emptyList())
                val offersByIsbn = remember(offerHistory) { offerHistory.groupBy { it.isbn } }
                val booklookerRows by dao.observeLatest(de.buchradar.app.data.CheckHistory.SOURCE_BOOKLOOKER).collectAsState(initial = emptyList())
                // booklooker switched off in the settings: its stored prices disappear from the list as well.
                val booklookerByIsbn = remember(booklookerRows) { if (BooklookerRefresh.marketOn(context, de.buchradar.app.data.CheckHistory.SOURCE_BOOKLOOKER)) booklookerRows.associateBy { it.isbn } else emptyMap() }
                val kleinanzeigenRows by dao.observeLatest(de.buchradar.app.data.CheckHistory.SOURCE_KLEINANZEIGEN).collectAsState(initial = emptyList())
                val kleinanzeigenByKey = remember(kleinanzeigenRows) { kleinanzeigenRows.associate { it.isbn to de.buchradar.app.network.Kleinanzeigen.Summary.decode(it.detail) } }
                val allBuyerRows by dao.observeLatestBuyers().collectAsState(initial = emptyList())
                // Buyers switched off in "Ankäufer anzeigen" disappear everywhere; their prices are still fetched.
                val buyerRows = allBuyerRows.filter { BooklookerRefresh.shown(context, it.source) }
                val buyersByIsbn = remember(buyerRows) {
                    val now = System.currentTimeMillis()
                    buyerRows.groupBy { it.isbn }.mapValues { (_, rows) ->
                        val keep = de.buchradar.app.domain.BuyerMerge.keep(rows.map { de.buchradar.app.domain.BuyerMerge.Row(it.source, it.seenAt, it.source.startsWith("wzm-")) }, now)
                        rows.filter { it.source in keep }
                    }
                }
                val offerMarks by dao.observeOfferMarks().collectAsState(initial = emptyList())
                val marksByIsbn = remember(offerMarks) {
                    de.buchradar.app.domain.BookListQuery.ignoredMomox = offerMarks.filter { it.source == "momox" && it.mark == de.buchradar.app.data.OfferMark.IGNORE }.map { it.isbn }.toSet()
                    offerMarks.groupBy { it.isbn }
                }
                val bookListState = rememberLazyListState()
                bookListStateHolder = bookListState
                var filterMenuOpen by remember { mutableStateOf(false) }
                // While typing (field focused and keyboard shown), the navigation steps aside so the bottom
                // search sits right above the keyboard; it returns as soon as the keyboard closes.
                var searchFocused by remember { mutableStateOf(false) }
                val session: BookSessionViewModel = viewModel()
                val scope = session.viewModelScope
                val uiScope = rememberCoroutineScope()
                val snackbar = remember { SnackbarHostState() }
                val keyboard = LocalSoftwareKeyboardController.current

                val search = session.search
                // From a "Paket lohnt sich" notification: list by buyer, scrolled to that buyer's section.
                val requestedBuyer = openBuyer.value
                LaunchedEffect(requestedBuyer) {
                    val buyer = requestedBuyer ?: return@LaunchedEffect
                    session.settingsOpen.value = false; session.detailsBook.value = null
                    search.showSold.value = false; search.sortMode.value = BookListQuery.SORT_BUYER
                    openBuyer.value = null
                    if (buyer.isNotEmpty()) repeat(60) {
                        val state = bookListStateHolder ?: return@repeat
                        state.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "group:$buyer" }?.let { state.scrollToItem(it.index); return@LaunchedEffect }
                        val last = state.layoutInfo.visibleItemsInfo.lastOrNull()?.index
                        if (last != null) state.scrollToItem(last)
                        kotlinx.coroutines.delay(50)
                    }
                }
                var searchInput by search.input
                val inputAction = remember(searchInput) { BookInputFormat.classify(searchInput) }
                val hasSearchInput = searchInput.isNotEmpty()
                var lastListQuery by remember { mutableStateOf(searchInput) }
                val singleSearchBusy = search.busy
                val shelfState by session.shelfReview.state.collectAsState()
                val shelfBusy by session.shelfReview.busy.collectAsState()
                val shelfError by session.shelfReview.error.collectAsState()
                val isSearching = singleSearchBusy || shelfBusy
                val checkRun by dao.observeRun().collectAsState(initial = null)
                val isCheckingMomox = checkRun?.let { it.finishedAt == null && it.completed < it.total } == true
                val momoxProgress = checkRun?.completed ?: 0
                val momoxTotal = checkRun?.total ?: 0
                var message by search.message
                var detailsBook by session.detailsBook
                var manualEntry by session.manualEntry
                var editingBook by session.editingBook
                var deletingBook by session.deletingBook
                var scannerOpen by session.scannerOpen
                val coverCandidates = search.candidates
                var shelfReviewOpen by session.shelfReviewOpen
                var discardShelfConfirm by remember { mutableStateOf(false) }
                var shelfActionsOpen by remember { mutableStateOf(false) }
                val shelfResults = if (shelfReviewOpen) shelfState.groups.filterNot { it.postponed } else null
                val shelfTotalCount = shelfState.totalCount
                var shelfCorrectionQuery by session.shelfCorrectionQuery
                var shelfEditQuery by session.shelfEditQuery
                var shelfEditText by session.shelfEditText
                var scannerStartMode by session.scannerStartMode
                var settingsOpen by session.settingsOpen
                var saleOpen by session.saleOpen
                var showSoldBooks by search.showSold
                var selectionMode by session.selectionMode
                var selectedIsbns by session.selectedIsbns
                var statusFilter by search.statusFilter
                var sortMode by search.sortMode
                var sortMenuOpen by session.sortMenuOpen
                var momoxCheckDialogOpen by session.momoxCheckDialogOpen
                var momoxCheckMode by session.momoxCheckMode
                val cameraPermissionRequest = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestPermission()
                ) { granted ->
                    if (granted) scannerOpen = true
                    else {
                        message = "Für den Scanner wird Kamerazugriff benötigt. Du kannst ISBN oder Titel auch eintippen."
                        // The shelf review was paused for the scanner; without camera it continues.
                        shelfCorrectionQuery = null
                        if (shelfReviewOpen) session.shelfReview.resume()
                    }
                }
                val openScanner: (ScannerMode) -> Unit = { mode ->
                    keyboard?.hide()
                    search.leave()
                    scannerStartMode = mode
                    if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) scannerOpen = true
                    else cameraPermissionRequest.launch(Manifest.permission.CAMERA)
                }
                // Pending undo lives in the ViewModel, so a rotation keeps both the data and the action.
                // The snackbar host belongs to the list screen: while details or settings cover it, the
                // undo waits instead of timing out unseen, and the 12 s start again once the list is back.
                val pendingUndo = session.pendingUndo.value
                val undoHostVisible = !settingsOpen && !saleOpen && detailsBook == null
                LaunchedEffect(pendingUndo, undoHostVisible) {
                    val undo = pendingUndo ?: return@LaunchedEffect
                    if (!undoHostVisible) return@LaunchedEffect
                    snackbar.currentSnackbarData?.dismiss()
                    // Undo is the only way back for a removed book: keep it 12 s, longer than the
                    // short default some accessibility settings impose on "Long".
                    val result = withTimeoutOrNull(12_000) {
                        snackbar.showSnackbar(undo.text, actionLabel = "Rückgängig", withDismissAction = true, duration = SnackbarDuration.Indefinite)
                    } ?: run { snackbar.currentSnackbarData?.dismiss(); SnackbarResult.Dismissed }
                    if (session.pendingUndo.value === undo) session.pendingUndo.value = null
                    if (result == SnackbarResult.ActionPerformed) scope.launch {
                        val outcome = catchingOperation {
                            val skipped = undo.deleted.count { book -> dao.insert(book) == -1L }
                            if (skipped > 0) message = if (skipped == 1) "Nicht wiederhergestellt: Diese ISBN ist inzwischen wieder in der Liste."
                                else "$skipped Bücher nicht wiederhergestellt: Ihre ISBN ist inzwischen wieder in der Liste."
                            if (undo.sold.isNotEmpty()) dao.undoSales(undo.sold)
                        }
                        if (outcome.isFailure) message = "Rückgängig machen fehlgeschlagen."
                    }
                }
                val submitInput: (BookInput) -> Unit = { action ->
                    keyboard?.hide()
                    search.submit(action, books, soldBooks, insert = dao::insert)
                }
                val submitField: () -> Unit = {
                    if (showSoldBooks) keyboard?.hide()
                    else if (searchInput.isNotBlank() && !isSearching) submitInput(inputAction)
                }
                val searchKeyboardOptions = KeyboardOptions(
                    imeAction = if (!showSoldBooks && inputAction is BookInput.AddIsbn) ImeAction.Done else ImeAction.Search
                )
                val searchKeyboardActions = KeyboardActions(onDone = { submitField() }, onSearch = { submitField() })
                // How many books the other sources still have due in this cycle (largest gap of one switched-on buyer, or eBay).
                val otherSourcesDue: suspend () -> Int = {
                    val total = books.mapNotNull { de.buchradar.app.domain.BookIdentity.canonicalIsbn(it.isbn) }.distinct().size
                    val fresh = catchingOperation { dao.sourceProgress(System.currentTimeMillis() - BooklookerRefresh.intervalMillis(context)) }.getOrDefault(emptyList())
                        .groupBy { it.source.removePrefix("wzm-") }.mapValues { (_, r) -> r.maxOf { it.books } }
                    val dueBuyers = de.buchradar.app.network.Buyers.all.filter { BooklookerRefresh.fetches(context, it) && BooklookerRefresh.enabled(context, it) }
                        .maxOfOrNull { maxOf(0, total - (fresh[it.id] ?: 0)) } ?: 0
                    // eBay counts due books the same way as its regular check.
                    val ebayDue = if (!de.buchradar.app.network.EbayPriceSource.forApp(context).enabled || !BooklookerRefresh.marketOn(context, de.buchradar.app.data.CheckHistory.SOURCE_EBAY) ||
                        System.currentTimeMillis() < de.buchradar.app.network.SourceGuard.pausedUntil(context, de.buchradar.app.data.CheckHistory.SOURCE_EBAY)) 0 else catchingOperation {
                        val latest = dao.latest(de.buchradar.app.data.CheckHistory.SOURCE_EBAY).associate { it.isbn to it.seenAt }
                        de.buchradar.app.network.Booklooker.due(books.map { it.isbn to it.soldAt }, latest, System.currentTimeMillis(), BooklookerRefresh.intervalMillis(context))
                            .count { de.buchradar.app.domain.BookIdentity.canonicalIsbn(it) == it }
                    }.getOrDefault(0)
                    maxOf(dueBuyers, ebayDue)
                }
                val runMomoxCheck: (List<BookEntity>) -> Unit = { snapshot ->
                    // Momox may be up to date while other buyers still have books due: those are asked anyway.
                    if (snapshot.isEmpty()) scope.launch {
                        val due = otherSourcesDue()
                        message = if (due > 0) {
                            BooklookerRefresh.schedule(context, now = true)
                            "Momox ist aktuell. Weitere Quellen: " + (if (due == 1) "1 Buch wird" else "$due Bücher werden") + " abgefragt."
                        } else "Alles ist aktuell, auch bei den weiteren Quellen."
                    }
                    else scope.launch {
                        if (catchingOperation { MomoxCheckCoordinator.enqueue(context, snapshot) }.isFailure)
                            message = "Prüfung konnte nicht gestartet werden. Bitte erneut versuchen."
                    }
                }
                val restoreSold: (List<String>) -> Unit = { ids ->
                    scope.launch {
                        val restored = catchingOperation { dao.updateSoldStatus(ids, null) }
                        message = if (restored.isSuccess) (if (ids.size == 1) "Buch zurück in Meine Bücher gelegt." else "${ids.size} Bücher zurück in Meine Bücher gelegt.")
                            else "Zurückholen fehlgeschlagen. Bitte erneut versuchen."
                    }
                }
                // Marks only books that are still active; from the sale screen all or nothing at the shown
                // offers. The undo and the message name exactly the rows that changed.
                // onDone: null = failed, false = offers changed (nothing written), true = written.
                val markSoldChecked: (List<String>, Map<String, Int?>?, (Boolean?) -> Unit) -> Unit = { ids, expected, onDone ->
                    scope.launch {
                        val soldAt = System.currentTimeMillis()
                        val marked = catchingOperation { dao.markSold(ids, soldAt, expected) }
                        val changed = marked.getOrNull()
                        if (marked.isFailure) message = "Markieren fehlgeschlagen. Bitte erneut versuchen."
                        else if (changed != null) {
                            if (changed.isNotEmpty()) {
                                val undo = PendingUndo(if (changed.size == 1) "Als verkauft markiert" else "${changed.size} Bücher als verkauft markiert",
                                    sold = changed.associateWith { soldAt })
                                session.pendingUndo.value = session.pendingUndo.value?.plus(undo) ?: undo
                            }
                            val skipped = ids.distinct().size - changed.size
                            if (skipped > 0) message = if (skipped == 1) "1 Buch war schon als verkauft markiert." else "$skipped Bücher waren schon als verkauft markiert."
                        }
                        onDone(if (marked.isFailure) null else changed != null)
                    }
                }
                val markSold: (List<String>) -> Unit = { ids -> markSoldChecked(ids, null) {} }
                var deletingSelection by remember { mutableStateOf<List<String>?>(null) }
                // Several selected books at once; one undo brings all of them back.
                val deleteBooks: (List<String>) -> Unit = { ids ->
                    scope.launch {
                        val db = BuchRadarDatabase.get(context)
                        val deleted = catchingOperation { db.withTransaction { ids.mapNotNull { id -> dao.deleteBook(id) } } }
                        val rows = deleted.getOrNull().orEmpty()
                        when {
                            deleted.isFailure -> message = "Entfernen fehlgeschlagen. Es wurde nichts verändert."
                            rows.isNotEmpty() -> {
                                val undo = PendingUndo(if (rows.size == 1) "1 Buch entfernt" else "${rows.size} Bücher entfernt", deleted = rows)
                                session.pendingUndo.value = session.pendingUndo.value?.plus(undo) ?: undo
                            }
                        }
                    }
                }
                val deleteBook: (BookEntity) -> Unit = { book ->
                    scope.launch {
                        // Undo restores the row as it was deleted, including a check finished meanwhile.
                        val deleted = catchingOperation { dao.deleteBook(book.id) }
                        val row = deleted.getOrNull()
                        when {
                            deleted.isFailure -> message = "Entfernen fehlgeschlagen. Bitte erneut versuchen."
                            row == null -> message = "Dieses Buch war bereits entfernt."
                            // The check history stays keyed by ISBN, so undo restores the full book.
                            else -> {
                                val undo = PendingUndo(row.title?.let { "„$it“ entfernt" } ?: "Buch entfernt", deleted = listOf(row))
                                session.pendingUndo.value = session.pendingUndo.value?.plus(undo) ?: undo
                            }
                        }
                    }
                }
                val eligible = remember(books) { SaleList.eligibleForCheck(books) }
                var checkTime by remember(eligible) { mutableStateOf(System.currentTimeMillis()) }
                LaunchedEffect(eligible) {
                    lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                        while (true) {
                            checkTime = System.currentTimeMillis()
                            val next = SaleList.nextRecheckAt(eligible, checkTime) ?: break
                            delay((next - checkTime).coerceAtLeast(1L))
                        }
                    }
                }
                val searchShelf: (List<String>) -> Unit = { spines ->
                    scannerOpen = false
                    shelfReviewOpen = true
                    session.shelfReview.append(spines)
                    message = null
                }
                val correctShelfGroup: (String, String) -> Unit = { groupId, text ->
                    session.shelfReview.correct(groupId, text)
                    shelfCorrectionQuery = null
                    shelfEditQuery = null
                    message = null
                }
                val closeShelfReview: () -> Unit = {
                    session.shelfReview.pause()
                    shelfReviewOpen = false
                    scannerOpen = false
                    shelfEditQuery = null
                    shelfCorrectionQuery = null
                }
                val closeCandidates = search::leave
                // Sales plan over all active books, also the source of the "bei einem Ankäufer" filter.
                val built = remember(books, buyerRows, offerMarks) {
                    de.buchradar.app.domain.PlanBuilder.build(books, buyerRows, offerMarks,
                        de.buchradar.app.domain.Staleness.limitMillis(BooklookerRefresh.intervalMillis(context)), System.currentTimeMillis(),
                        { BooklookerRefresh.minCents(context, it) }, de.buchradar.app.network.Buyers::label)
                }
                BookListQuery.buyableIds = built.plan.assignments.keys + built.plan.unassigned
                BookListQuery.answeredIsbns = buyerRows.filter { it.status != "ERROR" }.map { it.isbn }.toSet()
                BookListQuery.buyingIsbns = buyerRows.filter { it.status == "BUYS" }.map { it.isbn }.toSet()
                BookListQuery.failedIsbns = buyerRows.filter { it.status == "ERROR" }.map { it.isbn }.toSet()
                val visibleBooks = remember(books, soldBooks, showSoldBooks, statusFilter, sortMode, searchInput, built, buyerRows) {
                    // Status chips exist only for active books; a filter chosen there must not hide sold books.
                    BookListQuery.apply(if (showSoldBooks) soldBooks else books, searchInput,
                        if (showSoldBooks) BookListQuery.FILTER_ALL else statusFilter,
                        if (showSoldBooks && sortMode == BookListQuery.SORT_BUYER) BookListQuery.SORT_RECENT else sortMode, showSoldBooks)
                }
                val totals = remember(books, soldBooks, showSoldBooks) { BookListQuery.totals(if (showSoldBooks) soldBooks else books) }
                val visibleIds = visibleBooks.map { it.id }.toSet()
                val selectedVisibleIds = selectedIsbns.intersect(visibleIds)
                val exitSelection: () -> Unit = { selectionMode = false; selectedIsbns = emptySet() }
                BackHandler(enabled = selectionMode && !scannerOpen) { exitSelection() }
                BackHandler(enabled = !scannerOpen && (shelfResults != null || coverCandidates.isNotEmpty())) { closeShelfReview(); closeCandidates() }

                if (settingsOpen) {
                    SettingsScreen(themeMode, { themeMode = it }, { settingsOpen = false; session.settingsAtSources.value = false }, session.settingsAtSources.value)
                    return@BuchRadarTheme
                }
                if (saleOpen) {
                    val draft = session.saleDraft
                    SaleScreen(books, chosenIds = draft.value, onChosenChange = { draft.value = it },
                        onClose = { saleOpen = false }, onRecheck = runMomoxCheck,
                        onMarkSold = { expected, onResult ->
                            val sent = draft.value
                            markSoldChecked(expected.keys.toList(), expected) { outcome ->
                                onResult(outcome)
                                // Only the draft that was sent closes; a newer one opened meanwhile stays.
                                if (outcome == true && draft.value === sent) saleOpen = false
                            }
                        })
                    return@BuchRadarTheme
                }
                detailsBook?.let { original ->
                    val current = (books + soldBooks).firstOrNull { it.id == original.id } ?: original
                    BookDetailsScreen(current, onClose = { detailsBook = null },
                        onEdit = { detailsBook = null; editingBook = it },
                        onMarkSold = { detailsBook = null; markSold(listOf(it.id)) },
                        onRestore = { detailsBook = null; restoreSold(listOf(it.id)) },
                        onDelete = { detailsBook = null; deletingBook = it })
                    return@BuchRadarTheme
                }
                BookListScrollEffect(bookListState, search.scrollToBookId.value?.let { "book:$it" }, listOfNotNull(LIST_HEADER_KEY, "static:message".takeIf { message != null }) + visibleBooks.map { "book:${it.id}" },
                    enabled = !scannerOpen && shelfResults == null && coverCandidates.isEmpty()) {
                    search.scrollToBookId.value = null
                }
                val onListScreen = !scannerOpen && shelfResults == null && coverCandidates.isEmpty()

                Scaffold(
                    snackbarHost = { SnackbarHost(snackbar) },
                    topBar = {
                        if (!scannerOpen) TopAppBar(
                            colors = TopAppBarDefaults.topAppBarColors(containerColor = if (selectionMode) colorScheme.secondaryContainer else colorScheme.surface),
                            navigationIcon = {
                                when {
                                    selectionMode && onListScreen -> IconButton(onClick = exitSelection) { Icon(Icons.Filled.Close, contentDescription = "Auswahl beenden") }
                                    shelfResults != null || coverCandidates.isNotEmpty() -> IconButton(onClick = { closeShelfReview(); closeCandidates() }) {
                                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Zurück zur Liste")
                                    }
                                }
                            },
                            title = {
                                when {
                                    selectionMode && onListScreen -> Text("${selectedVisibleIds.size} ausgewählt")
                                    shelfResults != null -> Text("Regal-Funde")
                                    coverCandidates.isNotEmpty() -> Text("Treffer auswählen")
                                    else -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                        // Same look as the launcher icon; the adaptive foreground has a wide safe zone.
                                        Box(Modifier.size(38.dp).clip(CircleShape).background(androidx.compose.ui.res.colorResource(R.color.ic_launcher_background))) {
                                            Image(painter = painterResource(R.drawable.ic_launcher_foreground), contentDescription = null, modifier = Modifier.fillMaxSize().scale(1.45f))
                                        }
                                        Text(stringResource(R.string.app_name), fontWeight = FontWeight.Bold)
                                    }
                                }
                            },
                            actions = {
                                if (selectionMode && onListScreen) {
                                    val allSelected = visibleBooks.isNotEmpty() && selectedVisibleIds.size == visibleBooks.size
                                    TextButton(onClick = { selectedIsbns = if (allSelected) selectedIsbns - visibleIds else selectedIsbns + visibleIds }) {
                                        Text(if (allSelected) "Keine" else "Alle")
                                    }
                                } else if (shelfResults != null) {
                                    if (shelfState.groups.isNotEmpty() || shelfError != null) Box {
                                        IconButton(onClick = { shelfActionsOpen = true }) { Icon(Icons.Filled.MoreVert, contentDescription = "Regalaktionen") }
                                        DropdownMenu(expanded = shelfActionsOpen, onDismissRequest = { shelfActionsOpen = false }) {
                                            DropdownMenuItem(text = { Text("Regal-Funde verwerfen") }, onClick = { shelfActionsOpen = false; discardShelfConfirm = true })
                                        }
                                    }
                                } else if (onListScreen) {
                                    IconButton(onClick = { search.leave(); settingsOpen = true }) { Icon(Icons.Filled.Settings, contentDescription = "Einstellungen öffnen") }
                                }
                            }
                        )
                    },
                    bottomBar = {
                        if (onListScreen && selectionMode) Surface(color = colorScheme.surfaceContainer, shadowElevation = 8.dp, modifier = Modifier.navigationBarsPadding()) {
                            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                Button(onClick = {
                                    val ids = selectedVisibleIds.toList()
                                    exitSelection()
                                    if (showSoldBooks) restoreSold(ids) else markSold(ids)
                                }, enabled = selectedVisibleIds.isNotEmpty(), modifier = Modifier.fillMaxWidth().heightIn(min = ActionButtonHeight)) {
                                    Icon(painterResource(if (showSoldBooks) R.drawable.ic_books else R.drawable.ic_sold), contentDescription = null, modifier = Modifier.padding(end = 8.dp))
                                    Text(if (showSoldBooks) "Zurück in Meine Bücher (${selectedVisibleIds.size})" else "Als verkauft markieren (${selectedVisibleIds.size})")
                                }
                                // Secondary and quieter: removing is rarer than marking as sold.
                                TextButton(onClick = { deletingSelection = selectedVisibleIds.toList() }, enabled = selectedVisibleIds.isNotEmpty(),
                                    modifier = Modifier.heightIn(min = 40.dp)) {
                                    Text("Entfernen (${selectedVisibleIds.size})", color = if (selectedVisibleIds.isNotEmpty()) colorScheme.error else colorScheme.onSurfaceVariant)
                                }
                            }
                        } else if (onListScreen && !(searchFocused && WindowInsets.isImeVisible)) NavigationBar(containerColor = colorScheme.surfaceContainer) {
                            NavigationBarItem(
                                selected = !showSoldBooks,
                                onClick = { if (showSoldBooks) search.leave(); showSoldBooks = false; exitSelection() },
                                icon = { Icon(painterResource(R.drawable.ic_books), contentDescription = null) },
                                label = { Text("Bücher", maxLines = 1, overflow = TextOverflow.Ellipsis) }
                            )
                            NavigationBarItem(
                                selected = false,
                                enabled = !isSearching,
                                onClick = { openScanner(ScannerMode.AUTOMATIC) },
                                modifier = Modifier.semantics { role = Role.Button },
                                icon = { Icon(painterResource(R.drawable.ic_camera), contentDescription = null) },
                                label = { Text("Scannen", maxLines = 1, overflow = TextOverflow.Ellipsis) }
                            )
                            NavigationBarItem(
                                selected = showSoldBooks,
                                onClick = { if (!showSoldBooks) search.leave(); showSoldBooks = true; exitSelection() },
                                icon = { Icon(painterResource(R.drawable.ic_sold), contentDescription = null) },
                                label = { Text("Verkauft", maxLines = 1, overflow = TextOverflow.Ellipsis) }
                            )
                        }
                    }
                ) { padding ->
                    if (scannerOpen) {
                        BookScannerView(
                            initialMode = scannerStartMode,
                            correction = shelfCorrectionQuery?.let { groupId ->
                                ShelfScanCorrection(groupId) { target, text ->
                                    scannerOpen = false
                                    correctShelfGroup(target, text)
                                }
                            },
                            onBarcode = { rawValue ->
                                AppLog.add(context, "Barcode erkannt (${rawValue.length} Zeichen)")
                                scannerOpen = false
                                val action = BookInputFormat.classify(rawValue)
                                if (action !is BookInput.AddIsbn) message = "Kein gültiger Buch-Barcode erkannt."
                                else {
                                    shelfReviewOpen = false
                                    searchInput = BookInputFormat.autoFormatIsbn(action.isbn)
                                    submitInput(action)
                                }
                            },
                            onTextConfirmed = { text, frame ->
                                val action = BookInputFormat.classify(text)
                                AppLog.add(context, "OCR-Text übernommen (${text.length} Zeichen)")
                                scannerOpen = false
                                shelfReviewOpen = false
                                searchInput = if (action is BookInput.AddIsbn) BookInputFormat.autoFormatIsbn(action.isbn) else text
                                // The search owns the frame from here on and releases it on every path.
                                search.submit(action, books, soldBooks, frame, dao::insert)
                            },
                            onOldScriptPhoto = { photo ->
                                AppLog.add(context, "Foto für alte Schrift übernommen")
                                scannerOpen = false
                                shelfReviewOpen = false
                                searchInput = ""
                                // The search owns the photo from here on and releases it on every path.
                                search.readPhoto(photo)
                            },
                            onShelfConfirmed = { spines, warning ->
                                AppLog.add(context, "Regal-OCR übernommen (${spines.size} Buchrücken)")
                                searchInput = ""
                                searchShelf(spines)
                                message = warning
                            },
                            onClose = { scannerOpen = false; shelfCorrectionQuery = null; if (shelfReviewOpen) session.shelfReview.resume() }
                        )
                    } else if (shelfResults != null) {
                        val groups = shelfResults
                        val postponedCount = shelfState.groups.count { it.postponed }
                        LazyColumn(
                            Modifier.fillMaxSize().padding(padding),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            item {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(if (shelfBusy) "Buchrücken werden gesucht …" else "Noch ${shelfState.groups.size} von $shelfTotalCount Buchrücken offen.",
                                        style = MaterialTheme.typography.bodyLarge)
                                    if (isSearching) LinearProgressIndicator(Modifier.fillMaxWidth())
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Button(onClick = { session.shelfReview.pause(); shelfCorrectionQuery = null; openScanner(ScannerMode.SHELF) }, modifier = Modifier.weight(1f).heightIn(min = ImportantButtonHeight)) {
                                            Icon(painterResource(R.drawable.ic_camera), null, Modifier.padding(end = 8.dp)); Text("Weitere scannen")
                                        }
                                        OutlinedButton(modifier = Modifier.heightIn(min = ActionButtonHeight), onClick = closeShelfReview) { Text("Zur Liste") }
                                    }
                                    if (postponedCount > 0) TextButton(onClick = { session.shelfReview.restorePostponed() }) { Text("Zurückgestellte Funde ($postponedCount) weiterbearbeiten") }
                                    if (groups.any { it.error != null }) TextButton(onClick = { session.shelfReview.retryFailures() }) {
                                        Icon(Icons.Filled.Refresh, null, Modifier.padding(end = 6.dp)); Text("Fehlgeschlagene Suchen wiederholen")
                                    }
                                    shelfError?.let {
                                        InfoBanner(it)
                                        TextButton(onClick = { session.shelfReview.resume() }) { Text("Erneut versuchen") }
                                    }
                                    message?.let { InfoBanner(it, onDismiss = { message = null }) }
                                    if (!isSearching && groups.isEmpty()) Text(when {
                                        postponedCount > 0 -> "Die übrigen Funde sind für später zurückgestellt."
                                        shelfTotalCount == 0 -> "Keine offenen Buchrücken. Scanne ein Regal, um Funde zu sammeln."
                                        else -> "Alle Buchrücken sind erledigt."
                                    }, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 16.dp))
                                }
                            }
                            items(groups, key = { "shelf-${it.id}" }) { group ->
                                Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = colorScheme.surfaceContainer)) {
                                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                                            Text("Erkannt: ${group.query}", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f).padding(top = 12.dp))
                                            // A misread spine is not a book: drop it without adding anything. Placed at the
                                            // top because a find can list several long candidates.
                                            TextButton(onClick = {
                                                session.shelfReview.complete(group.id)
                                                if (shelfEditQuery == group.id) shelfEditQuery = null
                                            }) { Text("Verwerfen", color = colorScheme.error) }
                                        }
                                        if (group.pending) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            LinearProgressIndicator(Modifier.weight(1f)); Text("Suche läuft …", style = MaterialTheme.typography.bodyMedium)
                                        }
                                        else if (group.error != null) Text(group.error, color = colorScheme.error)
                                        else if (group.candidates.isEmpty()) Text("Kein passender Katalogtreffer. Korrigiere den Text, nutze die Kamera oder stelle den Fund für später zurück.", style = MaterialTheme.typography.bodyMedium)
                                        group.warnings.forEach { Text(it, style = MaterialTheme.typography.bodyMedium, color = colorScheme.onSurfaceVariant) }
                                        group.candidates.forEach { candidate ->
                                            val isActive = books.any { (it.id == "shelf:${group.id}" && it.title == candidate.title && it.author == candidate.author) || candidate.isbn != null && it.isbn == candidate.isbn }
                                            val isSold = candidate.isbn?.let { isbn -> soldBooks.any { it.isbn == isbn } } == true
                                            CandidateCard(candidate, isActive, isSold) {
                                                val candidateIsbn = candidate.isbn.orEmpty()
                                                if (isSold) scope.launch {
                                                    val restored = catchingOperation { soldBooks.firstOrNull { it.isbn == candidateIsbn }?.let { dao.updateSoldStatus(listOf(it.id), null) } ?: 0 }
                                                    if (restored.getOrDefault(0) > 0) session.shelfReview.complete(group.id)
                                                    else message = "Zurückholen fehlgeschlagen. Der Fund bleibt erhalten."
                                                }
                                                else if (!isActive) {
                                                    scope.launch {
                                                        val saved = catchingOperation { dao.insert(BookEntity(candidateIsbn, candidate.title, candidate.author, candidate.publicationYear, candidate.coverUrl, metadataSource = candidate.sources.joinToString(), id = "shelf:${group.id}")) }
                                                        if (saved.isSuccess) {
                                                            session.shelfReview.complete(group.id)
                                                            message = if (saved.getOrNull() == -1L) "Bereits gespeichert." else "Hinzugefügt: ${candidate.title}"
                                                        } else message = "Speichern fehlgeschlagen. Der Fund bleibt erhalten."
                                                    }
                                                }
                                            }
                                            if (isActive) TextButton(onClick = { session.shelfReview.complete(group.id) }) {
                                                Icon(Icons.Filled.Check, null, Modifier.padding(end = 6.dp)); Text("Vorhandenes Buch bestätigen")
                                            }
                                        }
                                        if (shelfEditQuery == group.id) {
                                            OutlinedTextField(
                                                value = shelfEditText,
                                                onValueChange = { shelfEditText = it },
                                                label = { Text("Titel oder Autor korrigieren") },
                                                modifier = Modifier.fillMaxWidth(),
                                                singleLine = true,
                                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                                keyboardActions = KeyboardActions(onSearch = { if (shelfEditText.isNotBlank()) correctShelfGroup(group.id, shelfEditText) })
                                            )
                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                Button(onClick = { correctShelfGroup(group.id, shelfEditText) }, enabled = shelfEditText.isNotBlank(), modifier = Modifier.weight(1f).heightIn(min = ActionButtonHeight)) { Text("Korrigiert suchen") }
                                                TextButton(onClick = { shelfEditQuery = null }) { Text("Abbrechen") }
                                            }
                                        }
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            OutlinedButton(onClick = {
                                                session.shelfReview.pause()
                                                shelfCorrectionQuery = group.id
                                                openScanner(ScannerMode.SINGLE_BOOK)
                                            }, modifier = Modifier.weight(1f).heightIn(min = ActionButtonHeight)) { Icon(painterResource(R.drawable.ic_camera), null, Modifier.padding(end = 6.dp)); Text("Einzeln") }
                                            OutlinedButton(onClick = {
                                                shelfEditQuery = group.id
                                                shelfEditText = group.query
                                            }, modifier = Modifier.weight(1f).heightIn(min = ActionButtonHeight)) { Icon(Icons.Filled.Edit, null, Modifier.padding(end = 6.dp)); Text("Text ändern") }
                                        }
                                        TextButton(onClick = {
                                            session.shelfReview.postpone(group.id)
                                            if (shelfEditQuery == group.id) shelfEditQuery = null
                                        }) { Text("Für später zurückstellen") }
                                    }
                                }
                            }
                        }
                    } else if (coverCandidates.isNotEmpty()) {
                        Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = searchInput,
                                onValueChange = { if (it.isEmpty()) search.leave(); searchInput = it },
                                label = { Text("Suchtext bearbeiten") },
                                modifier = Modifier.fillMaxWidth(),
                                maxLines = 2,
                                keyboardOptions = searchKeyboardOptions,
                                keyboardActions = searchKeyboardActions
                            )
                            message?.let { InfoBanner(it, onDismiss = { if (it == OLD_SCRIPT_PROGRESS) search.cancelOldScript() else message = null }) }
                            // Manual old-script reading of the photographed single book, offered once per search.
                            if (search.oldScriptAvailable && !isSearching)
                                OutlinedButton(onClick = { search.readOldScriptNow() },
                                    modifier = Modifier.fillMaxWidth().heightIn(min = ImportantButtonHeight)) { Text("Alte Schrift lesen") }
                            Text("ISBN und Ausgabe vergleichen.",
                                style = MaterialTheme.typography.bodyMedium, color = colorScheme.onSurfaceVariant)
                            LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                items(coverCandidates, key = { it.candidateId }) { candidate ->
                                    val isActive = candidate.isbn?.let { isbn -> books.any { it.isbn == isbn } } == true
                                    val isSold = candidate.isbn?.let { isbn -> soldBooks.any { it.isbn == isbn } } == true
                                    CandidateCard(candidate, isActive, isSold) {
                                        val candidateIsbn = candidate.isbn.orEmpty()
                                        if (isSold) {
                                            soldBooks.firstOrNull { it.isbn == candidateIsbn }?.let { restoreSold(listOf(it.id)) }
                                            showSoldBooks = false
                                            closeCandidates()
                                        } else if (!isActive) scope.launch {
                                            val requestId = search.requestId
                                            val newBook = BookEntity(candidateIsbn, candidate.title, candidate.author, candidate.publicationYear, candidate.coverUrl, metadataSource = candidate.sources.joinToString())
                                            val saved = catchingOperation { dao.insert(newBook) }
                                            if (requestId != search.requestId) return@launch
                                            if (saved.isFailure) {
                                                message = "Buch konnte nicht gespeichert werden. Die Treffer bleiben erhalten."
                                                return@launch
                                            }
                                            closeCandidates()
                                            searchInput = ""
                                            statusFilter = BookListQuery.FILTER_ALL
                                            sortMode = BookListQuery.SORT_RECENT
                                            message = if (saved.getOrNull() == -1L) "Dieses Buch ist bereits gespeichert." else "Hinzugefügt: ${candidate.title}"
                                            if (saved.getOrNull() != -1L) search.scrollToBookId.value = newBook.id
                                        }
                                    }
                                }
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = { submitInput(inputAction) }, enabled = searchInput.isNotBlank() && !isSearching, modifier = Modifier.weight(1f).heightIn(min = ActionButtonHeight)) {
                                    Icon(if (inputAction is BookInput.AddIsbn) Icons.Filled.Add else Icons.Filled.Search, null, Modifier.padding(end = 6.dp))
                                    Text(if (inputAction is BookInput.AddIsbn) "ISBN hinzufügen" else "Erneut suchen")
                                }
                                TextButton(onClick = { closeCandidates(); searchInput = "" }, modifier = Modifier.weight(1f)) { Text("Zurück zur Eingabe") }
                            }
                        }
                    } else ListPane(padding) { availableHeight, wideActions ->
                        val searchHeight = availableHeight * .6f
                        val pinCount = availableHeight - searchHeight >= (72 * LocalDensity.current.fontScale).dp
                        LaunchedEffect(searchInput) {
                            if (searchInput != lastListQuery) {
                                lastListQuery = searchInput
                                // Saving or finding an existing ISBN clears the field and scrolls to that book.
                                if (hasSearchInput || search.scrollToBookId.value == null) bookListState.scrollToItem(0)
                            }
                        }
                        LazyColumn(
                            state = bookListState,
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (hasSearchInput) {
                                val count: @Composable () -> Unit = {
                                    Box(Modifier.fillMaxWidth().background(colorScheme.surface).padding(vertical = 4.dp)) {
                                        Text(BookListQuery.resultCountLabel(visibleBooks.size), style = MaterialTheme.typography.labelLarge)
                                    }
                                }
                                if (pinCount) stickyHeader(key = LIST_HEADER_KEY) { count() }
                                else item(key = LIST_HEADER_KEY) { count() }
                            } else item(key = LIST_HEADER_KEY) {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (!showSoldBooks && !selectionMode && (shelfState.groups.isNotEmpty() || shelfError != null)) Surface(
                                        color = colorScheme.surfaceContainerHigh, contentColor = colorScheme.onSurface,
                                        shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(Modifier.padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                            Icon(painterResource(R.drawable.ic_shelf), contentDescription = null, tint = colorScheme.tertiary)
                                            Text(if (shelfError != null) "Gespeicherte Regal-Funde" else "${shelfState.groups.size} Regal-Funde offen",
                                                Modifier.weight(1f).padding(horizontal = 10.dp), style = MaterialTheme.typography.bodyLarge)
                                            TextButton(enabled = !singleSearchBusy, onClick = { shelfReviewOpen = true; message = null; session.shelfReview.resume() }) {
                                                Text(if (shelfError != null) "Laden" else "Fortsetzen", fontWeight = FontWeight.Bold)
                                            }
                                        }
                                    }
                                    if (books.isNotEmpty() || showSoldBooks) ListOverview(if (showSoldBooks) "Verkaufte Bücher" else "Meine Bücher", totals, showValue = !showSoldBooks,
                                        onSell = if (!showSoldBooks && !selectionMode) ({ keyboard?.hide(); search.leave(); session.saleDraft.value = null; saleOpen = true }) else null)
                                    // Progress and controls follow the run, even if no active book is left.
                                    if (!showSoldBooks && (books.isNotEmpty() || checkRun != null)) {
                                        if (isCheckingMomox) Card(colors = CardDefaults.cardColors(containerColor = colorScheme.secondaryContainer), modifier = Modifier.fillMaxWidth()) {
                                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                                Text("Momox-Prüfung · $momoxProgress von $momoxTotal", style = MaterialTheme.typography.titleMedium)
                                                LinearProgressIndicator(progress = { if (momoxTotal > 0) momoxProgress / momoxTotal.toFloat() else 0f }, modifier = Modifier.fillMaxWidth())
                                                checkRun?.pausedReason?.let { Text(it, color = colorScheme.error) }
                                                // Wraps at large fonts instead of breaking "Prüfung beenden" mid-word.
                                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                    if (checkRun?.pausedReason != null) OutlinedButton(modifier = Modifier.heightIn(min = ActionButtonHeight), onClick = { scope.launch { catchingOperation { MomoxCheckCoordinator.resume(context) } } }) { Text("Erneut versuchen") }
                                                    TextButton(onClick = { scope.launch { catchingOperation { MomoxCheckCoordinator.cancel(context) } } }) { Text("Prüfung beenden") }
                                                }
                                            }
                                        } else if (!selectionMode) {
                                            val lastListCheck = checkRun?.finishedAt?.takeIf { checkRun?.pausedReason == null } ?: books.mapNotNull { it.lastCheckedAt }.maxOrNull()
                                            MomoxActionRow(
                                                lastCheckedAt = lastListCheck,
                                                checkDue = eligible.any { SaleList.needsRecheck(it, checkTime) },
                                                errors = totals.errorCount,
                                                canCheck = eligible.isNotEmpty(),
                                                onShowErrors = { statusFilter = BookListQuery.FILTER_ERROR },
                                                onCheck = { momoxCheckDialogOpen = true }
                                            )
                                        }
                                    }
                                    if (!showSoldBooks && !selectionMode && eligible.isNotEmpty()) NotYetAsked(
                                        eligible.mapNotNull { de.buchradar.app.domain.BookIdentity.canonicalIsbn(it.isbn) }.distinct().size) { session.settingsAtSources.value = true; settingsOpen = true }
                                    // Filter and sorting as two choice buttons on one line (wrapping only at large fonts);
                                    // the chips took two rows and made the header restless.
                                    if (!selectionMode && (if (showSoldBooks) soldBooks else books).isNotEmpty()) FlowRow(
                                        Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        if (!showSoldBooks) Box {
                                            val current = BookListQuery.filters.firstOrNull { it.first == statusFilter } ?: BookListQuery.filters.first()
                                            OutlinedButton(onClick = { filterMenuOpen = true }, modifier = Modifier.heightIn(min = ActionButtonHeight),
                                                contentPadding = PaddingValues(start = 14.dp, end = 8.dp)) {
                                                Icon(painterResource(R.drawable.ic_filter), contentDescription = null, modifier = Modifier.size(18.dp).padding(end = 2.dp))
                                                Text("${current.second} ${books.count { BookListQuery.matchesStatus(it, current.first) }}", maxLines = 1)
                                                Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
                                            }
                                            DropdownMenu(expanded = filterMenuOpen, onDismissRequest = { filterMenuOpen = false }) {
                                                BookListQuery.filters.forEach { (key, label) ->
                                                    val count = books.count { BookListQuery.matchesStatus(it, key) }
                                                    if (key == BookListQuery.FILTER_ALL || count > 0 || statusFilter == key) DropdownMenuItem(
                                                        text = { Text("$label $count") }, onClick = { statusFilter = key; filterMenuOpen = false },
                                                        trailingIcon = if (key == statusFilter) { { Icon(Icons.Filled.Check, contentDescription = "Ausgewählt") } } else null)
                                                }
                                            }
                                        }
                                        // Sold books have no buyer to group by; the sort stays on the right as in "Bücher".
                                        val shownSort = if (showSoldBooks && sortMode == BookListQuery.SORT_BUYER) BookListQuery.SORT_RECENT else sortMode
                                        if (showSoldBooks) androidx.compose.foundation.layout.Spacer(Modifier.size(0.dp))
                                        Box {
                                            TextButton(onClick = { sortMenuOpen = true }, modifier = Modifier.heightIn(min = 48.dp)) {
                                                Icon(painterResource(R.drawable.ic_sort), contentDescription = null, modifier = Modifier.size(18.dp).padding(end = 2.dp))
                                                Text(BookListQuery.sortLabel(shownSort), maxLines = 1)
                                                Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
                                            }
                                            DropdownMenu(expanded = sortMenuOpen, onDismissRequest = { sortMenuOpen = false }) {
                                                BookListQuery.sorts.filter { !showSoldBooks || it.first != BookListQuery.SORT_BUYER }.forEach { (key, label) ->
                                                    DropdownMenuItem(text = { Text(label) }, onClick = { sortMode = key; sortMenuOpen = false },
                                                        trailingIcon = if (key == shownSort) { { Icon(Icons.Filled.Check, contentDescription = "Ausgewählt") } } else null)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            message?.let { notice ->
                                item(key = "static:message") { InfoBanner(notice, compact = true, onDismiss = { if (notice == OLD_SCRIPT_PROGRESS) search.cancelOldScript() else message = null }) }
                            }
                            if (visibleBooks.isEmpty()) item(key = "static:empty") {
                                val noBooksYet = if (showSoldBooks) soldBooks.isEmpty() else books.isEmpty()
                                val resetAction = if (!noBooksYet && (statusFilter != BookListQuery.FILTER_ALL || hasSearchInput)) {
                                    "Suche und Filter zurücksetzen" to { search.leave(); statusFilter = BookListQuery.FILTER_ALL; searchInput = "" }
                                } else null
                                if (hasSearchInput) {
                                    resetAction?.let { (label, reset) -> TextButton(onClick = reset) { Text(label) } }
                                } else EmptyState(
                                    title = when {
                                        showSoldBooks && noBooksYet -> "Noch nichts verkauft"
                                        noBooksYet -> "Noch keine Bücher"
                                        else -> "Keine Treffer"
                                    },
                                    text = when {
                                        showSoldBooks && noBooksYet -> "Halte ein Buch in „Meine Bücher“ gedrückt, um es als verkauft zu markieren."
                                        noBooksYet -> "Tippe unten auf „Scannen“ oder gib unten eine ISBN oder einen Titel ein."
                                        else -> "Kein Buch entspricht der Suche oder dem Filter."
                                    },
                                    action = resetAction
                                )
                            } else {
                                // Best confirmed buyer per book (Momox or another), ignoring ignored and unconfirmed unusual offers.
                                fun bestBuyerOf(book: BookEntity): de.buchradar.app.domain.BuyerGroups.Best? {
                                    if (book.isbn.isBlank()) return null
                                    val momox = de.buchradar.app.domain.BookListQuery.offeredCents(book)
                                    val freshLimit = de.buchradar.app.domain.Staleness.limitMillis(BooklookerRefresh.intervalMillis(context))
                                    val bought = buyersByIsbn[book.isbn].orEmpty().filter { it.status == "BUYS" && it.priceCents != null && System.currentTimeMillis() - it.seenAt <= freshLimit }
                                    val marks = marksByIsbn[book.isbn].orEmpty()
                                    val checked = de.buchradar.app.domain.OfferCheck.statuses(
                                        listOf(de.buchradar.app.domain.OfferCheck.Offer("momox", momox)) + bought.map { de.buchradar.app.domain.OfferCheck.Offer(it.source, it.priceCents) },
                                        marks.filter { it.mark == de.buchradar.app.data.OfferMark.IGNORE }.map { it.source }.toSet(),
                                        marks.filter { it.mark == de.buchradar.app.data.OfferMark.CONFIRM }.associate { it.source to it.priceCents })
                                    val momoxFresh = book.lastCheckedAt != null && System.currentTimeMillis() - book.lastCheckedAt <= freshLimit
                                    val candidates = listOfNotNull(momox?.takeIf { momoxFresh }?.let { de.buchradar.app.domain.BuyerGroups.Best("momox", "Momox", it) }) +
                                        bought.filter { checked[it.source] == de.buchradar.app.domain.OfferCheck.Status.OK }
                                            .map { de.buchradar.app.domain.BuyerGroups.Best(it.source, it.buyer ?: de.buchradar.app.network.Buyers.label(it.source), it.priceCents!!) }
                                    return candidates.maxByOrNull { it.cents }
                                }
                                // Sales plan over all active books (not only the visible ones).
                                val plan = built.plan
                                val planLabels = built.labels
                                de.buchradar.app.domain.SalesPlan.current = plan
                                de.buchradar.app.domain.SalesPlan.labels = planLabels
                                @Composable
                                fun card(book: BookEntity, buyerPrice: Pair<String, Int>? = null) {
                                    BookCard(
                                        book = book,
                                        selectionMode = selectionMode,
                                        selected = book.id in selectedIsbns,
                                        isSold = showSoldBooks,
                                        checkQueued = book.isbn.isNotBlank() && book.isbn in pendingSet,
                                        onSelect = {
                                            selectedIsbns = if (book.id in selectedIsbns) selectedIsbns - book.id else selectedIsbns + book.id
                                        },
                                        onLongSelect = { search.leave(); keyboard?.hide(); selectionMode = true; selectedIsbns = selectedIsbns + book.id },
                                        onRestore = { restoreSold(listOf(book.id)) },
                                        onOpen = { search.leave(); detailsBook = book },
                                        onEdit = { search.leave(); editingBook = book },
                                        onDelete = { search.leave(); deletingBook = book },
                                        onMomoxCheck = { runMomoxCheck(listOf(book)) },
                                        onMarkSold = { markSold(listOf(book.id)) },
                                        buyerPrice = buyerPrice,
                                        // The star refers to Momox' own history; it is left out when another confirmed buyer pays more.
                                        best = offersByIsbn[book.isbn]?.let { de.buchradar.app.domain.BestPrice.of(it, de.buchradar.app.domain.BookListQuery.offeredCents(book)) }
                                            ?.takeIf { status -> !status.atBest || bestBuyerOf(book)?.source.let { it == null || it == "momox" } },
                                        elsewhere = if (book.isbn.isBlank()) {
                                            // Without ISBN only marketplace matches by title and author: never certain.
                                            (booklookerByIsbn[de.buchradar.app.network.Booklooker.bookKey(book.id)]?.takeIf { (it.offers ?: 0) > 0 && System.currentTimeMillis() - it.seenAt <= 3 * 86_400_000L }
                                                ?: kleinanzeigenRows.firstOrNull { it.isbn == de.buchradar.app.network.Booklooker.bookKey(book.id) && (it.offers ?: 0) > 0 })
                                                ?.let { de.buchradar.app.domain.Elsewhere.Note(de.buchradar.app.domain.Elsewhere.MAYBE_SELLABLE, null, sure = false) }
                                        } else run {
                                            val now = System.currentTimeMillis()
                                            val momox = de.buchradar.app.domain.BookListQuery.offeredCents(book)
                                            val bought = buyersByIsbn[book.isbn].orEmpty().filter { it.status == "BUYS" && it.priceCents != null }
                                            val marks = marksByIsbn[book.isbn].orEmpty()
                                            val checked = de.buchradar.app.domain.OfferCheck.statuses(
                                                listOf(de.buchradar.app.domain.OfferCheck.Offer("momox", momox)) + bought.map { de.buchradar.app.domain.OfferCheck.Offer(it.source, it.priceCents) },
                                                marks.filter { it.mark == de.buchradar.app.data.OfferMark.IGNORE }.map { it.source }.toSet(),
                                                marks.filter { it.mark == de.buchradar.app.data.OfferMark.CONFIRM }.associate { it.source to it.priceCents })
                                            val planned = plan.assignments[book.id]?.buyer
                                            de.buchradar.app.domain.Elsewhere.note(momox, book.lastCheckedAt,
                                                bought.filter { checked[it.source] == de.buchradar.app.domain.OfferCheck.Status.OK && (planned == null || it.source == planned) }
                                                    .map { de.buchradar.app.domain.Elsewhere.BuyBack(it.buyer ?: de.buchradar.app.network.Buyers.label(it.source), it.priceCents!!, it.seenAt) },
                                                // Marketplace hints are measured against the best confirmed buy-back offer, not only Momox.
                                                run {
                                                    val reference = listOfNotNull(momox, plan.assignments[book.id]?.cents).maxOrNull()
                                                    booklookerByIsbn[book.isbn]?.let { de.buchradar.app.network.Booklooker.clearlyAbove(it.seenAt, it.offers, it.priceCents, reference, now,
                                                        de.buchradar.app.domain.Staleness.limitMillis(BooklookerRefresh.intervalMillis(context))) } == true ||
                                                        de.buchradar.app.network.Kleinanzeigen.clearlyAbove(kleinanzeigenByKey[book.isbn], reference)
                                                },
                                                now)
                                        }
                                    )
                                }
                                if (sortMode == BookListQuery.SORT_BUYER && !showSoldBooks) {
                                    val groups = de.buchradar.app.domain.BuyerGroups.of(visibleBooks, { book ->
                                        plan.assignments[book.id]?.let { a -> de.buchradar.app.domain.BuyerGroups.Best(a.buyer, planLabels[a.buyer] ?: a.buyer, a.cents) }
                                    }) { book ->
                                        (booklookerByIsbn[book.isbn.ifBlank { de.buchradar.app.network.Booklooker.bookKey(book.id) }]?.offers ?: 0) > 0
                                    }
                                    groups.forEach { group ->
                                        item(key = "group:${group.key}") { BuyerGroupHeader(group.label, group.items.size, group.sumCents,
                                            if (group.key.startsWith("__")) null else plan.totals.firstOrNull { it.buyer == group.key }?.minCents,
                                            shippingCents = plan.totals.firstOrNull { it.buyer == group.key }?.shippingCents ?: 0,
                                            source = group.key.takeIf { !it.startsWith("__") }, isbns = group.items.mapNotNull { it.isbn.takeIf(String::isNotBlank) })
                                            // While selecting: one box per buyer section (all / some / none of its titles).
                                            if (selectionMode) {
                                                val ids = group.items.map { it.id }.toSet()
                                                val chosen = ids.count { it in selectedIsbns }
                                                val state = when (chosen) { 0 -> androidx.compose.ui.state.ToggleableState.Off; ids.size -> androidx.compose.ui.state.ToggleableState.On
                                                    else -> androidx.compose.ui.state.ToggleableState.Indeterminate }
                                                val toggle = { selectedIsbns = if (chosen == ids.size) selectedIsbns - ids else selectedIsbns + ids }
                                                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).triStateToggleable(state = state, role = Role.Checkbox, onClick = toggle),
                                                    verticalAlignment = Alignment.CenterVertically) {
                                                    TriStateCheckbox(state = state, onClick = null)
                                                    Text("Alle (${ids.size}) auswählen", Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodyLarge)
                                                }
                                            }
                                        }
                                        items(group.items, key = { "book:${it.id}" }) { book ->
                                            card(book, plan.assignments[book.id]?.takeIf { it.buyer != "momox" }?.let { (planLabels[it.buyer] ?: it.buyer) to it.cents })
                                        }
                                    }
                                } else items(visibleBooks, key = { "book:${it.id}" }) { book -> card(book) }
                            }
                        }
                        Column(Modifier.fillMaxWidth().heightIn(max = searchHeight).verticalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (!selectionMode) {
                                // 48 dp instead of the 56 dp OutlinedTextField: same look, less vertical padding.
                                val searchInteraction = remember { MutableInteractionSource() }
                                val searchColors = OutlinedTextFieldDefaults.colors()
                                BasicTextField(
                                    value = searchInput,
                                    onValueChange = { if (singleSearchBusy || it.isEmpty()) search.leave(); searchInput = it },
                                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = if (shelfBusy) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f) else MaterialTheme.colorScheme.onSurface),
                                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                    interactionSource = searchInteraction,
                                    // Enter on a hardware keyboard searches instead of adding a line break;
                                    // the field stays multi-line to show recognised text.
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).onFocusChanged { searchFocused = it.isFocused }.onPreviewKeyEvent { event ->
                                        if (event.key == Key.Enter || event.key == Key.NumPadEnter) {
                                            if (event.type == KeyEventType.KeyUp) submitField()
                                            true
                                        } else false
                                    },
                                    enabled = !shelfBusy,
                                    maxLines = 3,
                                    keyboardOptions = searchKeyboardOptions,
                                    keyboardActions = searchKeyboardActions
                                ) { innerTextField ->
                                    OutlinedTextFieldDefaults.DecorationBox(
                                        value = searchInput,
                                        innerTextField = innerTextField,
                                        enabled = !shelfBusy,
                                        singleLine = false,
                                        visualTransformation = VisualTransformation.None,
                                        interactionSource = searchInteraction,
                                        placeholder = { Text(if (showSoldBooks) "Verkaufte durchsuchen" else "ISBN oder Titel", maxLines = 1) },
                                        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                                        trailingIcon = if (searchInput.isNotEmpty()) {
                                            { IconButton(onClick = { search.leave(); searchInput = ""; message = null }) { Icon(Icons.Filled.Clear, contentDescription = "Eingabe löschen") } }
                                        } else null,
                                        colors = searchColors,
                                        contentPadding = OutlinedTextFieldDefaults.contentPadding(top = 12.dp, bottom = 12.dp),
                                        container = {
                                            OutlinedTextFieldDefaults.Container(enabled = !shelfBusy, isError = false, interactionSource = searchInteraction,
                                                colors = searchColors, shape = RoundedCornerShape(24.dp))
                                        }
                                    )
                                }
                            }
                            if (hasSearchInput && !showSoldBooks && !selectionMode) {
                                val catalogSearch = inputAction is BookInput.SearchTitle
                                val oneRow = LocalDensity.current.fontScale < 1.15f && wideActions
                                val primary: @Composable (Modifier) -> Unit = { mod ->
                                    Button(
                                        onClick = { submitInput(inputAction) },
                                        enabled = !isSearching && searchInput.isNotBlank(),
                                        modifier = mod.heightIn(min = ImportantButtonHeight),
                                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
                                    ) {
                                        Icon(if (catalogSearch) Icons.Filled.Search else Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(20.dp))
                                        Text(when { isSearching -> "Suche …"; catalogSearch -> "Im Katalog suchen"; else -> "ISBN hinzufügen" },
                                            modifier = Modifier.padding(start = 8.dp))
                                    }
                                }
                                val camera: @Composable () -> Unit = {
                                    OutlinedButton(onClick = { openScanner(ScannerMode.AUTOMATIC) }, enabled = !isSearching,
                                        modifier = Modifier.heightIn(min = ImportantButtonHeight), contentPadding = PaddingValues(horizontal = 14.dp)) {
                                        Icon(painterResource(R.drawable.ic_camera), contentDescription = "Kamera öffnen")
                                    }
                                }
                                val manual: @Composable (Modifier) -> Unit = { mod ->
                                    OutlinedButton(onClick = { manualEntry = BookEntity("", searchInput) }, enabled = !isSearching,
                                        modifier = mod.semantics { contentDescription = "Buch von Hand eintragen" }.heightIn(min = ImportantButtonHeight),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
                                        Icon(Icons.Filled.Edit, contentDescription = null, modifier = Modifier.size(20.dp))
                                        Text("Von Hand", modifier = Modifier.padding(start = 6.dp))
                                    }
                                }
                                if (catalogSearch && !oneRow) primary(Modifier.fillMaxWidth())
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (!catalogSearch || oneRow) primary(Modifier.weight(1f))
                                    if (catalogSearch) manual(if (oneRow) Modifier else Modifier.weight(1f))
                                    camera()
                                }
                            }
                        }

                    }
                }

                // The dialog's counts are Momox only; the other sources get their own line so "0" never looks like "nothing to do".
                var otherDue by remember { mutableStateOf<Int?>(null) }
                LaunchedEffect(momoxCheckDialogOpen) { otherDue = if (momoxCheckDialogOpen) catchingOperation { otherSourcesDue() }.getOrNull() else null }
                if (momoxCheckDialogOpen) AlertDialog(
                    onDismissRequest = { momoxCheckDialogOpen = false },
                    title = { Text("Momox-Preise prüfen") },
                    text = { Column {
                        Text("Welche Bücher sollen nacheinander geprüft werden?")
                        listOf(
                            Triple("new", "Nur neue / ungeprüfte", eligible.count { it.lastCheckedAt == null }),
                            Triple("stale", "Fällige und fehlgeschlagene", eligible.count { SaleList.needsRecheck(it, checkTime) }),
                            Triple("all", "Alle Bücher", eligible.size)
                        ).forEach { (key, label, count) ->
                            Row(Modifier.fillMaxWidth().selectable(selected = momoxCheckMode == key, role = Role.RadioButton, onClick = { momoxCheckMode = key }).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                                RadioButton(selected = momoxCheckMode == key, onClick = null)
                                Text("$label ($count)", modifier = Modifier.padding(start = 6.dp))
                            }
                        }
                        otherDue?.let { n ->
                            Text(if (n == 0) "Die weiteren Quellen sind aktuell." else "Weitere Quellen: " + (if (n == 1) "1 Buch ist" else "$n Bücher sind") +
                                " fällig. Sie werden bei der Prüfung mit abgefragt.", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium)
                        }
                    } },
                    confirmButton = { FilledTonalButton(modifier = Modifier.heightIn(min = ImportantButtonHeight), onClick = {
                        val now = System.currentTimeMillis()
                        val snapshot = when (momoxCheckMode) {
                            "new" -> eligible.filter { it.lastCheckedAt == null }
                            "stale" -> eligible.filter { SaleList.needsRecheck(it, now) }
                            else -> eligible
                        }
                        momoxCheckDialogOpen = false
                        runMomoxCheck(snapshot)
                    }) { Text("Prüfung starten") } },
                    dismissButton = { TextButton(onClick = { momoxCheckDialogOpen = false }) { Text("Abbrechen") } }
                )

                deletingSelection?.let { ids ->
                    AlertDialog(onDismissRequest = { deletingSelection = null },
                        title = { Text(if (ids.size == 1) "1 Buch entfernen?" else "${ids.size} Bücher entfernen?") },
                        text = { Text("Die Bücher verschwinden aus der Liste. Direkt danach lässt sich das rückgängig machen.") },
                        confirmButton = { TextButton(onClick = { deletingSelection = null; exitSelection(); deleteBooks(ids) }) { Text("Entfernen", color = colorScheme.error) } },
                        dismissButton = { TextButton(onClick = { deletingSelection = null }) { Text("Abbrechen") } })
                }
                deletingBook?.let { book ->
                    AlertDialog(
                        onDismissRequest = { deletingBook = null },
                        title = { Text("Buch entfernen?") },
                        text = { Text("„${book.title ?: "Unbekannter Titel"}“ wird aus deiner Liste gelöscht. Direkt danach kannst du das noch rückgängig machen.") },
                        confirmButton = { TextButton(onClick = { deletingBook = null; deleteBook(book) }) { Text("Entfernen", color = colorScheme.error) } },
                        dismissButton = { TextButton(onClick = { deletingBook = null }) { Text("Abbrechen") } }
                    )
                }

                if (discardShelfConfirm) AlertDialog(onDismissRequest = { discardShelfConfirm = false },
                    title = { Text("Offene Regal-Funde verwerfen?") },
                    text = { Text("Die gespeicherten offenen und zurückgestellten Regal-Funde werden entfernt. Bereits gespeicherte Bücher bleiben erhalten.") },
                    confirmButton = { TextButton(onClick = { session.shelfReview.discardAll(); discardShelfConfirm = false }) { Text("Verwerfen", color = colorScheme.error) } },
                    dismissButton = { TextButton(onClick = { discardShelfConfirm = false }) { Text("Abbrechen") } })

                manualEntry?.let { draft -> EditBookDialog(draft, title = "Buch von Hand eintragen", onDismiss = { manualEntry = null }) { isbnText, title, author ->
                    val isbn = BookIdentity.canonicalIsbn(isbnText)
                    if (isbnText.isNotBlank() && isbn == null) "Bitte ISBN korrigieren oder leer lassen."
                    else if (title.isBlank()) "Bitte einen Titel eingeben."
                    else {
                        val newBook = BookEntity(isbn.orEmpty(), title.trim(), author.trim().takeIf(String::isNotBlank))
                        val result = catchingOperation { dao.insert(newBook) }
                        when {
                            result.isFailure -> "Speichern fehlgeschlagen."
                            result.getOrNull() == -1L -> "Diese ISBN ist bereits gespeichert."
                            else -> {
                                searchInput = ""; statusFilter = BookListQuery.FILTER_ALL; sortMode = BookListQuery.SORT_RECENT
                                message = "Buch gespeichert."; search.scrollToBookId.value = newBook.id; null
                            }
                        }
                    }
                } }
                editingBook?.let { book ->
                    EditBookDialog(
                        book = book,
                        onDismiss = { editingBook = null },
                        onSave = { isbnText, titleText, authorText ->
                            val parsed = BookInputFormat.parseIsbn(isbnText)
                            if (parsed == null && isbnText.isNotBlank()) return@EditBookDialog "Bitte eine gültige ISBN eingeben oder das Feld leer lassen."
                            if (titleText.isBlank() && parsed == null) return@EditBookDialog "Bitte einen Titel eingeben."
                            val newIsbn = parsed?.toCompactString().orEmpty()
                            val changed = dao.updateBook(
                                id = book.id,
                                newIsbn = newIsbn,
                                title = titleText.trim().takeIf(String::isNotEmpty),
                                author = authorText.trim().takeIf(String::isNotEmpty)
                            )
                            when (changed) {
                                1 -> { message = "Eintrag aktualisiert."; null }
                                ISBN_TAKEN -> "Diese ISBN ist bereits einem anderen Eintrag zugeordnet."
                                else -> "Der Eintrag konnte nicht aktualisiert werden."
                            }
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun ListPane(padding: PaddingValues, content: @Composable ColumnScope.(Dp, Boolean) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()) {
        val availableHeight = maxHeight
        val wideActions = maxWidth >= 360.dp
        Column(Modifier.fillMaxSize()) { content(availableHeight, wideActions) }
    }
}

private const val LIST_HEADER_KEY = "static:list-header"

@androidx.compose.runtime.Composable
private fun EmptyState(title: String, text: String, action: Pair<String, () -> Unit>?) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(Modifier.size(88.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape), contentAlignment = Alignment.Center) {
            Icon(painterResource(R.drawable.ic_books), contentDescription = null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(44.dp))
        }
        Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Text(text, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
        action?.let { (label, onClick) -> OutlinedButton(modifier = Modifier.heightIn(min = ActionButtonHeight), onClick = onClick) { Text(label) } }
    }
}
