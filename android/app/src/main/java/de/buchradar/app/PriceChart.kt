package de.buchradar.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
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

/**
 * Small step chart of the Momox price, with the best price marked, and the best other buyer as dashed line.
 * Only drawn with at least two points in time.
 */
@Composable
fun PriceChart(momoxRows: List<CheckHistory>, buyerRows: List<CheckHistory>) {
    val momox = PriceSteps.momox(momoxRows)
    if (momox.map { it.at }.distinct().size < 2) return
    val other = PriceSteps.bestOther(buyerRows)
    val now = System.currentTimeMillis()
    val start = (momox + other).minOf { it.at }
    val maxCents = maxOf(1, (momox + other).maxOf { it.cents })
    val best = momox.maxByOrNull { it.cents }?.takeIf { it.cents > 0 }
    val lineColor = MaterialTheme.colorScheme.primary
    val otherColor = LocalStatusColors.current.success
    val gold = LocalStatusColors.current.caution
    val grid = MaterialTheme.colorScheme.outlineVariant
    val day = SimpleDateFormat("dd.MM.", Locale.GERMANY)
    val euro: (Int) -> String = { de.buchradar.app.network.Booklooker.euro(it) }
    val summary = "Preisverlauf Momox seit ${day.format(Date(start))}" + (best?.let { ", höchster Preis ${euro(it.cents)} am ${day.format(Date(it.at))}" } ?: "")
    Column(Modifier.fillMaxWidth().semantics { contentDescription = summary }, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(euro(maxCents), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Canvas(Modifier.fillMaxWidth().height(120.dp)) {
            fun x(at: Long) = if (now == start) 0f else (at - start).toFloat() / (now - start) * size.width
            fun y(cents: Int) = size.height - cents.toFloat() / maxCents * size.height * 0.9f
            drawLine(grid, Offset(0f, size.height), Offset(size.width, size.height), strokeWidth = 2f)
            drawLine(grid, Offset(0f, y(maxCents)), Offset(size.width, y(maxCents)), strokeWidth = 1f,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f)))
            fun steps(points: List<PriceSteps.Point>, color: Color, dashed: Boolean) {
                if (points.isEmpty()) return
                val effect = if (dashed) PathEffect.dashPathEffect(floatArrayOf(14f, 10f)) else null
                points.zipWithNext().forEach { (a, b) ->
                    drawLine(color, Offset(x(a.at), y(a.cents)), Offset(x(b.at), y(a.cents)), strokeWidth = 5f, pathEffect = effect)
                    drawLine(color, Offset(x(b.at), y(a.cents)), Offset(x(b.at), y(b.cents)), strokeWidth = 5f, pathEffect = effect)
                }
                val last = points.last()
                drawLine(color, Offset(x(last.at), y(last.cents)), Offset(size.width, y(last.cents)), strokeWidth = 5f, pathEffect = effect)
            }
            steps(other, otherColor, dashed = true)
            steps(momox, lineColor, dashed = false)
            best?.let { drawCircle(gold, radius = 10f, center = Offset(x(it.at), y(it.cents))) }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(day.format(Date(start)), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("heute", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text("Durchgezogen: Momox" + (if (other.isNotEmpty()) " · gestrichelt: bester anderer Ankäufer" else "") +
            (best?.let { " · Punkt: höchster Preis ${euro(it.cents)} am ${day.format(Date(it.at))}" } ?: ""),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
