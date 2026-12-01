package de.buchradar.app

import androidx.compose.foundation.background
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
import de.buchradar.app.domain.OfferRating
import de.buchradar.app.ui.LocalStatusColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** One buyer's answer for this book; [cents] null = does not buy, [unknown] = buyer does not know the ISBN. */
data class BuyerOffer(val name: String, val cents: Int?, val at: Long?, val minCents: Int?, val unknown: Boolean = false)

private fun stand(at: Long) = SimpleDateFormat("dd.MM. HH:mm", Locale.GERMANY).format(Date(at))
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
fun OfferSummary(offers: List<BuyerOffer>) {
    val best = offers.filter { (it.cents ?: 0) > 0 }.maxByOrNull { it.cents!! }
    val status = LocalStatusColors.current
    Surface(color = if (best != null) status.successContainer else status.neutralContainer, shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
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
    }
}

/** One line per buyer: coloured dot and amount (green / amber / red), date and minimum value below. */
@Composable
fun BuyerOfferRow(offer: BuyerOffer, bestCents: Int?) {
    val level = if (offer.unknown || offer.at == null) null else OfferRating.rate(offer.cents, bestCents)
    val color = levelColor(level)
    val amount = when {
        offer.at == null -> "nicht geprüft"
        offer.unknown -> "kennt die ISBN nicht"
        offer.cents == null || offer.cents <= 0 -> "nimmt nicht"
        else -> euro(offer.cents)
    }
    val ratingWord = when (level) { OfferRating.Level.GOOD -> "gut"; OfferRating.Level.OKAY -> "mittel"; OfferRating.Level.LOW -> "niedrig"; OfferRating.Level.NONE -> "kein Ankauf"; null -> "" }
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(12.dp).clip(CircleShape).background(color))
        Column(Modifier.weight(1f)) {
            Text(offer.name, style = MaterialTheme.typography.bodyLarge)
            val details = listOfNotNull(offer.at?.let { "Stand ${stand(it)}" }, offer.minCents?.let { "Mindestwert ${euro(it)}" })
            if (details.isNotEmpty()) Text(details.joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(amount, style = MaterialTheme.typography.titleMedium, color = color, fontWeight = FontWeight.SemiBold)
            if (ratingWord.isNotEmpty() && level != OfferRating.Level.NONE) Text(ratingWord, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Marketplace asking prices (booklooker, eBay): neutral text, clearly marked as uncertain. */
@Composable
fun MarketplaceLine(text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
        Box(Modifier.padding(top = 6.dp).size(12.dp).clip(CircleShape).background(LocalStatusColors.current.caution))
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}
