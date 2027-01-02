package com.portfolioradar.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToInt

private enum class Span(val label: String, val sessions: Int) {
    DAY("1D", 0), WEEK("5D", 6), MONTH("1M", 22), QUARTER("3M", 66), HALF("6M", 126), YEAR("1Y", 252),
    TWO_YEARS("2Y", 504), THREE_YEARS("3Y", 756), FIVE_YEARS("5Y", 1260)
}

/** Indices the portfolio can be compared with, by Yahoo symbol. */
private enum class Benchmark(val label: String, val symbol: String, val color: Color) {
    NIFTY_50("Nifty 50", "^NSEI", Color(0xFF8B5CF6)),
    SENSEX("Sensex", "^BSESN", Color(0xFFF59E0B)),
    NEXT_50("Nifty Next 50", "^NSMIDCP", Color(0xFF06B6D4)),
    NIFTY_500("Nifty 500", "^CRSLDX", Color(0xFFEC4899)),
    MIDCAP("Midcap 100", "NIFTY_MIDCAP_100.NS", Color(0xFF84CC16)),
    SMALLCAP("Smallcap 100", "^CNXSC", Color(0xFFF97316)),
    SMALL_250("Smallcap 250", "NIFTYSMLCAP250.NS", Color(0xFFEF4444)),
    MICRO_250("Microcap 250", "NIFTY_MICROCAP250.NS", Color(0xFFEAB308)),
    BANK("Nifty Bank", "^NSEBANK", Color(0xFF14B8A6)),
    IT("Nifty IT", "^CNXIT", Color(0xFF94A3B8))
}

internal val BenchmarkColor: Color get() = if (darkMode) Color(0xFFA78BFA) else Color(0xFF7C3AED)

private class Overlay(val symbol: String, val label: String, val values: List<Double>, val color: Color) {
    val change get() = (values.last() / values.first() - 1) * 100
}

private class ChartData(
    val values: List<Double> = emptyList(),
    val sma50: List<Double> = emptyList(),
    val sma200: List<Double> = emptyList(),
    val overlays: List<Overlay> = emptyList(),
    val note: String = "",
    val labels: List<String> = emptyList()
)

/** Aligns a benchmark series to `times` and scales it to start at `baseline`. */
internal fun alignNormalizedOverlay(
    times: List<Long>,
    baseline: Double,
    indexPoints: Map<Long, Double>
): List<Double> {
    if (times.size < 2 || !baseline.isFinite() || baseline <= 0.0 || indexPoints.isEmpty()) {
        return emptyList()
    }
    val sorted = indexPoints.entries.sortedBy { it.key }
    val firstMatch = sorted.lastOrNull { it.key <= times.first() } ?: sorted.first()
    val startIndex = firstMatch.value
    if (!startIndex.isFinite() || startIndex <= 0.0) return emptyList()

    var i = 0
    var current = startIndex
    val scaled = ArrayList<Double>(times.size)
    for (time in times) {
        while (i < sorted.size && sorted[i].key <= time) {
            current = sorted[i].value
            i++
        }
        scaled += baseline * (current / startIndex)
    }
    return scaled
}

private fun label(pattern: String, millis: Long, zone: String = "Asia/Kolkata"): String =
    SimpleDateFormat(pattern, Locale.US)
        .apply { timeZone = TimeZone.getTimeZone(zone) }
        .format(Date(millis))

/** The close of the session before the one containing `time`. */
private suspend fun previousClose(ticker: String, time: Long): Double? =
    // The quote only if it is from that same day; otherwise history.
    QuoteStore.quotes[ticker]?.takeIf { it.day == istDay(time) }?.previousClose ?: runCatching {
        History.daily(ticker).bars.lastOrNull { it.day < istDay(time) }?.close
    }.getOrNull()

private fun istDay(time: Long): Long = (time + 19_800_000) / 86_400_000

private fun picked(picks: String) = Benchmark.values().filter { it.name in picks.split(",") }

/**
 * An index on the same time keys as the chart: five-minute steps for 1D (0 is the previous
 * close), otherwise days. Fetched from Yahoo directly. Empty rather than wrong.
 */
