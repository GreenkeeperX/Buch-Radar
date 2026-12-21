package de.buchradar.app

import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.withStyle
import de.buchradar.app.domain.OfferCheck
import de.buchradar.app.domain.OfferRating
import androidx.compose.runtime.*
import de.buchradar.app.ui.LocalStatusColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** One buyer's answer for this book; [cents] null = does not buy, [unknown] = buyer does not know the ISBN. */
data class BuyerOffer(val name: String, val cents: Int?, val at: Long?, val minCents: Int?, val unknown: Boolean = false,
                      val source: String = "", val check: OfferCheck.Status = OfferCheck.Status.OK,
                      /** Sum of this buyer's current offers over all unsold books, for the minimum-value line. */
                      val totalCents: Int? = null,
                      /** Older than the staleness limit: shown greyed with its date, counts nowhere until renewed. */
                      val stale: Boolean = false)

private fun stand(at: Long) = SimpleDateFormat("dd.MM.\u00A0HH:mm", Locale.GERMANY).format(Date(at))
private fun euro(cents: Int) = de.buchradar.app.network.Booklooker.euro(cents)

@Composable
private fun levelColor(level: OfferRating.Level?): Color {
    val status = LocalStatusColors.current
    return when (level) {
        OfferRating.Level.GOOD -> status.success
        OfferRating.Level.OKAY -> status.caution
        OfferRating.Level.LOW, OfferRating.Level.NONE -> MaterialTheme.colorScheme.error
        null -> MaterialTheme.colorScheme.onSurfaceVariant
    }
}

/** Summary card: best confirmed buy-back price and who pays it. */
@Composable
fun OfferSummary(offers: List<BuyerOffer>, onOpen: ((BuyerOffer) -> Unit)? = null) {
    val best = offers.filter { (it.cents ?: 0) > 0 && it.check == OfferCheck.Status.OK && !it.stale }.maxByOrNull { it.cents!! }
    val status = LocalStatusColors.current
    val open = best?.let { b -> onOpen?.let { { it(b) } } }
    Surface(color = if (best != null) status.successContainer else status.neutralContainer, shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth().then(if (open != null) Modifier.pressable("Bei ${best.name} ansehen, öffnet Browser", open) else Modifier)) {
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f).padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (best == null) {
                    Text("Derzeit kauft kein Anbieter dieses Buch an.", style = MaterialTheme.typography.titleMedium, color = status.onNeutralContainer)
                } else {
                    Text("Bestes Angebot", style = MaterialTheme.typography.labelLarge, color = status.onSuccessContainer)
                    Text("${euro(best.cents!!)} bei ${best.name}", style = MaterialTheme.typography.headlineSmall, color = status.onSuccessContainer)
                    Text("Bestätigter Ankaufspreis" + (best.at?.let { ", Stand ${stand(it)}" } ?: ""), style = MaterialTheme.typography.bodyMedium,
                        color = status.onSuccessContainer)
                    best.minCents?.let { Text("Mindestwert bei ${best.name}: ${euro(it)}", style = MaterialTheme.typography.bodyMedium, color = status.onSuccessContainer) }
                }
            }
            if (open != null) Box(Modifier.padding(top = 4.dp)) {
                var menu by remember { mutableStateOf(false) }
                IconButton(onClick = { menu = true }) { Icon(androidx.compose.material.icons.Icons.Filled.MoreVert, contentDescription = "Optionen für ${best.name}", tint = status.onSuccessContainer) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Bei ${best.name.substringBefore(" (über")} ansehen") }, onClick = { menu = false; open() })
                }
            }
        }
    }
}

/**
 * One line per buyer: coloured dot and amount (green / amber / red), date and minimum value below. Ignored buyers are
 * greyed out, unusual prices amber with "bitte prüfen"; [onMark] (IGNORE / CONFIRM / null = reset) opens a quiet menu.
 */
