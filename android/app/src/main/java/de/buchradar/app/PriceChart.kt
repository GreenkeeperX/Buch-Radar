@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
package de.buchradar.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import de.buchradar.app.data.CheckHistory
import de.buchradar.app.ui.LocalStatusColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Step points of a price over time; a price of 0 means "does not buy". */
object PriceSteps {
    data class Point(val at: Long, val cents: Int)

    /** Momox rows: AVAILABLE price, NOT_AVAILABLE 0, errors skipped; each row also holds at its last confirmation. */
    fun momox(rows: List<CheckHistory>): List<Point> = rows.filter { it.status != "ERROR" }.sortedBy { it.checkedAt }.flatMap { row ->
        val cents = if (row.status == "AVAILABLE") row.priceCents ?: 0 else 0
        listOfNotNull(Point(row.checkedAt, cents), row.confirmedAt?.let { Point(it, cents) })
    }

    /** Best other buyer at each change: for every row time the highest current offer across buyers. */
    fun bestOther(rows: List<CheckHistory>): List<Point> {
        val current = mutableMapOf<String, Int>()
        return rows.filter { it.status != "ERROR" && it.status != "UNKNOWN" }.sortedBy { it.checkedAt }.flatMap { row ->
            current[row.source] = if (row.status == "BUYS") row.priceCents ?: 0 else 0
            val best = current.values.maxOrNull() ?: 0
            listOfNotNull(Point(row.checkedAt, best), row.confirmedAt?.let { Point(it, best) })
        }
    }
}

/** One line of the chart: [dashed] for marketplace asking prices. */
data class PriceSeries(val id: String, val label: String, val points: List<PriceSteps.Point>, val dashed: Boolean)

/** Series per source from stored rows: Momox, each cash buyer, booklooker (cheapest used asking price). */
fun priceSeries(momoxRows: List<CheckHistory>, allOtherRows: List<CheckHistory>): List<PriceSeries> {
    val momox = PriceSeries("momox", "Momox", PriceSteps.momox(momoxRows), dashed = false)
    // eBay prices from the title search may belong to another edition, and fewer than five offers name no reliable
    // price (as in the details hint): for this ISBN both mean "no usable price", which also ends an earlier one.
    val otherRows = allOtherRows.map {
        if (it.source == CheckHistory.SOURCE_EBAY && (it.detail == de.buchradar.app.network.EbayPriceSource.DETAIL_BY_TITLE ||
                (it.offers ?: 0) < de.buchradar.app.network.EbayPriceHint.MIN_COMPARABLE)) it.copy(offers = 0) else it
    }
    // One series per buyer: values of the same buyer through Werzahltmehr ("wzm-rebuy") only fill gaps of the direct ones.
    val others = otherRows.groupBy { row -> row.source.removePrefix("wzm-").takeIf { direct -> otherRows.any { it.source == direct } } ?: row.source }
        .map { (source, all) ->
        val market = source == CheckHistory.SOURCE_BOOKLOOKER || source == CheckHistory.SOURCE_KLEINANZEIGEN || source == "buono" || source == CheckHistory.SOURCE_EBAY
        val direct = all.filter { it.source == source }
        val directTimes = direct.map { it.checkedAt }
        val rows = direct + all.filter { it.source != source && directTimes.none { t -> kotlin.math.abs(t - it.checkedAt) <= de.buchradar.app.domain.BuyerMerge.MAX_DIRECT_AGE } }
        val points = rows.filter { it.status != "ERROR" && it.status != "UNKNOWN" && it.status != "INVALID" }.sortedBy { it.checkedAt }.flatMap { row ->
            val cents = if (market) (if ((row.offers ?: 0) > 0) row.priceCents ?: 0 else 0) else if (row.status == "BUYS") row.priceCents ?: 0 else 0
            listOfNotNull(PriceSteps.Point(row.checkedAt, cents), row.confirmedAt?.let { PriceSteps.Point(it, cents) })
        }.sortedBy { it.at }
        val named = (direct.lastOrNull() ?: rows.last())
        PriceSeries(source, if (source == CheckHistory.SOURCE_BOOKLOOKER) "booklooker" else if (source == "buono") "BUONO" else if (source == CheckHistory.SOURCE_EBAY) "eBay" else if (market) "Kleinanzeigen" else named.buyer ?: de.buchradar.app.network.Buyers.label(source), points, dashed = market)
    }.sortedBy { it.label.lowercase() }
    return listOf(momox) + others
}

/**
 * Step chart of every source over time (buyers solid, marketplaces dashed) with the highest Momox price marked.
 * Chips below switch lines on and off; that is only a view, the best price elsewhere does not depend on it.
 */