private suspend fun indexPoints(symbol: String, span: Span, session: Long?): Map<Long, Double> {
    if (span != Span.DAY) {
        val long = runCatching { YahooFinance.longHistory(symbol) }.getOrDefault(emptyMap())
        val usual = runCatching { History.daily(symbol).bars.associate { it.day to it.close } }
            .getOrDefault(emptyMap())
        return (usual + long).toSortedMap()
    }
    val quote = YahooFinance.fetchAll(listOf(symbol)).quotes[symbol]
    val previous = quote?.takeIf { it.day == session }?.previousClose ?: return emptyMap()
    val ticks = runCatching { YahooFinance.intraday(symbol) }.getOrDefault(emptyList())
        .filter { istDay(it.first) == session }
    if (ticks.isEmpty()) return emptyMap()
    return ticks.associate { it.first / 300_000 to it.second } + (0L to previous)
}

/** The selected indices scaled to start where the chart starts. */
private fun overlaysFor(
    selected: List<Benchmark>, span: Span, times: List<Long>, base: Double,
    points: Map<String, Map<Long, Double>>
): List<Overlay> = selected.mapNotNull { index ->
    val own = points[index.symbol].orEmpty()
    // History that begins after the chart does would be drawn as a false flat line.
    val covers = span == Span.DAY ||
            (own.isNotEmpty() && times.isNotEmpty() && own.keys.minOf { it } <= times.first() + 7)
    val line = if (covers) alignNormalizedOverlay(times, base, own) else emptyList()
    if (line.isEmpty()) null else Overlay(index.symbol, index.label, line, index.color)
}

/** A menu that stays open so that several indices can be ticked. */
@Composable
private fun CompareMenu(selected: List<Benchmark>, onPicks: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        val title = when (selected.size) {
            0 -> "Compare ▾"
            1 -> "vs ${selected[0].label} ▾"
            else -> "vs ${selected.size} indices ▾"
        }
        Pill(title, selected.isNotEmpty()) { open = true }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            Benchmark.values().forEach { index ->
                val on = index in selected
                DropdownMenuItem(
                    text = { Text((if (on) "✓  " else "     ") + index.label, color = if (on) index.color else TextPrimary) },
                    onClick = {
                        val next = if (on) selected - index else selected + index
                        onPicks(next.joinToString(",") { it.name })
                    }
                )
            }
            DropdownMenuItem(text = { Text("Clear all") }, onClick = { onPicks(""); open = false })
        }
    }
}

/** Each line's change over the period, and any index that had nothing to show. */
@Composable
private fun CompareLegend(name: String, data: ChartData, selected: List<Benchmark>) {
    if (selected.isEmpty() || data.values.size < 2) return
    val own = (data.values.last() / data.values.first() - 1) * 100
    val entries = listOf("$name (${signed(own)}%)" to if (own >= 0) Positive else Negative) +
            data.overlays.map { "${it.label} (${signed(it.change)}%)" to it.color }
    entries.chunked(2).forEach { pair ->
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            pair.forEach { LegendItem(it.first, it.second) }
        }
    }
    val empty = selected.filter { index -> data.overlays.none { it.symbol == index.symbol } }
    if (empty.isNotEmpty()) Text(
        "Not enough data for this period: ${empty.joinToString { it.label }}",
        fontSize = 11.sp, color = TextSecondary
    )
}

/**
 * Daily closes by day, oldest first. History is the main source (it uses Upstox for SME
 * stocks); beyond 1Y, Yahoo only adds the days History doesn't have.
 */
private suspend fun closesFor(ticker: String, span: Span): Map<Long, Double> {
    val usual = runCatching { History.daily(ticker).bars.associate { it.day to it.close } }
    if (span.sessions <= Span.YEAR.sessions) return usual.getOrThrow()
    val longer = runCatching { YahooFinance.longHistory(ticker) }.getOrDefault(emptyMap())
    // For SME stocks Yahoo may return only today, so it must never replace History.
    val all = longer + usual.getOrDefault(emptyMap())
    if (all.isEmpty()) usual.getOrThrow()
    return all.toSortedMap()
}

@Composable
private fun SpanPicker(selected: Span, spans: List<Span> = Span.values().toList(), onSelect: (Span) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(InsetColor)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        spans.forEach { span ->
            val active = selected == span
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (active) CardColor else Color.Transparent)
                    .then(
                        if (active) Modifier.border(1.dp, Outline, RoundedCornerShape(8.dp))
                        else Modifier
                    )
                    .clickable { onSelect(span) }
                    .padding(vertical = 6.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    span.label,
                    fontSize = 12.sp,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (active) Accent else TextSecondary,
                    maxLines = 1
                )
            }
        }
    }
}

