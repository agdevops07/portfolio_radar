package com.portfolioradar.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs

private val palette = listOf(
    Color(0xFF3B82F6), Color(0xFF8B5CF6), Color(0xFF14B8A6), Color(0xFFF59E0B), Color(0xFFEC4899),
    Color(0xFF06B6D4), Color(0xFF84CC16), Color(0xFFF97316), Color(0xFF94A3B8)
)

private class Holding(
    val ticker: String, val value: Double, val gain: Double, val gainPercent: Double,
    val day: Double, val dayPercent: Double, val cap: Double, val sector: String
)

private fun sizeName(cap: Double) = when {
    cap.isNaN() || cap <= 0 -> "Unknown"
    cap >= 5e11 -> "Large (50k Cr+)"
    cap >= 1.5e11 -> "Mid (15k–50k Cr)"
    cap >= 5e9 -> "Small (500–15k Cr)"
    else -> "Micro (<500 Cr)"
}

/** Charts and a table for the holdings currently filtered on the Portfolio screen. */
@Composable
fun PortfolioInsights(rows: List<Position>, quotes: Map<String, Quote>, lots: List<Lot>) {
    var split by rememberSaveable { mutableStateOf("Stock") }
    var period by rememberSaveable { mutableStateOf("Today") }
    var sort by rememberSaveable { mutableStateOf(1) }
    var descending by rememberSaveable { mutableStateOf(true) }
    var profiles by remember { mutableStateOf<Map<String, Pair<Double, String>>>(emptyMap()) }
    var failed by remember { mutableStateOf(false) }

    val tickers = rows.map { it.ticker }
    LaunchedEffect(tickers) {
        val result = runCatching { MarketData.profiles(tickers) }
        failed = result.isFailure
        result.getOrNull()?.let { profiles = it }
    }

    val holdings = rows.mapNotNull { p ->
        val quote = quotes[p.ticker] ?: return@mapNotNull null
        val value = p.quantity * quote.price
        val before = quote.previousClose?.takeIf { it > 0 }
        Holding(
            p.ticker, value, value - p.invested, (value / p.invested - 1) * 100,
            before?.let { p.quantity * (quote.price - it) } ?: 0.0,
            before?.let { (quote.price / it - 1) * 100 } ?: 0.0,
            profiles[p.ticker]?.first ?: Double.NaN,
            profiles[p.ticker]?.second?.ifBlank { null } ?: "Unknown"
        )
    }
    if (holdings.isEmpty()) {
        Text("Waiting for prices…", fontSize = 12.sp, color = TextSecondary)
        return
    }
    val total = holdings.sumOf { it.value }
    val byWeight = holdings.sortedByDescending { it.value }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Fact("Largest holding", "${money(byWeight.first().value / total * 100)}%", Modifier.weight(1f))
            Fact("Top 5 weight", "${money(byWeight.take(5).sumOf { it.value } / total * 100)}%", Modifier.weight(1f))
            Fact("In profit", "${holdings.count { it.gain > 0 }} of ${holdings.size}", Modifier.weight(1f))
        }

        Panel("Today") {
            val moves = holdings.sortedByDescending { it.dayPercent }
            Text("${moves.count { it.dayPercent > 0 }} up · ${moves.count { it.dayPercent < 0 }} down",
                fontSize = 12.sp, color = TextSecondary)
            listOf("Best" to moves.first(), "Worst" to moves.last()).forEach { (label, h) ->
                Row(Modifier.fillMaxWidth().clickable { StockNav.ticker = h.ticker }) {
                    Text("$label  ", fontSize = 12.sp, color = TextSecondary)
                    Text(shortName(h.ticker), fontSize = 12.sp, fontWeight = FontWeight.Bold,
                        color = TextPrimary, modifier = Modifier.weight(1f))
                    Text("${signed(h.dayPercent)}%", fontSize = 12.sp, color = toneOf(h.dayPercent))
                }
            }
        }

        Panel("Profit and loss by stock") {
            Segments(listOf("Today", "Total"), period, { it }) { period = it }
            val today = period == "Today"
            val bars = holdings.sortedByDescending { if (today) it.day else it.gain }
            val largest = bars.maxOf { abs(if (today) it.day else it.gain) }.coerceAtLeast(1.0)
            bars.forEach { h ->
                val amount = if (today) h.day else h.gain
                val percent = if (today) h.dayPercent else h.gainPercent
                ValueBar(shortName(h.ticker), (abs(amount) / largest).toFloat(), toneOf(amount),
                    if (hideAmounts) "${signed(percent)}%" else signedRupees(amount)) { StockNav.ticker = h.ticker }
            }
        }

        Panel("Allocation") {
            val owners = lots.map { it.user }.distinct()
            val choices = listOf("Stock", "Sector", "Size", "Portfolio") +
                    if (owners.size > 1) listOf("User") else emptyList()
            Segments(choices, split, { it }) { split = it }
            fun perLot(name: (Lot) -> String) = lots.groupBy(name).map { (key, group) ->
                key to group.sumOf { it.quantity * (quotes[it.ticker]?.price ?: 0.0) }
            }
            val slices = when (split) {
                "Sector" -> holdings.groupBy { it.sector }.map { (k, v) -> k to v.sumOf { it.value } }
                "Size" -> holdings.groupBy { sizeName(it.cap) }.map { (k, v) -> k to v.sumOf { it.value } }
                "Portfolio" -> perLot { it.holder }
                "User" -> perLot { it.user }
                else -> holdings.map { shortName(it.ticker) to it.value }
            }.sortedByDescending { it.second }
            val shown = if (slices.size <= 9) slices
            else slices.take(8) + ("Others" to slices.drop(8).sumOf { it.second })
            Donut(shown)
            if (failed && (split == "Sector" || split == "Size")) {
                Text("Couldn't load company details.", fontSize = 11.sp, color = Warning)
            }
        }

        val sorted = when (sort) {
            0 -> holdings.sortedBy { it.ticker }
            1 -> holdings.sortedBy { it.value }
            2 -> holdings.sortedBy { it.dayPercent }
            else -> holdings.sortedBy { it.gainPercent }
        }.let { if (descending) it.reversed() else it }
        Column(Modifier.clip(RoundedCornerShape(14.dp)).border(1.dp, Outline, RoundedCornerShape(14.dp))) {
            TableHeader(listOf("Stock", "Value", "Today", "Return"), sort, descending) {
                if (sort == it) descending = !descending else { sort = it; descending = it != 0 }
            }
            sorted.forEach { h ->
                TableRow(
                    listOf(
                        GridCell(shortName(h.ticker), capText(h.cap)),
                        GridCell(masked("₹${whole(h.value)}"), "${money(h.value / total * 100)}%"),
                        GridCell("${signed(h.dayPercent)}%", color = toneOf(h.dayPercent)),
                        GridCell("${signed(h.gainPercent)}%", color = toneOf(h.gainPercent))
                    )
                ) { StockNav.ticker = h.ticker }
            }
        }
    }
}