@Composable
fun PriceChart(series: List<PriceSeries>, hidden: Set<String>, onHidden: (Set<String>) -> Unit) {
    // History is kept up to 3 years (200 changes per source); the chart shows the last year unless "Alles" is chosen.
    if (series.flatMap { it.points }.map { it.at }.distinct().size < 2) return
    var everything by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    val yearAgo = System.currentTimeMillis() - 365L * 86_400_000L
    val older = series.any { s -> s.points.any { it.at < yearAgo } }
    val withData = (if (everything || !older) series else series.map { s -> s.copy(points = PriceWindow.from(s.points, yearAgo)) })
        .filter { it.points.isNotEmpty() }
    val palette = listOf(MaterialTheme.colorScheme.primary, LocalStatusColors.current.success, Color(0xFF7E57C2), Color(0xFFD84315),
        Color(0xFF0288D1), Color(0xFF6D4C41), LocalStatusColors.current.caution)
    val colors = withData.associate { s -> s.id to de.buchradar.app.ui.BuyerColors.of(s.id) }
    val visible = withData.filter { it.id !in hidden }
    val all = withData.flatMap { it.points }
    val now = System.currentTimeMillis()
    val start = all.minOf { it.at }
    val maxCents = maxOf(1, all.maxOf { it.cents })
    val best = withData.firstOrNull { it.id == "momox" }?.points?.maxByOrNull { it.cents }?.takeIf { it.cents > 0 }
    val gold = LocalStatusColors.current.caution
    val grid = MaterialTheme.colorScheme.outlineVariant
    val day = SimpleDateFormat("dd.MM.", Locale.GERMANY)
    val euro: (Int) -> String = { de.buchradar.app.network.Booklooker.euro(it) }
    val summary = "Preisverlauf seit ${day.format(Date(start))}: " + visible.joinToString { it.label } +
        (best?.let { ". Höchster Momox-Preis ${euro(it.cents)} am ${day.format(Date(it.at))}" } ?: "")
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(euro(maxCents), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Canvas(Modifier.fillMaxWidth().height(140.dp).semantics { contentDescription = summary }) {
            fun x(at: Long) = if (now == start) 0f else (at - start).toFloat() / (now - start) * size.width
            fun y(cents: Int) = size.height - cents.toFloat() / maxCents * size.height * 0.9f
            drawLine(grid, Offset(0f, size.height), Offset(size.width, size.height), strokeWidth = 2f)
            drawLine(grid, Offset(0f, y(maxCents)), Offset(size.width, y(maxCents)), strokeWidth = 1f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f)))
            visible.forEach { s ->
                val color = colors.getValue(s.id)
                val effect = if (s.dashed) PathEffect.dashPathEffect(floatArrayOf(14f, 10f)) else null
                s.points.zipWithNext().forEach { (a, b) ->
                    drawLine(color, Offset(x(a.at), y(a.cents)), Offset(x(b.at), y(a.cents)), strokeWidth = 5f, pathEffect = effect)
                    drawLine(color, Offset(x(b.at), y(a.cents)), Offset(x(b.at), y(b.cents)), strokeWidth = 5f, pathEffect = effect)
                }
                val last = s.points.last()
                drawLine(color, Offset(x(last.at), y(last.cents)), Offset(size.width, y(last.cents)), strokeWidth = 5f, pathEffect = effect)
            }
            if ("momox" !in hidden) best?.let { drawCircle(gold, radius = 10f, center = Offset(x(it.at), y(it.cents))) }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(day.format(Date(start)), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("heute", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            // "Alle" and the time span sit in the chip row, so the chips stay right below the chart.
            // All on: filled with a check; some: outlined with "–"; none: outlined. Tapping: some/none → all, all → none.
            val allShown = withData.none { it.id in hidden }
            val noneShown = withData.all { it.id in hidden }
            androidx.compose.material3.FilterChip(selected = allShown, onClick = { onHidden(if (allShown) withData.map { it.id }.toSet() else emptySet()) },
                label = { Text("Alle") }, modifier = Modifier.heightIn(min = 40.dp),
                leadingIcon = { Text(when { allShown -> "✓"; noneShown -> ""; else -> "–" }, style = MaterialTheme.typography.labelLarge) })
            withData.forEach { s ->
                val on = s.id !in hidden
                androidx.compose.material3.FilterChip(selected = on, onClick = { onHidden(if (on) hidden + s.id else hidden - s.id) },
                    label = { Text(if (s.dashed) "${s.label} (Angebote)" else s.label) }, modifier = Modifier.heightIn(min = 40.dp),
                    leadingIcon = { Box(Modifier.size(12.dp).clip(androidx.compose.foundation.shape.CircleShape).background(colors.getValue(s.id))) })
            }
            if (older) androidx.compose.material3.FilterChip(selected = everything, onClick = { everything = !everything },
                label = { Text("Ganzer Zeitraum") }, modifier = Modifier.heightIn(min = 40.dp))
        }
        best?.let { Text("Punkt: höchster Momox-Preis ${euro(it.cents)} am ${day.format(Date(it.at))}. Gestrichelt: Angebotspreise.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

/** Cuts a step series to a window: the last value before [from] continues from the window start. */
object PriceWindow {
    fun from(points: List<PriceSteps.Point>, from: Long): List<PriceSteps.Point> {
        val before = points.lastOrNull { it.at < from }
        return listOfNotNull(before?.copy(at = from)) + points.filter { it.at >= from }
    }
}
