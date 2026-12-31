package com.portfolioradar.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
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
    DAY("1D", 0), MONTH("1M", 22), HALF("6M", 126), YEAR("1Y", 252)
}

internal val BenchmarkColor: Color get() = if (darkMode) Color(0xFFA78BFA) else Color(0xFF7C3AED)

private class ChartData(
    val values: List<Double> = emptyList(),
    val sma50: List<Double> = emptyList(),
    val sma200: List<Double> = emptyList(),
    val overlay: List<Double> = emptyList(),
    val overlayLabel: String = "",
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
    val firstMatch = sorted.firstOrNull { it.key <= times.first() } ?: sorted.first()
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
    // The same figure the day change uses; history only when there is no quote.
    QuoteStore.quotes[ticker]?.previousClose ?: runCatching {
        History.daily(ticker).bars.lastOrNull { it.day < istDay(time) }?.close
    }.getOrNull()

private fun istDay(time: Long): Long = (time + 19_800_000) / 86_400_000

@Composable
private fun SpanPicker(selected: Span, onSelect: (Span) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(InsetColor)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Span.values().forEach { span ->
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
    val hasOverlay = data.overlay.size == data.values.size && data.overlay.firstOrNull()?.let { it.isFinite() && it > 0.0 } == true
    val all = data.values +
            (data.sma50 + data.sma200).filter { it.isFinite() } +
            (if (hasOverlay) data.overlay.filter { it.isFinite() } else emptyList())
    val low = all.minOrNull()!!
    val high = all.maxOrNull()!!
    val range = if (high > low) high - low else 1.0
    val change = (data.values.last() / data.values.first() - 1) * 100
    val overlayChange = if (hasOverlay) (data.overlay.last() / data.overlay.first() - 1) * 100 else null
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
            if (overlayChange != null) {
                val alpha = change - overlayChange
                Text(
                    "${signed(alpha)}% vs ${data.overlayLabel.ifEmpty { "Index" }}",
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
            if (hasOverlay) {
                val idxMove = (data.overlay[at] / data.overlay.first() - 1) * 100
                "${data.overlayLabel.ifEmpty { "Index" }} ${signed(idxMove)}%"
            } else null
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
            if (hasOverlay) {
                drawPath(
                    line(data.overlay),
                    BenchmarkColor.copy(alpha = 0.9f),
                    style = Stroke(1.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round, pathEffect = overlayDash)
                )
            }
            drawPath(line(data.values), lineColor, style = Stroke(2.2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            if (at != null) {
                val px = x(at)
                val py = y(data.values[at])
                drawLine(TextSecondary.copy(alpha = 0.7f), Offset(px, 0f), Offset(px, size.height), strokeWidth = 1.dp.toPx(), pathEffect = dash)
                if (hasOverlay && data.overlay[at].isFinite()) {
                    drawCircle(BenchmarkColor, 3.5.dp.toPx(), Offset(px, y(data.overlay[at])))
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
    var span by rememberSaveable { mutableStateOf(Span.YEAR) }
    var data by remember { mutableStateOf(ChartData()) }

    LaunchedEffect(ticker, span) {
        data = ChartData()
        data = try {
            if (span == Span.DAY) {
                val ticks = History.intraday(ticker)
                val previous = ticks.firstOrNull()?.let { previousClose(ticker, it.time) }
                ChartData(
                    listOfNotNull(previous) + ticks.map { it.price },
                    note = if (ticks.isEmpty()) "No intraday data" else "",
                    labels = listOfNotNull(previous?.let { "Prev close" }) +
                            ticks.map { label("HH:mm", it.time) }
                )
            } else {
                val bars = History.daily(ticker).bars
                val close = bars.map { it.close }
                val start = maxOf(close.size - span.sessions, 0)
                fun average(n: Int) =
                    (start until close.size).map { Indicators.sma(close, n, close.size - 1 - it) }
                ChartData(
                    close.drop(start), average(50), average(200),
                    labels = bars.drop(start).map { label("d MMM yy", it.day * 86_400_000, "UTC") }
                )
            }
        } catch (e: Exception) {
            ChartData(note = "Chart unavailable: ${e.message}")
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SpanPicker(span) { span = it }
        LineChart(data)
        if (span != Span.DAY) {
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
    var span by rememberSaveable { mutableStateOf(Span.DAY) }
    var showNifty by rememberSaveable { mutableStateOf(true) }
    var loaded by remember { mutableStateOf(ChartData()) }
    val held = rows.map { it.ticker to it.quantity }.sortedBy { it.first }

    LaunchedEffect(held, span, showNifty, QuoteStore.quotes["^NSEI"]?.previousClose) {
        loaded = ChartData()
        var (results, niftyPoints) = coroutineScope {
            val holdingsDeferred = held.map { (ticker, quantity) ->
                async {
                    val points = runCatching {
                        if (span == Span.DAY) {
                            emptyMap<Long, Double>()
                        } else {
                            History.daily(ticker).bars.associate { it.day to it.close }
                        }
                    }.getOrDefault(emptyMap())
                    Triple(ticker, quantity, points.toSortedMap())
                }
            }
            val niftyDeferred = async<Map<Long, Double>> {
                if (!showNifty) return@async emptyMap()
                runCatching {
                    if (span == Span.DAY) {
                        emptyMap<Long, Double>()
                    } else {
                        History.daily("^NSEI").bars.associate { it.day to it.close }
                    }
                }.getOrDefault(emptyMap())
            }
            holdingsDeferred.awaitAll() to niftyDeferred.await()
        }
        if (span == Span.DAY) {
            val names = held.map { it.first } + if (showNifty) listOf("^NSEI") else emptyList()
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
            niftyPoints = if (showNifty) points("^NSEI") else emptyMap()
        }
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
        val overlay = if (showNifty && valueList.size >= 2) {
            alignNormalizedOverlay(times, valueList.first(), niftyPoints)
        } else {
            emptyList()
        }
        val missing = results.filter { it.third.isEmpty() }.map { it.first }
        loaded = ChartData(
            values = valueList,
            overlay = overlay,
            overlayLabel = if (overlay.isNotEmpty()) "Nifty" else "",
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
    val data = if (span == Span.DAY) atLivePrices(loaded, held) else loaded

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(CardColor)
            .border(1.dp, Outline, RoundedCornerShape(18.dp))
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
            Text(
                "vs Nifty 50",
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(if (showNifty) BenchmarkColor.copy(alpha = 0.16f) else InsetColor)
                    .border(
                        1.dp,
                        if (showNifty) BenchmarkColor else Outline,
                        RoundedCornerShape(50)
                    )
                    .clickable { showNifty = !showNifty }
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (showNifty) BenchmarkColor else TextSecondary
            )
        }
        SpanPicker(span) { span = it }
        LineChart(data)
        if (showNifty && data.overlay.size == data.values.size && data.values.size >= 2) {
            val portPct = (data.values.last() / data.values.first() - 1) * 100
            val niftyPct = (data.overlay.last() / data.overlay.first() - 1) * 100
            val lineColor = if (portPct >= 0) Positive else Negative
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                LegendItem("Portfolio (${signed(portPct)}%)", lineColor)
                LegendItem("Nifty 50 (${signed(niftyPct)}%)", BenchmarkColor)
            }
        }
    }
}

private fun atLivePrices(data: ChartData, held: List<Pair<String, Int>>): ChartData {
    if (data.values.size < 2) return data
    val quotes = QuoteStore.quotes
    val values = if (held.all { it.first in quotes }) {
        data.values.dropLast(1) + held.sumOf { it.second * quotes.getValue(it.first).price }
    } else {
        data.values
    }
    // Nifty ends at its own day change, whether or not every holding has a price.
    val index = quotes["^NSEI"]
    val previous = index?.previousClose
    val overlay = if (index != null && previous != null && data.overlay.isNotEmpty()) {
        data.overlay.dropLast(1) + data.overlay.first() * index.price / previous
    } else {
        data.overlay
    }
    return ChartData(
        values = values,
        overlay = overlay,
        overlayLabel = data.overlayLabel,
        note = data.note,
        labels = data.labels
    )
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