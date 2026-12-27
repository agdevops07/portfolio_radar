package com.portfolioradar.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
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

private class ChartData(
    val values: List<Double> = emptyList(),
    val sma50: List<Double> = emptyList(),
    val sma200: List<Double> = emptyList(),
    val note: String = "",
    val labels: List<String> = emptyList()
)

private fun label(pattern: String, millis: Long, zone: String = "Asia/Kolkata"): String =
    SimpleDateFormat(pattern, Locale.US)
        .apply { timeZone = TimeZone.getTimeZone(zone) }
        .format(Date(millis))

@Composable
private fun SpanPicker(selected: Span, onSelect: (Span) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Span.values().forEach {
            Pill(it.label, selected == it, Modifier.weight(1f)) { onSelect(it) }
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
    val all = data.values + (data.sma50 + data.sma200).filter { it.isFinite() }
    val low = all.minOrNull()!!
    val high = all.maxOrNull()!!
    val range = if (high > low) high - low else 1.0
    val change = (data.values.last() / data.values.first() - 1) * 100
    val lineColor = if (change >= 0) Positive else Negative
    val last = data.values.size - 1
    val at = picked?.coerceIn(0, last)

    if (at == null) {
        Text(
            "₹${money(data.values.last())}  ${signed(change)}% this period",
            fontSize = 14.sp,
            color = lineColor
        )
        Text("Tap or drag the chart to read a point", fontSize = 11.sp, color = TextSecondary)
    } else {
        Text(
            "${data.labels.getOrElse(at) { "" }}  ·  ₹${money(data.values[at])}",
            fontSize = 14.sp,
            color = TextPrimary
        )
        val averages = listOfNotNull(
            data.sma50.getOrNull(at)?.takeIf { it.isFinite() }?.let { "50D ₹${money(it)}" },
            data.sma200.getOrNull(at)?.takeIf { it.isFinite() }?.let { "200D ₹${money(it)}" }
        ).joinToString("   ")
        val move = (data.values[at] / data.values.first() - 1) * 100
        Text("${signed(move)}% from start   $averages", fontSize = 11.sp, color = TextSecondary)
    }

    Row(Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.width(58.dp).height(170.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            for (step in 3 downTo 0) {
                Text(
                    "₹${whole(low + range * step / 3)}",
                    fontSize = 10.sp,
                    color = TextSecondary,
                    maxLines = 1
                )
            }
        }
        fun index(x: Float, width: Int) = (x / width * last).roundToInt().coerceIn(0, last)
        Canvas(
            Modifier
                .weight(1f)
                .height(170.dp)
                .pointerInput(data) {
                    detectTapGestures { picked = index(it.x, size.width) }
                }
                .pointerInput(data) {
                    detectHorizontalDragGestures { event, _ ->
                        picked = index(event.position.x, size.width)
                    }
                }
        ) {
            val inset = 6.dp.toPx()
            fun x(i: Int) = size.width * i / last
            fun y(v: Double) =
                inset + ((size.height - 2 * inset) * (1 - (v - low) / range)).toFloat()
            for (step in 0..3) {
                val level = y(low + range * step / 3)
                drawLine(Outline, Offset(0f, level), Offset(size.width, level))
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
            drawPath(area, lineColor.copy(alpha = 0.12f))
            drawPath(line(data.sma200), Warning, style = Stroke(1.dp.toPx()))
            drawPath(line(data.sma50), Accent, style = Stroke(1.dp.toPx()))
            drawPath(line(data.values), lineColor, style = Stroke(2.dp.toPx()))
            if (at != null) {
                drawLine(TextSecondary, Offset(x(at), 0f), Offset(x(at), size.height))
                drawCircle(TextPrimary, 4.dp.toPx(), Offset(x(at), y(data.values[at])))
            }
        }
    }
    if (data.labels.size == data.values.size) {
        Row(
            Modifier.fillMaxWidth().padding(start = 58.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            listOf(0, last / 2, last).forEach {
                Text(data.labels[it], fontSize = 10.sp, color = TextSecondary)
            }
        }
    }
    if (data.note.isNotEmpty()) Text(data.note, fontSize = 11.sp, color = Warning)
}

/** Price chart for one stock, with 50 and 200 day averages on the longer periods. */
@Composable
fun StockChart(symbol: String) {
    val ticker = HoldingsStore.lots.map { it.ticker }
        .firstOrNull { it.removeSuffix(".NS").removeSuffix("-SM") == symbol } ?: "$symbol.NS"
    var span by rememberSaveable { mutableStateOf(Span.YEAR) }
    var data by remember { mutableStateOf(ChartData()) }

    LaunchedEffect(ticker, span) {
        data = ChartData()
        data = try {
            if (span == Span.DAY) {
                val ticks = History.intraday(ticker)
                ChartData(
                    ticks.map { it.price },
                    note = if (ticks.size < 2) "No intraday data" else "",
                    labels = ticks.map { label("HH:mm", it.time) }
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

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SpanPicker(span) { span = it }
        LineChart(data)
        if (span != Span.DAY) {
            Text("Blue: 50-day average · Amber: 200-day", fontSize = 11.sp, color = TextSecondary)
        }
    }
}

/** Value of the shares held now, at past prices. Not a record of past trades. */
@Composable
fun PortfolioChart(rows: List<Position>) {
    var span by rememberSaveable { mutableStateOf(Span.DAY) }
    var data by remember { mutableStateOf(ChartData()) }
    val held = rows.map { it.ticker to it.quantity }.sortedBy { it.first }

    LaunchedEffect(held, span) {
        data = ChartData()
        val results = coroutineScope {
            held.map { (ticker, quantity) ->
                async {
                    val points = runCatching {
                        if (span == Span.DAY) {
                            // Five-minute steps, so both data sources line up.
                            History.intraday(ticker).associate { it.time / 300_000 to it.price }
                        } else {
                            History.daily(ticker).bars.associate { it.day to it.close }
                        }
                    }.getOrDefault(emptyMap())
                    Triple(ticker, quantity, points.toSortedMap())
                }
            }.awaitAll()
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
        val missing = results.filter { it.third.isEmpty() }.map { it.first }
        data = ChartData(
            values.toList(),
            labels = times.map {
                if (span == Span.DAY) {
                    label("HH:mm", it * 300_000)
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

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(CardColor)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text("Portfolio value (current quantities)", fontSize = 12.sp, color = TextSecondary)
        SpanPicker(span) { span = it }
        LineChart(data)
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

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Fundamentals · Screener.in", fontSize = 12.sp, color = TextSecondary)
        if (message.isNotEmpty()) Text(message, fontSize = 12.sp, color = TextSecondary)
        ratios.chunked(2).forEach { pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                pair.forEach { (name, value) ->
                    Box(Modifier.weight(1f)) { MetricLine(name, value) }
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}