@Composable
fun BuyerOfferRow(offer: BuyerOffer, bestCents: Int?, onMark: ((String?) -> Unit)? = null, onOpen: (() -> Unit)? = null) {
    val ignored = offer.check == OfferCheck.Status.IGNORED
    val unusual = offer.check == OfferCheck.Status.UNUSUAL
    val level = if (offer.unknown || offer.at == null || ignored || unusual || offer.stale) null else OfferRating.rate(offer.cents, bestCents)
    val color = when { ignored || offer.stale -> MaterialTheme.colorScheme.outline; unusual -> LocalStatusColors.current.uncertain; else -> levelColor(level) }
    val amount = when {
        offer.at == null -> "noch nicht abgefragt"
        offer.unknown -> "kennt die ISBN nicht"
        offer.cents == null || offer.cents <= 0 -> "kauft nicht"
        else -> euro(offer.cents)
    }
    val ratingWord = when {
        ignored -> "ignoriert"
        offer.stale -> "veraltet"
        unusual -> "ungewöhnlich, bitte prüfen"
        else -> when (level) { OfferRating.Level.GOOD -> "gut"; OfferRating.Level.OKAY -> "mittel"; OfferRating.Level.LOW -> "niedrig"; OfferRating.Level.NONE -> ""; null -> "" }
    }
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.weight(1f).heightIn(min = 48.dp)
            .then(if (onOpen != null) Modifier.pressable("Bei ${offer.name} ansehen, öffnet Browser", onOpen) else Modifier)
            .semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            // The rating shows in the amount's colour and word; only the buyer's own colour mark stays here.
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (offer.source.isNotEmpty()) Box(Modifier.size(8.dp).clip(RoundedCornerShape(2.dp)).background(de.buchradar.app.ui.BuyerColors.of(offer.source)))
                    Text(offer.name, style = MaterialTheme.typography.bodyLarge, color = if (ignored) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.onSurface)
                }
                offer.at?.let { Text((if (offer.stale) "Stand vom " else "Stand ") + stand(it), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                offer.minCents?.let { min -> MinimumLine(min, offer.totalCents) }
            }
            // Capped width: a long status ("kennt die ISBN nicht") wraps here instead of squeezing the date on the left.
            Column(Modifier.widthIn(max = 140.dp), horizontalAlignment = Alignment.End) {
                Text(amount, style = MaterialTheme.typography.titleMedium, color = color, fontWeight = FontWeight.SemiBold,
                    textAlign = androidx.compose.ui.text.style.TextAlign.End)
                if (ratingWord.isNotEmpty()) Text(ratingWord, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (onMark != null || onOpen != null) Box {
            IconButton(onClick = { menu = true }) { Icon(androidx.compose.material.icons.Icons.Filled.MoreVert, contentDescription = "Optionen für ${offer.name}") }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                // Tapping the row opens the page directly; the menu names it, so it can be found without guessing.
                if (onOpen != null) DropdownMenuItem(text = { Text("Bei ${offer.name.substringBefore(" (über")} ansehen") }, onClick = { menu = false; onOpen() })
                if (onMark != null) if (unusual) DropdownMenuItem(text = { Text("Preis stimmt, berücksichtigen") }, onClick = { menu = false; onMark(de.buchradar.app.data.OfferMark.CONFIRM) })
                if (onMark != null) if (ignored) DropdownMenuItem(text = { Text("Wieder berücksichtigen") }, onClick = { menu = false; onMark(null) })
                else DropdownMenuItem(text = { Text("Für dieses Buch ignorieren") }, onClick = { menu = false; onMark(de.buchradar.app.data.OfferMark.IGNORE) })
            }
        }
    }
}

/** "Mindestwert 20,00 € erreicht" (green) or "Mindestwert 20,00 €, noch 11,73 € fehlen" (amber), from all books this buyer buys. */
@Composable
fun MinimumLine(minCents: Int, totalCents: Int?) {
    val status = LocalStatusColors.current
    val total = totalCents ?: 0
    val reached = total >= minCents
    // Colour only on the short status words and amounts, the rest in normal text colour.
    val text = androidx.compose.ui.text.buildAnnotatedString {
        append("Mindestwert ${euro(minCents)}")
        if (reached) { append(" "); withStyle(androidx.compose.ui.text.SpanStyle(color = status.success, fontWeight = FontWeight.SemiBold)) { append("erreicht") } }
        else { append(", noch "); withStyle(androidx.compose.ui.text.SpanStyle(color = status.caution, fontWeight = FontWeight.SemiBold)) { append(euro(minCents - total)) }; append(" fehlen") }
    }
    Text(text, style = MaterialTheme.typography.bodyMedium)
}

/** "Seite von X im Browser öffnen? Du verlässt dafür die App." – copies the ISBN first where the page cannot take it. */
@Composable
fun ExternalLinkDialog(link: de.buchradar.app.domain.ExternalLinks.Link, isbn: String?, onDismiss: () -> Unit) {
    ExternalLinkDialog(link.name, link.url, isbn?.takeIf { link.copyIsbn }, onDismiss)
}

/** [copyText]: one or more ISBNs (one per line) put on the clipboard before the page opens. */
@Composable
fun ExternalLinkDialog(name: String, url: String, copyText: String?, onDismiss: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val open = {
        if (copyText != null) {
            val clip = context.getSystemService(android.content.ClipboardManager::class.java)
            clip?.setPrimaryClip(android.content.ClipData.newPlainText("ISBN", copyText))
        }
        runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))) }
        onDismiss()
    }
    // Setting "Vor dem Öffnen von Webseiten nachfragen" (Darstellung, on by default).
    val ask = remember { context.getSharedPreferences("buchradar_settings", android.content.Context.MODE_PRIVATE).getBoolean("ask_before_web", true) }
    if (!ask) { androidx.compose.runtime.LaunchedEffect(url) { open() }; return }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Seite von $name öffnen?") }, text = {
        Text("Du verlässt dafür die App." + if (copyText != null) " Die ISBN liegt dann in der Zwischenablage, auf der Seite einfach einfügen." else "")
    }, confirmButton = {
        TextButton(onClick = open) { Text("Öffnen") }
    }, dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } })
}