/** Line chart with price and time axes. Tap or drag sideways to read any point. */
@Composable
private fun LineChart(data: ChartData) {
    if (data.values.size < 2) {
        Text(data.note.ifEmpty { "Loading chart…" }, fontSize = 12.sp, color = TextSecondary)
        return
    }
    var picked by remember(data) { mutableStateOf<Int?>(null) }
    val overlays = data.overlays.filter { it.values.size == data.values.size && it.values.first() > 0.0 }
    val all = data.values +
            (data.sma50 + data.sma200).filter { it.isFinite() } +
            overlays.flatMap { it.values }.filter { it.isFinite() }
    val low = all.minOrNull()!!
    val high = all.maxOrNull()!!
    val range = if (high > low) high - low else 1.0
    val change = (data.values.last() / data.values.first() - 1) * 100
    val lineColor = if (change >= 0) Positive else Negative
    val last = data.values.size - 1
    val at = picked?.coerceIn(0, last)
    val tabular = TextStyle(fontFeatureSettings = TABULAR_NUMS)

    if (at == null) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                "₹${money(data.values.last())}",
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                color = TextPrimary,
                style = tabular
            )
            Text(
                "${signed(change)}%",
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(lineColor.copy(alpha = 0.14f))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = lineColor,
                style = tabular
            )
            // The lead over an index is only unambiguous with one selected.
            overlays.singleOrNull()?.let {
                val alpha = change - it.change
                Text(
                    "${signed(alpha)}% vs ${it.label}",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = toneOf(alpha),
                    style = tabular
                )
            }
        }
    } else {
        Text(
            "${data.labels.getOrElse(at) { "" }}  ·  ₹${money(data.values[at])}",
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            color = TextPrimary,
            style = tabular
        )
        val move = (data.values[at] / data.values.first() - 1) * 100
        val extras = listOfNotNull(
            data.sma50.getOrNull(at)?.takeIf { it.isFinite() }?.let { "50D ₹${money(it)}" },
            data.sma200.getOrNull(at)?.takeIf { it.isFinite() }?.let { "200D ₹${money(it)}" },
            *overlays.map {
                "${it.label} ${signed((it.values[at] / it.values.first() - 1) * 100)}%"
            }.toTypedArray()
        ).joinToString("   ")
        Text(
            "${signed(move)}% from start" + if (extras.isNotEmpty()) "   $extras" else "",
            fontSize = 11.sp,
            color = TextSecondary,
            style = tabular
        )
    }

    Row(Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.width(58.dp).height(130.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            for (step in 3 downTo 0) {
                Text(
                    "₹${whole(low + range * step / 3)}",
                    fontSize = 10.sp,
                    color = TextSecondary,
                    maxLines = 1,
                    style = tabular
                )
            }
        }
        fun index(x: Float, width: Int) = (x / width * last).roundToInt().coerceIn(0, last)
        Canvas(
            Modifier
                .weight(1f)
                .height(130.dp)
                .pointerInput(data) {
                    detectTapGestures { picked = index(it.x, size.width) }
                }
                .pointerInput(data) {
                    detectHorizontalDragGestures { event, _ ->
                        picked = index(event.position.x, size.width)
                    }
                }
        ) {
            val inset = 8.dp.toPx()
            val dash = PathEffect.dashPathEffect(floatArrayOf(6f, 6f), 0f)
            val overlayDash = PathEffect.dashPathEffect(floatArrayOf(10f, 7f), 0f)
            fun x(i: Int) = size.width * i / last
            fun y(v: Double) =
                inset + ((size.height - 2 * inset) * (1 - (v - low) / range)).toFloat()
            for (step in 0..3) {
                val level = y(low + range * step / 3)
                drawLine(Outline.copy(alpha = 0.8f), Offset(0f, level), Offset(size.width, level), pathEffect = dash)
            }
            fun line(values: List<Double>): Path {
                val path = Path()
                var started = false
                values.forEachIndexed { i, v ->
                    if (v.isFinite()) {
                        if (started) path.lineTo(x(i), y(v)) else path.moveTo(x(i), y(v))
                        started = true
                    }
                }
                return path
            }
            val area = line(data.values).apply {
                lineTo(size.width, size.height)
                lineTo(0f, size.height)
                close()
            }
            drawPath(
                area,
                Brush.verticalGradient(
                    colors = listOf(lineColor.copy(alpha = 0.22f), lineColor.copy(alpha = 0.0f)),
                    startY = 0f,
                    endY = size.height
                )
            )
            drawPath(line(data.sma200), Warning.copy(alpha = 0.85f), style = Stroke(1.2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            drawPath(line(data.sma50), Accent.copy(alpha = 0.9f), style = Stroke(1.2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            overlays.forEach {
                drawPath(
                    line(it.values),
                    it.color.copy(alpha = 0.9f),
                    style = Stroke(1.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round, pathEffect = overlayDash)
                )
            }
            drawPath(line(data.values), lineColor, style = Stroke(2.2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            if (at != null) {
                val px = x(at)
                val py = y(data.values[at])
                drawLine(TextSecondary.copy(alpha = 0.7f), Offset(px, 0f), Offset(px, size.height), strokeWidth = 1.dp.toPx(), pathEffect = dash)
                overlays.forEach {
                    if (it.values[at].isFinite()) drawCircle(it.color, 3.5.dp.toPx(), Offset(px, y(it.values[at])))
                }
                drawCircle(lineColor.copy(alpha = 0.25f), 8.dp.toPx(), Offset(px, py))
                drawCircle(CardColor, 4.5.dp.toPx(), Offset(px, py))
                drawCircle(lineColor, 4.5.dp.toPx(), Offset(px, py), style = Stroke(2.dp.toPx()))
            }
        }
    }
    if (data.labels.size == data.values.size) {
        Row(
            Modifier.fillMaxWidth().padding(start = 58.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            listOf(0, last / 2, last).forEach {
                Text(data.labels[it], fontSize = 10.sp, color = TextSecondary, style = tabular)
            }
        }
    }
    if (data.note.isNotEmpty()) Text(data.note, fontSize = 11.sp, color = Warning)
}

/** Price chart for one stock, with 50 and 200 day averages on the longer periods. */
@Composable
fun StockChart(symbol: String) {
    val ticker = HoldingsStore.lots.map { it.ticker }
        .firstOrNull { it.removeSuffix(".NS").removeSuffix("-SM") == symbol }
        ?: StockNav.ticker ?: if ('.' in symbol) symbol else "$symbol.NS"
    var span by remember(symbol) { mutableStateOf(Span.DAY) }
    var data by remember { mutableStateOf(ChartData()) }
    var picks by rememberSaveable { mutableStateOf("") }
    val selected = picked(picks)

    LaunchedEffect(ticker, span, picks) {
        data = ChartData()
        var times = emptyList<Long>()
        data = try {
            if (span == Span.DAY) {
                val ticks = History.intraday(ticker)
                val previous = ticks.firstOrNull()?.let { previousClose(ticker, it.time) }
                times = listOfNotNull(previous?.let { 0L }) + ticks.map { it.time / 300_000 }
                ChartData(
                    listOfNotNull(previous) + ticks.map { it.price },
                    note = if (ticks.isEmpty()) "No intraday data" else "",
                    labels = listOfNotNull(previous?.let { "Prev close" }) +
                            ticks.map { label("HH:mm", it.time) }
                )
            } else {
                val history = closesFor(ticker, span).toList()
                val close = history.map { it.second }
                val start = maxOf(close.size - span.sessions, 0)
                fun average(n: Int) =
                    if (span.sessions < Span.MONTH.sessions) emptyList() else (start until close.size).map { Indicators.sma(close, n, close.size - 1 - it) }
                times = history.drop(start).map { it.first }
                ChartData(
                    close.drop(start), average(50), average(200),
                    labels = history.drop(start).map { label("d MMM yy", it.first * 86_400_000, "UTC") }
                )
            }
        } catch (e: Exception) {
            ChartData(note = "Chart unavailable: ${e.message}")
        }
        // The price shows first; the indices are added when they arrive.
        val shown = data
        if (selected.isNotEmpty() && shown.values.size >= 2) {
            val session = times.lastOrNull()?.let { if (span == Span.DAY) istDay(it * 300_000) else it }
            val points = coroutineScope {
                selected.map { async { it.symbol to indexPoints(it.symbol, span, session) } }.awaitAll()
            }.toMap()
            data = ChartData(
                shown.values, shown.sma50, shown.sma200,
                overlaysFor(selected, span, times, shown.values.first(), points),
                shown.note, shown.labels
            )
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        CompareMenu(selected) { picks = it }
        SpanPicker(span) { span = it }
        LineChart(data)
        CompareLegend(symbol, data, selected)
        if (span.sessions >= Span.MONTH.sessions) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                LegendItem("50D SMA", Accent)
                LegendItem("200D SMA", Warning)
            }
        }
    }
}

@Composable
private fun LegendItem(text: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Box(
            Modifier
                .width(12.dp)
                .height(2.5.dp)
                .clip(RoundedCornerShape(50))
                .background(color)
        )
        Text(text, fontSize = 11.sp, color = TextSecondary)
    }
}

/** Value of the shares held now, at past prices, with optional Nifty 50 normalized overlay. */
@Composable
fun PortfolioChart(rows: List<Position>) {
    var span by remember { mutableStateOf(Span.DAY) }
    // Saved as names, because a set can't be saved directly.
    var picks by rememberSaveable { mutableStateOf(Benchmark.NIFTY_50.name) }
    val selected = picked(picks)
    val symbols = selected.map { it.symbol }
    var loaded by remember { mutableStateOf(ChartData()) }
    val held = rows.map { it.ticker to it.quantity }.sortedBy { it.first }

    // Fetched by the chart itself, so a saved or old index quote is never shown.
    var indexQuotes by remember { mutableStateOf(mapOf<String, Quote>()) }
    LaunchedEffect(symbols, span, QuoteStore.quotes.toMap()) {
        if (symbols.isNotEmpty() && span == Span.DAY) {
            indexQuotes = indexQuotes + YahooFinance.fetchAll(symbols).quotes
        }
    }

    val indexDays = symbols.map { indexQuotes[it]?.previousClose to indexQuotes[it]?.day }
    LaunchedEffect(held, span, symbols, indexDays) {
        loaded = ChartData()
        var results = coroutineScope {
            val holdingsDeferred = held.map { (ticker, quantity) ->
                async {
                    val points = runCatching {
                        if (span == Span.DAY) {
                            emptyMap<Long, Double>()
                        } else {
                            closesFor(ticker, span)
                        }
                    }.getOrDefault(emptyMap())
                    Triple(ticker, quantity, points.toSortedMap())
                }
            }
            holdingsDeferred.awaitAll()
        }
        var indexData = emptyMap<String, Map<Long, Double>>()
        if (span == Span.DAY) {
            val names = held.map { it.first }
            val ticks = coroutineScope {
                names.map { name ->
                    async { name to runCatching { History.intraday(name) }.getOrDefault(emptyList()) }
                }.awaitAll()
            }.toMap()
            // One session only: a stock that hasn't traded in it stays at its previous close.
            val session = ticks.values.mapNotNull { it.lastOrNull()?.time }.maxOfOrNull { istDay(it) }
            suspend fun points(name: String): Map<Long, Double> {
                val own = ticks[name].orEmpty()
                val today = own.filter { istDay(it.time) == session }
                // Five-minute steps, so both data sources line up.
                val map = today.associate { it.time / 300_000 to it.price }.toMutableMap()
                val previous = when {
                    today.isNotEmpty() -> previousClose(name, today.first().time)
                    else -> QuoteStore.quotes[name]?.previousClose ?: own.lastOrNull()?.price
                }
                if (previous != null) map[0L] = previous
                return map
            }
            results = held.map { (ticker, quantity) -> Triple(ticker, quantity, points(ticker).toSortedMap()) }
            indexData = symbols.associateWith { indexPoints(it, span, session) }
        }
        if (span != Span.DAY) indexData = symbols.associateWith { indexPoints(it, span, null) }
        val usable = results.filter { it.third.isNotEmpty() }
        var times = usable.flatMap { it.third.keys }.distinct().sorted()
        if (span != Span.DAY) times = times.takeLast(span.sessions)
        val values = DoubleArray(times.size)
        usable.forEach { (_, quantity, points) ->
            val entries = points.entries.toList()
            var i = 0
            var price = entries.first().value
            times.forEachIndexed { n, time ->
                while (i < entries.size && entries[i].key <= time) {
                    price = entries[i].value
                    i++
                }
                values[n] += quantity * price
            }
        }
        val valueList = values.toList()
        val overlays = if (valueList.size < 2) emptyList() else
            overlaysFor(selected, span, times, valueList.first(), indexData)
        val missing = results.filter { it.third.isEmpty() }.map { it.first }
        loaded = ChartData(
            values = valueList,
            overlays = overlays,
            labels = times.map {
                if (span == Span.DAY) {
                    if (it == 0L) "Prev close" else label("HH:mm", it * 300_000)
                } else {
                    label("d MMM yy", it * 86_400_000, "UTC")
                }
            },
            note = if (missing.isEmpty()) {
                if (values.size < 2) "No chart data" else ""
            } else {
                "Left out (no data): ${missing.joinToString()}"
            }
        )
    }

    // On 1D the line ends at the live prices, so it agrees with the day change above it.
    val data = if (span == Span.DAY) atLivePrices(loaded, held, indexQuotes) else loaded

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(CardColor)
            .border(1.dp, Outline, RoundedCornerShape(16.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                "Portfolio value",
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = TextSecondary
            )
            CompareMenu(selected) { picks = it }
        }
        SpanPicker(span, Span.values().filter { it.sessions <= Span.YEAR.sessions }) { span = it }
        LineChart(data)
        CompareLegend("Portfolio", data, selected)
    }
}

private fun atLivePrices(data: ChartData, held: List<Pair<String, Int>>, indexQuotes: Map<String, Quote>): ChartData {
    if (data.values.size < 2) return data
    val quotes = QuoteStore.quotes
    val values = if (held.all { it.first in quotes }) {
        data.values.dropLast(1) + held.sumOf { it.second * quotes.getValue(it.first).price }
    } else {
        data.values
    }
    // Each index ends at its own day change, whether or not every holding has a price.
    val overlays = data.overlays.map {
        val quote = indexQuotes[it.symbol]
        val previous = quote?.previousClose
        if (quote == null || previous == null) it else
            Overlay(it.symbol, it.label, it.values.dropLast(1) + it.values.first() * quote.price / previous, it.color)
    }
    return ChartData(values = values, overlays = overlays, note = data.note, labels = data.labels)
}

private enum class DetailTab(val label: String) {
    CHART("Chart"),
    RATIOS("Ratios"),
    EVENTS("Events"),
    NEWS("News")
}

/** Segmented detail tabs inside expanded stock cards so Events/News lazy-load on tap. */
@Composable
internal fun StockDetailsTabs(
    ticker: String,
    symbol: String,
    companyName: String = "",
    heldQty: Int = 0
) {
    var selected by rememberSaveable(ticker) { mutableStateOf(DetailTab.CHART) }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(InsetColor)
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            DetailTab.values().forEach { tab ->
                val active = selected == tab
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (active) CardColor else Color.Transparent)
                        .then(
                            if (active) Modifier.border(1.dp, Outline, RoundedCornerShape(8.dp))
                            else Modifier
                        )
                        .clickable { selected = tab }
                        .padding(vertical = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        tab.label,
                        fontSize = 11.5.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (active) Accent else TextSecondary,
                        maxLines = 1
                    )
                }
            }
        }
        when (selected) {
            DetailTab.CHART -> StockChart(symbol)
            DetailTab.RATIOS -> FundamentalsCard(symbol)
            DetailTab.EVENTS -> EventsCard(ticker, heldQty)
            DetailTab.NEWS -> NewsCard(symbol, companyName)
        }
    }
}