@Composable
private fun Panel(title: String, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(CardColor).border(1.dp, Outline, shape)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(title, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
        content()
    }
}

@Composable
private fun Fact(label: String, value: String, modifier: Modifier) {
    val shape = RoundedCornerShape(14.dp)
    Column(modifier.clip(shape).background(CardColor).border(1.dp, Outline, shape).padding(10.dp)) {
        Text(label, fontSize = 10.5.sp, color = TextSecondary, maxLines = 1)
        Text(value, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = TextPrimary, maxLines = 1)
    }
}

@Composable
private fun Donut(slices: List<Pair<String, Double>>) {
    val total = slices.sumOf { it.second }
    if (total <= 0) return
    Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(160.dp)) {
            var start = -90f
            slices.forEachIndexed { i, slice ->
                val sweep = (slice.second / total * 360).toFloat()
                drawArc(
                    palette[i % palette.size], start, sweep, useCenter = false,
                    style = Stroke(width = 28.dp.toPx())
                )
                start += sweep
            }
        }
        Text("${slices.size} parts", fontSize = 12.sp, color = TextSecondary)
    }
    slices.forEachIndexed { i, slice ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(9.dp).clip(CircleShape).background(palette[i % palette.size]))
            Text("  ${slice.first}", fontSize = 12.sp, color = TextPrimary, maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Text(masked("₹${whole(slice.second)}"), fontSize = 12.sp, color = TextSecondary)
            Text("${money(slice.second / total * 100)}%", fontSize = 12.sp, color = TextPrimary,
                textAlign = TextAlign.End, modifier = Modifier.width(56.dp))
        }
    }
}

@Composable
private fun ValueBar(name: String, fraction: Float, color: Color, value: String, onClick: () -> Unit) {
    Row(Modifier.clickable(onClick = onClick), verticalAlignment = Alignment.CenterVertically) {
        Text(name, fontSize = 11.sp, color = TextPrimary, maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.width(84.dp))
        Box(Modifier.weight(1f).height(12.dp)) {
            Box(Modifier.fillMaxWidth(fraction.coerceIn(0.01f, 1f)).fillMaxHeight()
                .clip(RoundedCornerShape(4.dp)).background(color))
        }
        Text(value, fontSize = 11.sp, color = color, textAlign = TextAlign.End, maxLines = 1,
            modifier = Modifier.width(80.dp))
    }
}