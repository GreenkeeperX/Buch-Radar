@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package de.buchradar.app

import de.buchradar.app.ui.ActionButtonHeight
import de.buchradar.app.ui.ImportantButtonHeight
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.clickable
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.buchradar.app.data.BookEntity
import de.buchradar.app.data.BuchRadarDatabase
import de.buchradar.app.domain.BookInputFormat
import de.buchradar.app.domain.catchingOperation
import de.buchradar.app.network.BookCatalog
import de.buchradar.app.network.CatalogAccess
import de.buchradar.app.ui.CoverImage
import de.buchradar.app.ui.InfoBanner
import de.buchradar.app.ui.LocalStatusColors
import de.buchradar.app.ui.MomoxStatusPill
import de.buchradar.app.ui.SectionTitle
import de.buchradar.app.ui.formatEuro
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookDetailsScreen(
    original: BookEntity,
    onClose: () -> Unit,
    onEdit: (BookEntity) -> Unit = {},
    onMarkSold: (BookEntity) -> Unit = {},
    onRestore: (BookEntity) -> Unit = {},
    onDelete: (BookEntity) -> Unit = {}
) {
    val context = LocalContext.current
    val dao = remember { BuchRadarDatabase.get(context).bookDao() }
    val stored by dao.observeById(original.id).collectAsState(initial = original)
    val book = stored ?: original
    val history by dao.observeHistory(book.isbn).collectAsState(initial = emptyList())
    val pending by dao.observePendingIsbns().collectAsState(initial = emptyList())
    val queued = book.isbn.isNotBlank() && book.isbn in pending
    val ebay = remember { de.buchradar.app.network.EbayPriceSource.forApp(context) }
    val detailPrefs = remember { context.getSharedPreferences("buchradar_settings", android.content.Context.MODE_PRIVATE) }
    var offersOpen by remember { mutableStateOf(detailPrefs.getBoolean("offers_open", false)) }
    val offer = de.buchradar.app.domain.BookListQuery.offeredCents(book)
    // null until Room has answered, so a slow first emission never looks like "no stored eBay price".
    val ebayRows by dao.observeLatest(de.buchradar.app.data.CheckHistory.SOURCE_EBAY).collectAsState(initial = null)
    val ebayRow = ebayRows?.firstOrNull { book.isbn.isNotBlank() && it.isbn == book.isbn }
    val ebayWorth = ebay.enabled && BooklookerRefresh.marketOn(context, de.buchradar.app.data.CheckHistory.SOURCE_EBAY) && book.soldAt == null && de.buchradar.app.network.EbayPriceHint.worthAsking(book.isbn.isNotBlank(), offer)
    // Derived from the observed row, so a confirmed unchanged result shows its new date at once.
    val ebayHint = ebayRow?.takeIf { ebayWorth }?.let { row ->
        de.buchradar.app.network.EbayPriceHint.hint(row.priceCents?.let { de.buchradar.app.network.EbayPriceHint.Summary(row.offers ?: 0, it, it, it,
            byTitle = row.detail == de.buchradar.app.network.EbayPriceSource.DETAIL_BY_TITLE) }, offer, row.seenAt)
    }
    LaunchedEffect(book.isbn, ebayWorth, ebayRows != null, ebayRow == null) {
        // The regular check stores eBay like the other marketplaces; a book it has not reached yet asks live once
        // and stores the answer in the history.
        if (!ebayWorth || ebayRows == null || ebayRow != null) return@LaunchedEffect
        if (System.currentTimeMillis() < de.buchradar.app.network.SourceGuard.pausedUntil(context, de.buchradar.app.data.CheckHistory.SOURCE_EBAY)) return@LaunchedEffect
        // Skipped while the regular check is at this book; its answer arrives through the observed row.
        de.buchradar.app.domain.catchingOperation {
            de.buchradar.app.network.EbayPriceSource.alone(book.isbn) {
                dao.insertHistory(BooklookerRefresh.ebayRow(book.isbn, ebay.summary(book.isbn, book.title, book.author)))
            }
        }
    }
    val booklookerOn = BooklookerRefresh.marketOn(context, de.buchradar.app.data.CheckHistory.SOURCE_BOOKLOOKER)
    val booklookerRows by dao.observeLatest(de.buchradar.app.data.CheckHistory.SOURCE_BOOKLOOKER).collectAsState(initial = emptyList())
    val booklookerRow = booklookerRows.firstOrNull { booklookerOn && book.isbn.isNotBlank() && it.isbn == book.isbn && it.status != "INVALID" }
    val similarRow = booklookerRows.firstOrNull { booklookerOn && book.isbn.isBlank() && it.isbn == de.buchradar.app.network.Booklooker.bookKey(book.id) }
    val bookbotRows by dao.observeLatest("bookbot").collectAsState(initial = emptyList())
    val buonoRows by dao.observeLatest("buono").collectAsState(initial = emptyList())
    val kleinanzeigenRows by dao.observeLatest(de.buchradar.app.data.CheckHistory.SOURCE_KLEINANZEIGEN).collectAsState(initial = emptyList())
    val offerMarks by dao.observeOfferMarks().collectAsState(initial = emptyList())
    val allBuyerHistory by dao.observeOtherHistory(book.isbn).collectAsState(initial = emptyList())
    val allBuyerRows by dao.observeLatestBuyers().collectAsState(initial = emptyList())
    // Hidden buyers ("Ankäufer anzeigen") are left out of offers, totals and the chart.
    val buyerHistory = allBuyerHistory.filter { BooklookerRefresh.shown(context, it.source) }
    val buyerRows = allBuyerRows.filter { BooklookerRefresh.shown(context, it.source) }
    val bookBuyerRows = buyerRows.filter { book.isbn.isNotBlank() && it.isbn == book.isbn }.let { rows ->
        val keep = de.buchradar.app.domain.BuyerMerge.keep(rows.map { de.buchradar.app.domain.BuyerMerge.Row(it.source, it.seenAt, it.source.startsWith("wzm-")) }, System.currentTimeMillis())
        rows.filter { it.source in keep }
    }
        .sortedWith(compareByDescending<de.buchradar.app.data.CheckHistory> { it.priceCents ?: -1 }.thenBy { it.source })
    var booklookerSimilar by remember(book.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(book.id, book.title, book.author) {
        booklookerSimilar = if (book.isbn.isBlank() && book.soldAt == null && BooklookerRefresh.marketOn(context, de.buchradar.app.data.CheckHistory.SOURCE_BOOKLOOKER))
            de.buchradar.app.domain.catchingOperation { de.buchradar.app.network.BooklookerSimilar.line(context, book) }.getOrNull() else null
    }
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(false) }
    var showAllHistory by remember(book.id) { mutableStateOf(false) }
    var linkTarget by remember { mutableStateOf<de.buchradar.app.domain.ExternalLinks.Link?>(null) }
    // Shown sources of chart and history; only a view, the best offer above never depends on it.
    var hiddenSources by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(setOf<String>()) }
    var message by remember { mutableStateOf<String?>(null) }
    val scheme = MaterialTheme.colorScheme
    val status = LocalStatusColors.current
    BackHandler(onBack = onClose)
    linkTarget?.let { ExternalLinkDialog(it, book.isbn.ifBlank { null }) { linkTarget = null } }
    Box(Modifier.fillMaxSize().background(scheme.surface)) {
        Scaffold(modifier = Modifier.fillMaxSize().safeDrawingPadding(), topBar = {
            TopAppBar(title = { Text("Buchdetails") }, navigationIcon = {
                IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Zurück") }
            }, actions = {
                // Same actions as the card menu in the list.
                var menuOpen by remember { mutableStateOf(false) }
                Box {
                    IconButton(onClick = { menuOpen = true }) { Icon(Icons.Filled.MoreVert, contentDescription = "Weitere Aktionen") }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        if (book.soldAt == null) DropdownMenuItem(text = { Text("Als verkauft markieren") }, leadingIcon = { Icon(painterResource(R.drawable.ic_sold), null) },
                            onClick = { menuOpen = false; onMarkSold(book) })
                        else DropdownMenuItem(text = { Text("Zurück in Meine Bücher") }, leadingIcon = { Icon(painterResource(R.drawable.ic_books), null) },
                            onClick = { menuOpen = false; onRestore(book) })
                        DropdownMenuItem(text = { Text("Bearbeiten") }, leadingIcon = { Icon(Icons.Filled.Edit, null) }, onClick = { menuOpen = false; onEdit(book) })
                        HorizontalDivider()
                        DropdownMenuItem(text = { Text("Entfernen", color = scheme.error) }, leadingIcon = { Icon(Icons.Filled.Delete, null, tint = scheme.error) },
                            onClick = { menuOpen = false; onDelete(book) })
                    }
                }
            })
        }) { padding ->
            LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        CoverImage(book.coverUrl, book.title, 108.dp, 160.dp)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(book.title ?: "Unbekannter Titel", style = MaterialTheme.typography.headlineSmall)
                            book.author?.let { Text(it, style = MaterialTheme.typography.titleMedium, color = scheme.onSurfaceVariant) }
                            book.publicationYear?.let { Text("Erscheinungsjahr $it", style = MaterialTheme.typography.bodyMedium) }
                            MomoxStatusPill(book)
                            book.lastCheckedAt?.let { Text("Stand ${formatDateTime(it)}", style = MaterialTheme.typography.labelLarge, color = scheme.onSurfaceVariant) }
                        }
                    }
                }
                if (book.isbn.isNotBlank()) item {
                    Text(BookInputFormat.screenIsbn(book.isbn), modifier = Modifier.fillMaxWidth(),
                        style = MaterialTheme.typography.bodyLarge, softWrap = false, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (book.isbn.isNotBlank() && book.momoxStatus == "UNKNOWN" && book.lastCheckedAt != null && book.lastAttemptStatus != "ERROR") item {
                    InfoBanner("Momox kann diese ISBN keinem Artikel zuordnen. Prüfe, ob ISBN und Ausgabe stimmen; sonst kauft Momox dieses Buch nicht an.")
                }
                // Buyers: summary of the best confirmed price, then one line per buyer sorted by amount (traffic-light colours).
                if (book.isbn.isNotBlank() && book.soldAt == null) {
                    val momoxOffer = BuyerOffer("Momox", book.currentPriceCents?.takeIf { book.momoxStatus == "AVAILABLE" && it > 0 }, book.lastCheckedAt, null, source = "momox")
                    val marks = offerMarks.filter { it.isbn == book.isbn }
                    val statuses = de.buchradar.app.domain.OfferCheck.statuses(
                        listOf(de.buchradar.app.domain.OfferCheck.Offer("momox", momoxOffer.cents)) +
                            bookBuyerRows.map { de.buchradar.app.domain.OfferCheck.Offer(it.source, it.priceCents.takeIf { _ -> it.status == "BUYS" }) },
                        marks.filter { it.mark == de.buchradar.app.data.OfferMark.IGNORE }.map { it.source }.toSet(),
                        marks.filter { it.mark == de.buchradar.app.data.OfferMark.CONFIRM }.associate { it.source to it.priceCents })
                    val others = bookBuyerRows.map { row ->
                        BuyerOffer((row.buyer ?: de.buchradar.app.network.Buyers.label(row.source)) + if (row.source.startsWith("wzm-")) " (über Werzahltmehr)" else "",
                            row.priceCents.takeIf { row.status == "BUYS" },
                            row.seenAt, BooklookerRefresh.minCents(context, row.source), unknown = row.status == "UNKNOWN",
                            source = row.source, check = statuses[row.source] ?: de.buchradar.app.domain.OfferCheck.Status.OK,
                            totalCents = buyerRows.filter { it.source == row.source && it.status == "BUYS" }.sumOf { it.priceCents ?: 0 })
                    }
                    // Switched-on buyers without any answer yet stay visible (grey) instead of missing silently.
                    val asked = bookBuyerRows.map { it.source.removePrefix("wzm-") }.toSet()
                    val notYet = if (book.isbn.isBlank()) emptyList() else listOf(de.buchradar.app.network.RebuyBuyer, de.buchradar.app.network.StudibuchBuyer,
                        de.buchradar.app.network.BuchlandoBuyer, de.buchradar.app.network.BuchmaxeBuyer)
                        .filter { BooklookerRefresh.enabled(context, it) && BooklookerRefresh.fetches(context, it) && it.id !in asked }
                        .map { BuyerOffer(it.label, null, null, null, source = it.id) }
                    val interval = BooklookerRefresh.intervalMillis(context)
                    val offers = (listOf(momoxOffer.copy(check = statuses["momox"] ?: de.buchradar.app.domain.OfferCheck.Status.OK)) + others + notYet)
                        .map { it.copy(stale = it.at != null && de.buchradar.app.domain.Staleness.stale(it.at, System.currentTimeMillis(), interval)) }.sortedWith(
                        compareByDescending<BuyerOffer> { it.cents ?: -1 }.thenBy { it.unknown }.thenBy { it.at == null })
                    val bestCents = offers.filter { it.check == de.buchradar.app.domain.OfferCheck.Status.OK && !it.stale }.mapNotNull { it.cents }.filter { it > 0 }.maxOrNull()
                    fun linkOf(source: String, name: String) = de.buchradar.app.domain.ExternalLinks.forSource(source, name.substringBefore(" (über"), book.isbn.ifBlank { null }, book.title, book.author)
                    item { SectionStart("Ankäufer") }
                    item { OfferSummary(offers) { best -> linkOf(best.source, best.name)?.let { linkTarget = it } } }
                    // Where the sales plan puts this book, with the reason when that is not its single best offer.
                    de.buchradar.app.domain.SalesPlan.current?.let { plan ->
                        val planned = plan.assignments[book.id]
                        val single = offers.filter { (it.cents ?: 0) > 0 && it.check == de.buchradar.app.domain.OfferCheck.Status.OK && !it.stale }.maxByOrNull { it.cents!! }
                        if (planned != null) item {
                            // The planned buyer's name works like a link (same confirmation as the rows).
                            val name = de.buchradar.app.domain.SalesPlan.labels[planned.buyer] ?: planned.buyer
                            val link = linkOf(planned.buyer, name)
                            val tail = if (single != null && single.source != planned.buyer) " – ${single.name} zahlt mehr, erreicht aber den Mindestwert nicht." else "."
                            Text(androidx.compose.ui.text.buildAnnotatedString {
                                append("Im Verkaufsplan: bei ")
                                if (link != null) withLink(androidx.compose.ui.text.LinkAnnotation.Clickable("plan") { linkTarget = link }) {
                                    withStyle(androidx.compose.ui.text.SpanStyle(color = MaterialTheme.colorScheme.primary, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)) { append(name) }
                                } else append(name)
                                append(tail)
                            }, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    // The full list folds away; one setting for all books, closed by default, so marketplaces move up.
                    item {
                        val buying = offers.count { (it.cents ?: 0) > 0 }
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .clickable(onClickLabel = if (offersOpen) "Ankäufer zuklappen" else "Ankäufer aufklappen") {
                                offersOpen = !offersOpen; detailPrefs.edit().putBoolean("offers_open", offersOpen).apply()
                            }.semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
                            // Arrow first (24 dp), "Alle Ankäufer:" bold, counts in the rating colours in normal weight.
                            val good = de.buchradar.app.ui.LocalStatusColors.current.success
                            Icon(Icons.Filled.ArrowDropDown, contentDescription = null, tint = scheme.onSurfaceVariant,
                                modifier = Modifier.size(24.dp).graphicsLayer { rotationZ = if (offersOpen) 180f else 0f })
                            Text(androidx.compose.ui.text.buildAnnotatedString {
                                withStyle(androidx.compose.ui.text.SpanStyle(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)) { append("Alle Ankäufer:") }
                                append(" ")
                                withStyle(androidx.compose.ui.text.SpanStyle(color = good)) { append("$buying") }
                                append(" kaufen, ")
                                withStyle(androidx.compose.ui.text.SpanStyle(color = scheme.onSurfaceVariant)) { append("${offers.size - buying}") }
                                append(" kaufen nicht")
                            }, Modifier.weight(1f).padding(start = 4.dp), style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                    if (offersOpen) items(offers, key = { "offer_" + it.name }) { offer ->
                        BuyerOfferRow(offer, bestCents, onOpen = de.buchradar.app.domain.ExternalLinks.forSource(offer.source, offer.name.substringBefore(" (über"), book.isbn.ifBlank { null }, book.title, book.author)
                            ?.let { link -> { linkTarget = link } }, onMark = { mark ->
                            scope.launch {
                                if (mark == null) dao.clearOfferMark(book.isbn, offer.source)
                                else dao.setOfferMark(de.buchradar.app.data.OfferMark(book.isbn, offer.source, mark, offer.cents))
                            }
                        })
                    }
                }
                // Marketplaces: asking prices of other sellers, never a confirmed sale.
                val booklookerLine = booklookerRow?.let { row ->
                    de.buchradar.app.network.Booklooker.detail(de.buchradar.app.network.Booklooker.Overview(row.offers ?: 0, row.offers ?: 0, row.priceCents)) +
                        " Stand " + java.text.SimpleDateFormat("dd.MM.", java.util.Locale.GERMANY).format(java.util.Date(row.seenAt))
                } ?: similarRow?.let { row ->
                    if ((row.offers ?: 0) > 0 && row.priceCents != null) de.buchradar.app.network.Booklooker.similarDetail(row.offers ?: 0, row.priceCents) +
                        " Stand " + java.text.SimpleDateFormat("dd.MM.", java.util.Locale.GERMANY).format(java.util.Date(row.seenAt))
                    else "Bei booklooker derzeit keine Angebote mit gleichem Titel und Autor."
                } ?: booklookerSimilar
                val kleinanzeigenLine = kleinanzeigenRows.firstOrNull { it.isbn == book.isbn.ifBlank { de.buchradar.app.network.Booklooker.bookKey(book.id) } }?.let { row ->
                    de.buchradar.app.network.Kleinanzeigen.Summary.decode(row.detail)?.let(de.buchradar.app.network.Kleinanzeigen::detail)
                        ?: "Bei Kleinanzeigen derzeit keine passenden Anzeigen."
                }
                val buonoLine = buonoRows.firstOrNull { it.isbn == book.isbn && book.isbn.isNotBlank() }?.let { de.buchradar.app.network.Buono.detail(it.detail) }
                val marketLines = listOfNotNull(booklookerLine?.let { "booklooker" to it }, kleinanzeigenLine?.let { "kleinanzeigen" to it },
                    buonoLine?.let { "buono" to it }, ebayHint?.let { "ebay" to it })
                // Marketplaces and estimates: asking prices, the Bookbot estimate and the Bonavendi comparison at the end.
                val bookbotLine = bookbotRows.firstOrNull { it.isbn == book.isbn && book.isbn.isNotBlank() }?.let { de.buchradar.app.network.Bookbot.detail(it.detail) }
                val withBonavendi = book.isbn.isNotBlank()
                if (book.soldAt == null && (marketLines.isNotEmpty() || bookbotLine != null || withBonavendi)) {
                    item { SectionStart(if (book.isbn.isBlank()) "Marktplätze (ähnliche Angebote)" else "Marktplätze und Schätzungen") }
                    items(marketLines) { (source, line) ->
                        val name = when (source) { "booklooker" -> "booklooker"; "kleinanzeigen" -> "Kleinanzeigen"; "buono" -> "BUONO"; else -> "eBay" }
                        val link = de.buchradar.app.domain.ExternalLinks.forSource(source, name, book.isbn.ifBlank { null }, book.title, book.author)
                        MarketplaceLine(line, name, link?.let { l -> { linkTarget = l } }, source)
                    }
                    bookbotLine?.let { line -> item {
                        MarketplaceLine(line, "Bookbot", de.buchradar.app.domain.ExternalLinks.forSource("bookbot", "Bookbot", book.isbn, book.title, book.author)
                            ?.let { l -> { linkTarget = l } }, "bookbot")
                    } }
                    // Bonavendi cannot be read by the app; a compact text link opens its public comparison.
                    if (withBonavendi) item {
                        Text("Bei Bonavendi vergleichen", Modifier.clip(RoundedCornerShape(8.dp))
                            .clickable(role = androidx.compose.ui.semantics.Role.Button, onClickLabel = "öffnet Browser") {
                                linkTarget = de.buchradar.app.domain.ExternalLinks.forSource("bonavendi", "Bonavendi", book.isbn, book.title, book.author)
                            }.minimumInteractiveComponentSize(), style = MaterialTheme.typography.labelLarge, color = scheme.primary)
                    }
                }
                if (book.lastAttemptStatus == "ERROR") item {
                    InfoBanner("Letzte Prüfung fehlgeschlagen" + (book.lastError?.let { ": $it" } ?: "") + ". Das ältere Ergebnis bleibt erhalten.")
                }
                item {
                    // From 130 % font the two actions stack at full width; side by side their labels broke inside words.
                    val stacked = LocalConfiguration.current.fontScale >= 1.3f
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp), maxItemsInEachRow = if (stacked) 1 else 2) {
                        if (book.soldAt == null) FilledTonalButton(
                            enabled = book.isbn.isNotBlank() && !queued,
                            onClick = { scope.launch {
                                message = if (catchingOperation { MomoxCheckCoordinator.enqueue(context, listOf(book)) }.isSuccess) "Prüfung eingereiht. Das Ergebnis erscheint hier." else "Prüfung konnte nicht gestartet werden."
                            } },
                            modifier = Modifier.weight(1f).heightIn(min = ImportantButtonHeight)
                        ) {
                            Icon(Icons.Filled.Refresh, null, Modifier.padding(end = 6.dp))
                            Text(if (queued) "Wird geprüft …" else "Momox prüfen")
                        }
                        OutlinedButton(enabled = !loading && book.isbn.isNotBlank(), modifier = Modifier.weight(1f).heightIn(min = ActionButtonHeight), onClick = { scope.launch {
                            loading = true
                            val result = catchingOperation {
                                val report = CatalogAccess.report { BookCatalog.findByIsbn(book.isbn) }
                                val metadata = report.value
                                if (metadata != null && metadata.conflictingFields.isEmpty()) dao.fillMissingMetadata(book.id, book.isbn, metadata.title, metadata.author, metadata.publicationYear, metadata.coverUrl, metadata.sources.joinToString())
                                report
                            }
                            loading = false
                            message = result.fold({ report ->
                                val text = when {
                                    report.value == null -> "Keine weiteren Buchdaten gefunden."
                                    report.value.conflictingFields.isNotEmpty() -> "Die Kataloge widersprechen sich. Keine Angaben verändert; bitte das Buch manuell bearbeiten."
                                    else -> "Fehlende Buchdaten ergänzt."
                                }
                                (listOf(text) + report.warnings).joinToString("\n")
                            }, { "Katalog nicht erreichbar. Bitte erneut versuchen." })
                        } }) {
                            Icon(Icons.Filled.Search, null, Modifier.padding(end = 6.dp))
                            Text(if (loading) "Suche …" else "Daten ergänzen")
                        }
                    }
                }
                message?.let { item { InfoBanner(it, onDismiss = { message = null }) } }
                item { SectionStart("Preisverlauf") }
                // Best offer so far and when it was last reached, from the stored checks.
                de.buchradar.app.domain.BestPrice.of(history, de.buchradar.app.domain.BookListQuery.offeredCents(book))?.let { best ->
                    item { BestPriceMark(best, long = true) }
                }
                val series = priceSeries(history, buyerHistory)
                if (history.isNotEmpty() || buyerHistory.isNotEmpty()) item { PriceChart(series, hiddenSources) { hiddenSources = it } }
                val sourceNames = series.associate { it.id to it.label }
                if (history.isEmpty() && buyerHistory.isEmpty()) item { Text("Noch kein gespeicherter Verlauf. Neue Prüfungen erscheinen hier.", color = scheme.onSurfaceVariant) }
                // Equal results in a row are one line; only the latest few unless the whole history is opened.
                val groups = de.buchradar.app.domain.HistoryGroups.of(
                    (history + buyerHistory.filter { it.status in setOf("BUYS", "NOT_BUYING", "OFFERS", "NO_OFFERS") })
                        .filter { it.source !in hiddenSources }
                        .map { de.buchradar.app.domain.HistoryGroups.Span(
                            // eBay offers of similar editions (title search) stay apart from exact-ISBN offers.
                            ebayStatus(it), it.priceCents.takeIf { _ -> ebayStatus(it) != "FEW_OFFERS" }, it.checkedAt, it.seenAt, it.error, it.source) })
                // A header right below the chart opens and closes the list; it stays on top while open.
                if (groups.isNotEmpty()) item {
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .clickable(onClickLabel = if (showAllHistory) "Verlauf schließen" else "Verlauf öffnen") { showAllHistory = !showAllHistory }
                        .semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
                        Text("Verlauf · " + if (groups.size == 1) "1 Änderung" else "${groups.size} Änderungen",
                            Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        Text(if (showAllHistory) "▴" else "▾", style = MaterialTheme.typography.titleMedium, color = scheme.onSurfaceVariant)
                    }
                }
                val shown = if (showAllHistory) groups else emptyList()
                items(shown, key = { "h_${it.source}_${it.lastAt}_${it.status}" }) { group ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            val dayOf = { at: Long -> java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.GERMANY).format(java.util.Date(at)) }
                            val span = if (group.single || dayOf(group.firstAt) == dayOf(group.lastAt)) formatDateTime(group.lastAt)
                                else "${java.text.SimpleDateFormat("dd.MM.", java.util.Locale.GERMANY).format(java.util.Date(group.firstAt))}–" +
                                    java.text.SimpleDateFormat("dd.MM.yyyy", java.util.Locale.GERMANY).format(java.util.Date(group.lastAt))
                            Text((if (sourceNames.size > 1) (sourceNames[group.source] ?: group.source) + " · " else "") + span,
                                style = MaterialTheme.typography.labelLarge, color = scheme.onSurfaceVariant)
                            group.error?.let { Text(it, color = scheme.error, style = MaterialTheme.typography.bodyMedium) }
                        }
                        val (label, color) = when (group.status) {
                            "AVAILABLE", "BUYS" -> formatEuro((group.priceCents ?: 0).toLong()) to status.success
                            "OFFERS" -> "ab " + formatEuro((group.priceCents ?: 0).toLong()) to de.buchradar.app.ui.LocalStatusColors.current.uncertain
                            "SIMILAR_OFFERS" -> "ähnliche ab " + formatEuro((group.priceCents ?: 0).toLong()) to de.buchradar.app.ui.LocalStatusColors.current.uncertain
                            "FEW_OFFERS" -> "vereinzelt" to scheme.onSurfaceVariant
                            "NOT_AVAILABLE", "NOT_BUYING" -> "Kein Ankauf" to scheme.onSurfaceVariant
                            "NO_OFFERS" -> "keine Angebote" to scheme.onSurfaceVariant
                            "ERROR" -> "Fehlgeschlagen" to scheme.error
                            else -> "ISBN unbekannt" to scheme.onSurfaceVariant
                        }
                        Text(label, style = MaterialTheme.typography.titleMedium, color = color)
                    }
                }
                book.metadataSource?.let { source -> item {
                    Text("Datenquelle: $source", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
                } }
            }
        }
    }
}



/** Same start for every section: a little extra space, a thin line, the title. */
@Composable
private fun SectionStart(title: String) {
    Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
        HorizontalDivider()
        SectionTitle(title)
    }
}

/**
 * eBay rows in the history list: fewer than five offers name no price (like the details hint), title-search offers
 * may be another edition and stay apart from exact-ISBN offers.
 */
internal fun ebayStatus(row: de.buchradar.app.data.CheckHistory): String = when {
    row.source != de.buchradar.app.data.CheckHistory.SOURCE_EBAY || row.status != "OFFERS" -> row.status
    (row.offers ?: 0) < de.buchradar.app.network.EbayPriceHint.MIN_COMPARABLE -> "FEW_OFFERS"
    row.detail == de.buchradar.app.network.EbayPriceSource.DETAIL_BY_TITLE -> "SIMILAR_OFFERS"
    else -> row.status
}