/** P/E and other ratios from Screener.in. */
@Composable
fun FundamentalsCard(symbol: String) {
    val ticker = HoldingsStore.lots.map { it.ticker }
        .firstOrNull { it.removeSuffix(".NS").removeSuffix("-SM") == symbol } ?: "$symbol.NS"
    var ratios by remember(ticker) { mutableStateOf(emptyList<Pair<String, String>>()) }
    var message by remember(ticker) { mutableStateOf("Loading fundamentals…") }

    LaunchedEffect(ticker) {
        try {
            ratios = Fundamentals.load(ticker)
            message = ""
        } catch (e: Exception) {
            message = "Fundamentals unavailable: ${e.message}"
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Fundamentals · Screener.in", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = TextSecondary)
        if (message.isNotEmpty()) Text(message, fontSize = 12.sp, color = TextSecondary)
        ratios.chunked(2).forEach { pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                pair.forEach { (name, value) ->
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(InsetColor)
                            .padding(horizontal = 10.dp, vertical = 7.dp)
                    ) {
                        Text(name, fontSize = 10.sp, color = TextSecondary, maxLines = 1)
                        Text(
                            value,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = TextPrimary,
                            style = TextStyle(fontFeatureSettings = TABULAR_NUMS),
                            maxLines = 1
                        )
                    }
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}