/** Marketplace asking prices (booklooker, eBay): neutral text, amounts in violet because they are only uncertain asking prices. */
@Composable
fun MarketplaceLine(text: String, name: String? = null, onOpen: (() -> Unit)? = null, source: String? = null) {
    val styled = uncertainAmounts(text)
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .then(if (onOpen != null) Modifier.pressable("Bei ${name ?: "der Quelle"} ansehen, öffnet Browser", onOpen) else Modifier),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        source?.let { Box(Modifier.size(8.dp).clip(RoundedCornerShape(2.dp)).background(de.buchradar.app.ui.BuyerColors.of(it))) }
        Text(styled, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        if (onOpen != null) Box {
            var menu by remember { mutableStateOf(false) }
            IconButton(onClick = { menu = true }) { Icon(androidx.compose.material.icons.Icons.Filled.MoreVert, contentDescription = "Optionen für ${name ?: "die Quelle"}") }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("Bei ${name ?: "der Quelle"} ansehen") }, onClick = { menu = false; onOpen() })
            }
        }
    }
}

/** Euro amounts in [text] in violet ("estimated / uncertain"), the rest unchanged. */
@Composable
fun uncertainAmounts(text: String): androidx.compose.ui.text.AnnotatedString {
    val violet = LocalStatusColors.current.uncertain
    return androidx.compose.ui.text.buildAnnotatedString {
        var last = 0
        Regex("\\d{1,3}(?:\\.\\d{3})*,\\d{2}[\\s\\u00A0]?€").findAll(text).forEach { m ->
            append(text.substring(last, m.range.first))
            withStyle(androidx.compose.ui.text.SpanStyle(color = violet, fontWeight = FontWeight.SemiBold)) { append(m.value) }
            last = m.range.last + 1
        }
        append(text.substring(last))
    }
}

/** Rows that open a source's page: ripple on press; the ⋮ menu names the same action. */
@Composable
private fun Modifier.pressable(label: String, onClick: () -> Unit): Modifier =
    clip(RoundedCornerShape(12.dp)).clickable(onClickLabel = label, onClick = onClick).semantics(mergeDescendants = true) {}
