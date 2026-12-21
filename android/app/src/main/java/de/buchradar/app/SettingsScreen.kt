@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
package de.buchradar.app

import de.buchradar.app.ui.ActionButtonHeight
import android.Manifest
import android.os.Build
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.app.NotificationManagerCompat
import androidx.room.withTransaction
import de.buchradar.app.data.*
import de.buchradar.app.domain.catchingOperation
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(theme: String, onTheme: (String) -> Unit, onClose: () -> Unit, startAtSources: Boolean = false) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("buchradar_settings", Context.MODE_PRIVATE) }
    val scope = rememberCoroutineScope()
    var page by rememberSaveable { mutableStateOf("settings") }
    var automatic by remember { mutableStateOf(prefs.getBoolean("auto_check", false)) }
    var days by remember { mutableStateOf(prefs.getInt("auto_check_days", 7)) }
    var notifications by remember { mutableStateOf(prefs.getBoolean("notifications", false)) }
    var threshold by remember { mutableStateOf(if (prefs.getBoolean("notify_threshold", false)) prefs.getInt("notify_threshold_cents", 1000) else 0) }
    var log by remember { mutableStateOf(AppLog.read(context)) }
    var message by remember { mutableStateOf<String?>(null) }
    var importing by remember { mutableStateOf<List<BookEntity>?>(null) }
    var importingMarks by remember { mutableStateOf<List<OfferMark>>(emptyList()) }
    var importBusy by remember { mutableStateOf(false) }
    var clearLog by remember { mutableStateOf(false) }
    var logErrorsOnly by remember { mutableStateOf(false) }
    var logAll by remember { mutableStateOf(false) }
    val accessState = remember { AccessPageState() }
    val testAccess = rememberAccessDialogs(accessState)
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        notifications = allowed; prefs.edit().putBoolean("notifications", allowed).apply()
    }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) scope.launch {
            message = catchingOperation { BookTransfer.export(context, uri); "Bücherliste gesichert." }.getOrElse { "Sicherung fehlgeschlagen." }
        }
    }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val result = catchingOperation { BookTransfer.previewWithMarks(context, uri) }
            importing = result.getOrNull()?.first
            importingMarks = result.getOrNull()?.second.orEmpty()
            if (result.isFailure) message = result.exceptionOrNull()?.message ?: "Sicherung nicht lesbar."
        }
    }
    val exportLog = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) scope.launch {
            message = catchingOperation {
                withContext(Dispatchers.IO) { requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).bufferedWriter().use { it.write("Bücher-Radar ${BuildConfig.VERSION_NAME}\n" + AppLog.read(context).joinToString("\n")) } }
                "Protokoll gespeichert."
            }.getOrElse { "Protokoll konnte nicht gespeichert werden." }
        }
    }
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
        BackHandler { if (page == "settings") onClose() else page = if (page == "access") "log" else "settings" }
        Scaffold(modifier = Modifier.fillMaxSize().safeDrawingPadding(), topBar = { TopAppBar(title = { Text(when(page) { "log" -> "Diagnose"; "privacy" -> "Datenschutz"; "access" -> "Zugänge"; "buyers" -> "Ankäufer anzeigen"; else -> "Einstellungen" }) }, navigationIcon = {
            IconButton(onClick = { if (page == "settings") onClose() else page = if (page == "access") "log" else "settings" }) {
                Icon(androidx.compose.material.icons.Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Zurück")
            }
        }) }) { padding ->
            // Each page starts at its top (the diagnosis page used to open where the settings list had been scrolled).
            val listState = remember(page) { androidx.compose.foundation.lazy.LazyListState() }
            // Opened from "Weitere Quellen": jump to the sources section once it is composed.
            if (startAtSources && page == "settings") LaunchedEffect(Unit) {
                repeat(40) {
                    listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "sources" }?.let { listState.scrollToItem(it.index); return@LaunchedEffect }
                    val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: return@LaunchedEffect
                    listState.scrollToItem(last); kotlinx.coroutines.delay(16)
                }
            }
            LazyColumn(Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp), state = listState, verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
                item { message?.let { de.buchradar.app.ui.InfoBanner(it, onDismiss = { message = null }) } }
                when(page) {
                    "settings" -> {
                        item { de.buchradar.app.ui.SectionTitle("Darstellung") }
                        item {
                            // Three options are all visible at once instead of hidden in a menu.
                            val options = listOf("system" to "System", "light" to "Hell", "dark" to "Dunkel")
                            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                                options.forEachIndexed { index, (key, label) ->
                                    SegmentedButton(modifier = Modifier.heightIn(min = ActionButtonHeight), selected = (theme.takeIf { it == "light" || it == "dark" } ?: "system") == key,
                                        onClick = { onTheme(key); prefs.edit().putString("theme", key).apply() },
                                        shape = SegmentedButtonDefaults.itemShape(index, options.size)) { Text(label) }
                                }
                            }
                        }
                        item {
                            var askWeb by remember { mutableStateOf(prefs.getBoolean("ask_before_web", true)) }
                            SwitchRow("Vor dem Öffnen von Webseiten nachfragen", askWeb) { askWeb = it; prefs.edit().putBoolean("ask_before_web", it).apply() }
                        }
                        item { HorizontalDivider(); de.buchradar.app.ui.SectionTitle("Automatische Prüfung") }
                        item { SwitchRow("Regelmäßig alle Quellen prüfen", automatic) { automatic = it; prefs.edit().putBoolean("auto_check", it).apply(); MomoxWorkScheduler.configure(context, it, days); if (it) BooklookerRefresh.schedule(context) } }
                        if (automatic) {
                            item { ChoiceMenu(if(days == 1) "Täglich" else "Wöchentlich", listOf("1" to "Täglich", "7" to "Wöchentlich")) { days = it.toInt(); prefs.edit().putInt("auto_check_days", days).apply(); MomoxWorkScheduler.configure(context, true, days) } }
                            item { Text("Gilt für Momox und alle eingeschalteten weiteren Quellen. Android startet die Prüfung bei verfügbarer Verbindung; der genaue Zeitpunkt kann variieren.", style = MaterialTheme.typography.bodyMedium) }
                        }
                        item { HorizontalDivider(); de.buchradar.app.ui.SectionTitle("Benachrichtigungen") }
                        item { SwitchRow("Melden, wenn neue Bücher ankaufbar sind oder die Schwelle erreicht ist", notifications) { enabled ->
                            if (enabled && Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                            else { notifications = enabled; prefs.edit().putBoolean("notifications", enabled).apply() }
                        } }
                        if (notifications) {
                            item { ChoiceMenu(if(threshold == 0) "Ohne Mindestwert" else "Ab ${threshold / 100} €", listOf("0" to "Ohne Mindestwert", "1000" to "Ab 10 €", "1500" to "Ab 15 €")) { threshold = it.toInt(); prefs.edit().putBoolean("notify_threshold", threshold > 0).putInt("notify_threshold_cents", threshold).apply() } }
                            item { Text("Momox-Bücher meldet die App erst, wenn sie zusammen mindestens den Mindestwert erreichen, ohne Mindestwert ab 10 € (Mindestankaufswert). Die Momox-Bücherseite nennt 15 € für Abholung. Maßgeblich sind die Bedingungen beim Verkauf. Klappt die Prüfung wiederholt nicht, meldet die App das einmal, unabhängig vom Mindestwert.", style = MaterialTheme.typography.bodyMedium) }
                            item {
                                var packages by remember { mutableStateOf(prefs.getBoolean("notify_packages", true)) }
                                SwitchRow("Wenn ein Ankäufer-Paket lohnt", packages) { packages = it; prefs.edit().putBoolean("notify_packages", it).apply() }
                            }
                            item { Text("Ein Paket lohnt sich, wenn der Ankäufer-Mindestwert erreicht ist und nach Versand mindestens der Mindestwert oben übrig bleibt, ohne Mindestwert mindestens 5 €.", style = MaterialTheme.typography.bodyMedium) }
                            if (!automatic) item { Text("Für automatische Meldungen auch die regelmäßige Prüfung einschalten.") }
                            if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) item { Text("Android blockiert Benachrichtigungen für diese App.", color = MaterialTheme.colorScheme.error) }
                        }
                        item { HorizontalDivider(); de.buchradar.app.ui.SectionTitle("Ankäufer") }
                        item {
                            val on = de.buchradar.app.network.Buyers.all.count { prefs.getBoolean(it.prefKey, false) }
                            val all = de.buchradar.app.network.Buyers.all.size
                            val status = de.buchradar.app.ui.LocalStatusColors.current
                            // All on green, some amber, none grey "aus" (not red: switching off is no error).
                            val (detail, color) = when (on) {
                                0 -> "aus" to MaterialTheme.colorScheme.onSurfaceVariant
                                all -> "alle $all eingeschaltet" to status.success
                                else -> "$on von $all eingeschaltet" to status.caution
                            }
                            NavRow("Ankäufer anzeigen", detail, detailColor = color) { page = "buyers" }
                        }
                        item(key = "sources") { HorizontalDivider(); SourcesSummary(context, startOpen = startAtSources) }
                        item { HorizontalDivider(); de.buchradar.app.ui.SectionTitle("Datensicherung") }
                        item { Text("Die Sicherung enthält deine Bücher und den Verkaufsstatus. Angebote werden nach dem Import neu geprüft.") }
                        item { OutlinedButton(onClick = { export.launch("buecher-radar.json") }, modifier = Modifier.fillMaxWidth().heightIn(min = ActionButtonHeight)) { Text("Bücherliste sichern") } }
                        item { OutlinedButton(onClick = { import.launch(arrayOf("application/json", "text/plain")) }, modifier = Modifier.fillMaxWidth().heightIn(min = ActionButtonHeight)) { Text("Sicherung importieren") } }
                        item { HorizontalDivider(); de.buchradar.app.ui.SectionTitle("Technik und Hilfe") }
                        item { NavRow("Diagnose und Protokoll") { log = AppLog.read(context); page = "log" } }
                        item { NavRow("Datenschutz und Datenquellen") { page = "privacy" } }
                        item { Text("Bücher-Radar ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})" + (if (BuildConfig.DEBUG && BuildConfig.GIT_HASH.isNotEmpty()) " · ${BuildConfig.GIT_HASH}" else ""), Modifier.padding(top = 8.dp, bottom = 24.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                    "buyers" -> {
                        // Buy-back buyers: the switch only shows or hides them; their prices are fetched anyway (pause per source in Quellen).
                        item { Text("Ein Ankäufer wird erst abgefragt, wenn du ihn einmal einschaltest. Schaltest du ihn danach aus, blendet die App ihn überall aus (Angebote, Bestes Angebot, Verkaufsplan, Hinweise, Verlauf), fragt seine Preise aber weiter höchstens einmal täglich ab. Den Abruf selbst pausierst du in den Einstellungen unter Quellen.", style = MaterialTheme.typography.bodyMedium) }
                        de.buchradar.app.network.Buyers.all.filter { !BooklookerRefresh.isOptInSource(it) }.sortedBy { it.label.lowercase() }.forEach { buyer ->
                            item(key = "buyer_${buyer.id}") {
                                var on by remember { mutableStateOf(prefs.getBoolean(buyer.prefKey, false)) }
                                SwitchRow(buyer.label + " anzeigen", on) {
                                    on = it; prefs.edit().putBoolean(buyer.prefKey, it).apply()
                                    // Switching a buyer on is the consent to send it ISBNs; it stays after hiding it again.
                                    if (it) { prefs.edit().putBoolean("fetch_consent_${buyer.id}", true).apply(); BooklookerRefresh.schedule(context, now = true); announceFetch(context, buyer.label) }
                                }
                            }
                        }
                        // Marketplaces and estimates stay opt-in: switched off they are not asked at all.
                        item { HorizontalDivider(); de.buchradar.app.ui.SectionTitle("Marktplätze und Schätzungen") }
                        item { Text("Diese Quellen fragt die App nur ab, wenn sie eingeschaltet sind.", style = MaterialTheme.typography.bodyMedium) }
                        // eBay and booklooker: on by default once their access is set; off means neither asked nor shown.
                        BooklookerRefresh.MARKETS.forEach { (id, label) ->
                            item(key = "market_$id") {
                                var on by remember { mutableStateOf(BooklookerRefresh.marketOn(context, id)) }
                                SwitchRow("$label abfragen und anzeigen", on) { on = it; BooklookerRefresh.setMarket(context, id, it); if (it) { BooklookerRefresh.schedule(context, now = true); announceFetch(context, label) } }
                            }
                        }
                        de.buchradar.app.network.Buyers.all.filter { BooklookerRefresh.isOptInSource(it) }.sortedBy { it.label.lowercase() }.forEach { buyer ->
                            item(key = "buyer_${buyer.id}") {
                                var on by remember { mutableStateOf(prefs.getBoolean(buyer.prefKey, false)) }
                                SwitchRow(buyer.label + " abfragen", on) { on = it; prefs.edit().putBoolean(buyer.prefKey, it).apply(); if (it) { BooklookerRefresh.schedule(context, now = true); announceFetch(context, buyer.label) } }
                            }
                        }
                    }
                    "log" -> {
                        item { NavRow("Zugänge", "${de.buchradar.app.access.Access.entries.count { de.buchradar.app.access.AccessKeys.origin(it) != de.buchradar.app.access.AccessOrigin.NONE }} von ${de.buchradar.app.access.Access.entries.size} eingerichtet") { page = "access" } }
                        item { HorizontalDivider(); de.buchradar.app.ui.SectionTitle("Protokoll"); Text("Lokal, ohne Kameraaufnahmen und ohne Zugangswerte. Vor dem Weitergeben prüfen.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        item { FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(modifier = Modifier.heightIn(min = ActionButtonHeight), onClick = { log = AppLog.read(context) }) { Text("Aktualisieren") }
                            OutlinedButton(modifier = Modifier.heightIn(min = ActionButtonHeight), onClick = { exportLog.launch("buecher-radar-diagnose.txt") }) { Text("Speichern") }
                            TextButton(modifier = Modifier.heightIn(min = ActionButtonHeight), onClick = { clearLog = true }) { Text("Leeren") }
                        } }
                        item { FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(selected = !logErrorsOnly, onClick = { logErrorsOnly = false }, label = { Text("Alle") }, modifier = Modifier.heightIn(min = 40.dp))
                            FilterChip(selected = logErrorsOnly, onClick = { logErrorsOnly = true }, label = { Text("Nur Probleme") }, modifier = Modifier.heightIn(min = 40.dp))
                        } }
                        val filtered = if (logErrorsOnly) log.filter(SourceHealth::isProblem) else log
                        val visible = if (logAll) filtered else filtered.take(LOG_PREVIEW)
                        if (filtered.isEmpty()) item { Text(if (logErrorsOnly) "Keine Probleme protokolliert." else "Das Protokoll ist leer.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        items(visible.withIndex().toList(), key = { "log_" + it.index }) { (_, line) -> LogRow(line) }
                        if (filtered.size > LOG_PREVIEW) item {
                            TextButton(onClick = { logAll = !logAll }, modifier = Modifier.heightIn(min = 48.dp)) { Text(if (logAll) "Weniger anzeigen" else "Alle ${filtered.size} Einträge anzeigen") }
                        }
                    }
                    "access" -> accessPage(accessState, testAccess)
                    "privacy" -> {
                        item { de.buchradar.app.ui.SectionTitle("Kamera"); Text("Barcode und Text werden auf dem Gerät erkannt. Kamerabilder werden nicht hochgeladen. Bei einem einzelnen Buch vergleicht die App das Foto auf dem Gerät mit den Katalogcovern der Treffer (OpenCV, Apache-2.0); das Foto wird danach verworfen. Findet die Suche nichts Passendes, liest die App den Titel zusätzlich mit Tesseract (Apache-2.0) für alte Schriften, ebenfalls nur auf dem Gerät.") }
                        item { de.buchradar.app.ui.SectionTitle("Online-Suche"); Text("Suchtext oder ISBN werden an Open Library, Google Books und bei Bedarf die Deutsche Nationalbibliothek gesendet. Die Dienste erhalten dabei auch die Netzwerkadresse. Momox erhält die zu prüfende ISBN. Die Ankäufer Buchlando, Buchmaxe, rebuy, Studibuch und Werzahltmehr erhalten höchstens einmal täglich die ISBNs deiner unverkauften Bücher, sobald du sie einmal eingeschaltet hast, auch wenn sie danach ausgeblendet sind (Abruf unter Quellen pausierbar). Bookbot, BUONO und Kleinanzeigen nur, wenn eingeschaltet; booklooker und eBay nur mit eingetragenem Zugang und solange sie eingeschaltet sind. Suche und Ankaufspreise benötigen Internet.") }
                        item { de.buchradar.app.ui.SectionTitle("Deine Daten"); Text("Die Bücherliste bleibt lokal. Offene Regal-Funde werden mit erkanntem Text und Katalogtreffern lokal gespeichert, ohne Kameraaufnahmen. Sie sind nicht Teil des Bücherlisten-Exports oder der Systemsicherung. Android kann Einstellungen gemäß deinen Geräteoptionen sichern. Bücherliste, Diagnose, offene Prüfaufträge und eingetragene Zugänge sind von der Systemsicherung ausgeschlossen. Für einen Gerätewechsel bitte die Bücherliste exportieren und auf dem neuen Gerät importieren. Exportierte Bücherlisten enthalten deinen privaten Bestand.") }
                        item { de.buchradar.app.ui.SectionTitle("Ankauf"); Text("Bücher-Radar verkauft keine Bücher automatisch. Ein angezeigtes Angebot ersetzt nicht die Prüfung von Ausgabe und Zustand beim Verkaufsabschluss bei Momox.") }
                        item {
                            // License texts of bundled third-party components ship inside the app.
                            de.buchradar.app.ui.SectionTitle("Lizenzen")
                            val notice = remember { runCatching { context.assets.open("licenses/NOTICE.txt").bufferedReader().use { it.readText() } }.getOrDefault("") }
                            var showTexts by rememberSaveable { mutableStateOf(false) }
                            Text(notice.trim())
                            TextButton(onClick = { showTexts = !showTexts }) { Text(if (showTexts) "Lizenztexte ausblenden" else "Lizenztexte anzeigen") }
                            if (showTexts) Text(remember {
                                listOf("APACHE-2.0.txt", "LEPTONICA.txt", "LIBPNG.txt", "LIBJPEG-TURBO.md").joinToString("\n\n") { name ->
                                    "— $name —\n" + runCatching { context.assets.open("licenses/$name").bufferedReader().use { it.readText() } }.getOrDefault("")
                                }
                            }, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
        importing?.let { rows -> AlertDialog(onDismissRequest = { importing = null }, title = { Text("${rows.size} Bücher importieren?") }, text = { Text("Vorhandene ISBNs bleiben unverändert. Neue Bücher werden ergänzt; Ankaufspreise anschließend neu prüfen.") }, confirmButton = {
            TextButton(enabled = !importBusy, onClick = { importBusy = true; scope.launch {
                val db = BuchRadarDatabase.get(context)
                val result = catchingOperation { db.withTransaction { rows.count { db.bookDao().insert(it) != -1L }.also { importingMarks.forEach { m -> db.bookDao().setOfferMark(m) } } } }
                message = result.fold({ "$it Bücher ergänzt." }, { "Import fehlgeschlagen; es wurden keine Bücher verändert." }); importing = null; importBusy = false
            } }) { Text("Importieren") }
        }, dismissButton = { TextButton(onClick = { importing = null }) { Text("Abbrechen") } }) }
        if (clearLog) AlertDialog(onDismissRequest = { clearLog = false }, title = { Text("Protokoll leeren?") }, confirmButton = { TextButton(onClick = { AppLog.clear(context); log = emptyList(); clearLog = false }) { Text("Leeren") } }, dismissButton = { TextButton(onClick = { clearLog = false }) { Text("Abbrechen") } })
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(value = checked, role = Role.Switch, onValueChange = onChange), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun ChoiceMenu(label: String, choices: List<Pair<String, String>>, onChange: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth()) {
        OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth().heightIn(min = ActionButtonHeight)) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Icon(androidx.compose.material.icons.Icons.Filled.ArrowDropDown, contentDescription = null)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            choices.forEach { (value, title) ->
                DropdownMenuItem(text = { Text(title) }, onClick = { onChange(value); open = false },
                    trailingIcon = if (title == label) { { Icon(androidx.compose.material.icons.Icons.Filled.Check, contentDescription = "Ausgewählt") } } else null)
            }
        }
    }
}

@Composable
private fun NavRow(label: String, detail: String? = null, detailColor: androidx.compose.ui.graphics.Color? = null, onClick: () -> Unit) {
    // Aligned with section titles and body text (no extra ListItem inset).
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(onClick = onClick).semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            detail?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = detailColor ?: MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = if (detailColor != null) androidx.compose.ui.text.font.FontWeight.SemiBold else null) }
        }
        Icon(androidx.compose.material.icons.Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
    }
}

/** "Quellen: in Ordnung" / "Quellen: 1 Problem" with a dot; opens to one row per source in use. */
@Composable
private fun SourcesSummary(context: Context, startOpen: Boolean = false) {
    var open by rememberSaveable { mutableStateOf(startOpen) }
    val states = SourceHealth.SOURCES.map { (id, name) -> Triple(id, name, SourceHealth.read(context, id)) }
    var ages by remember { mutableStateOf<Map<String, Long>>(emptyMap()) }
    var current by remember { mutableStateOf<Map<String, Int>>(emptyMap()) }
    var total by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    LaunchedEffect(open) {
        if (!open) return@LaunchedEffect
        val dao = BuchRadarDatabase.get(context).bookDao()
        ages = catchingOperation { dao.oldestPerSource() }.getOrDefault(emptyList())
            .groupBy { if (it.source.startsWith("wzm-")) "werzahltmehr" else it.source }.mapValues { (_, v) -> v.minOf { it.oldest } }
        // How many books each source has answered within the check interval ("fertig" or "40 von 159 aktuell").
        total = catchingOperation { dao.getAll().filter { it.soldAt == null }.mapNotNull { de.buchradar.app.domain.BookIdentity.canonicalIsbn(it.isbn) }.distinct().size }.getOrDefault(0)
        current = catchingOperation { dao.sourceProgress(System.currentTimeMillis() - BooklookerRefresh.intervalMillis(context)) }.getOrDefault(emptyList())
            .groupBy { if (it.source.startsWith("wzm-")) "werzahltmehr" else it.source }.mapValues { (_, r) -> minOf(total, r.maxOf { it.books }) }
    }
    val used = states.filter { it.third.attemptAt != null }
    val problems = used.count { it.third.failure != null }
    val status = de.buchradar.app.ui.LocalStatusColors.current
    val color = when { used.isEmpty() -> MaterialTheme.colorScheme.outline; problems > 0 -> MaterialTheme.colorScheme.error; else -> status.success }
    val text = when { used.isEmpty() -> "Quellen: noch keine Abfrage"; problems == 0 -> "Quellen: in Ordnung"; problems == 1 -> "Quellen: 1 Problem"; else -> "Quellen: $problems Probleme" }
    Column {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(onClickLabel = if (open) "Zuklappen" else "Aufklappen") { open = !open }
            .semantics(mergeDescendants = true) {},
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(14.dp).clip(androidx.compose.foundation.shape.CircleShape).background(color))
            Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Icon(androidx.compose.material.icons.Icons.Filled.ArrowDropDown, contentDescription = null, modifier = Modifier.graphicsLayer { rotationZ = if (open) 180f else 0f })
        }
        if (open) used.forEachIndexed { index, (id, name, state) ->
            // A thin line between sources keeps each source's actions visibly with it.
            if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            SourceRow(id, name, state, ages[id], current[id]?.takeIf { total > 0 }?.let { n -> if (n >= total) "fertig" else "$n von $total aktuell" })
        }
    }
}

/** Switching a source on starts its run at once in the background; say so, since nothing else shows it. Toasts show two lines at most. */
private fun announceFetch(context: Context, label: String) =
    android.widget.Toast.makeText(context, "$label wird jetzt abgefragt. Stand: Einstellungen → Quellen.", android.widget.Toast.LENGTH_LONG).show()

/** Compact source status: coloured dot (green ok, red failure, grey unused), name, short text. */
@Composable
private fun SourceRow(id: String, name: String, state: SourceHealth.State, oldest: Long? = null, progress: String? = null) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var paused by remember(id) { mutableStateOf(de.buchradar.app.network.SourceGuard.pausedUntil(context, id).takeIf { it > System.currentTimeMillis() }) }
    val status = de.buchradar.app.ui.LocalStatusColors.current
    val format = remember { java.text.SimpleDateFormat("dd.MM.\u00A0HH:mm", java.util.Locale.GERMANY) }
    // Two calm lines: name (in the source's own colour) with a short status, then small grey details.
    val (color, short) = when {
        state.attemptAt == null -> MaterialTheme.colorScheme.outline to "nicht genutzt"
        paused != null -> MaterialTheme.colorScheme.error to "pausiert bis ${format.format(java.util.Date(paused!!))}"
        state.failure == null -> status.success to "in Ordnung"
        else -> MaterialTheme.colorScheme.error to "Problem"
    }
    val days = oldest?.let { ((System.currentTimeMillis() - it) / 86_400_000L).toInt() }
    val details = listOfNotNull(
        progress,
        days?.let { "ältester Stand " + when (it) { 0 -> "heute"; 1 -> "vor 1 Tag"; else -> "vor $it Tagen" } },
        state.attemptAt?.let { "zuletzt " + format.format(java.util.Date(it)) })
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp).semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(name, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                    color = de.buchradar.app.ui.BuyerColors.of(id))
                Text(short, style = MaterialTheme.typography.bodyMedium, color = color)
            }
            if (details.isNotEmpty()) Text(details.joinToString(" · "), style = MaterialTheme.typography.bodySmall,
                color = if ((days ?: 0) > 3) de.buchradar.app.ui.LocalStatusColors.current.caution else MaterialTheme.colorScheme.onSurfaceVariant)
            state.failure?.let { Text(it + (state.successAt?.let { at -> " · zuletzt erfolgreich ${format.format(java.util.Date(at))}" } ?: ""),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            // Buy-back buyers can be paused here (for disruptions); showing or hiding is the switch in "Ankäufer anzeigen".
            de.buchradar.app.network.Buyers.all.firstOrNull { it.id == id && !BooklookerRefresh.isOptInSource(it) }?.let { buyer ->
                var off by remember(id) { mutableStateOf(BooklookerRefresh.fetchingOff(context, id)) }
                if (off) Text("Abruf pausiert", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                CompactAction(if (off) "Abruf fortsetzen" else "Abruf pausieren") {
                    off = !off; BooklookerRefresh.setFetching(context, buyer.id, !off); if (!off) BooklookerRefresh.schedule(context, now = true)
                }
            }
            paused?.let { _ ->
                // Compact, side by side right under this source: small visible height, 48 dp touch targets.
                FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    // A block (captcha, IP lock) can be cleared by hand in the browser; the app takes nothing over from there.
                    de.buchradar.app.domain.ExternalLinks.home(id)?.let { url ->
                        var ask by remember { mutableStateOf(false) }
                        CompactAction("Seite im Browser öffnen") { ask = true }
                        if (ask) ExternalLinkDialog(name, url, null) { ask = false }
                    }
                    CompactAction("Jetzt erneut versuchen") {
                        de.buchradar.app.network.SourceGuard.resume(context, id); paused = null; BooklookerRefresh.schedule(context, now = true)
                    }
                }
            }
        }
    }
}

/** Text action with a small visible height; the touch area stays 48 dp through the minimum interactive size. */
@Composable
private fun CompactAction(label: String, onClick: () -> Unit) {
    Text(label, Modifier.clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button, onClick = onClick).minimumInteractiveComponentSize()
        .padding(vertical = 2.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
}

/** One log line: time small above the message, problems in the error colour. */
@Composable
private fun LogRow(line: String) {
    val time = line.take(19).takeIf { it.length == 19 && it[2] == '.' }
    val message = if (time != null) line.drop(19).trim() else line
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        time?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        Text(message, style = MaterialTheme.typography.bodyMedium, color = if (SourceHealth.isProblem(line)) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
    }
}

private const val LOG_PREVIEW = 20

