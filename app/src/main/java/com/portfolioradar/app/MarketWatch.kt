package com.portfolioradar.app

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

private val headline = listOf("^NSEI" to "Nifty 50", "^BSESN" to "Sensex", "^NSEBANK" to "Bank Nifty")
private val smaller = listOf(
    "^CNXSC" to "Smallcap 100", "NIFTYSMLCAP250.NS" to "Smallcap 250", "NIFTY_MICROCAP250.NS" to "Microcap 250"
)
private val sectors = listOf(
    "^CNXIT" to "IT", "^CNXAUTO" to "Auto", "^CNXPHARMA" to "Pharma", "^CNXFMCG" to "FMCG",
    "^CNXMETAL" to "Metal", "^CNXENERGY" to "Energy", "^CNXREALTY" to "Realty", "^CNXPSUBANK" to "PSU Bank"
)
private val world = listOf(
    "^GSPC" to "S&P 500", "^IXIC" to "Nasdaq", "^N225" to "Nikkei", "^HSI" to "Hang Seng",
    "INR=X" to "USD / INR", "GC=F" to "Gold $/oz", "SI=F" to "Silver $/oz", "BZ=F" to "Brent $/bbl"
)
private const val VIX = "^INDIAVIX"

/** Keeps the last results, so coming back to the tab shows them at once. */
private object Last {
    var quotes by mutableStateOf(mapOf<String, Quote>())
    var movers by mutableStateOf(mapOf<String, List<Mover>>())
    var news by mutableStateOf(mapOf<NewsTopic, List<NewsItem>>())
}

private fun changeOf(quote: Quote?): Double? =
    quote?.previousClose?.takeIf { it > 0 }?.let { (quote.price / it - 1) * 100 }

@Composable
fun MarketScreen(onPortfolio: () -> Unit) {
    val activity = LocalContext.current as ComponentActivity
    var tab by rememberSaveable { mutableStateOf("Overview") }
    var kind by rememberSaveable { mutableStateOf(MoverKind.GAINERS) }
    var size by rememberSaveable { mutableStateOf(CapSize.SMALL_MICRO) }
    var topic by rememberSaveable { mutableStateOf(NewsTopic.MARKETS) }
    var limit by rememberSaveable { mutableStateOf(50) }
    var sort by rememberSaveable { mutableStateOf(-1) }
    var descending by rememberSaveable { mutableStateOf(true) }
    var taps by remember { mutableStateOf(0) }
    var handled by remember { mutableStateOf(0) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val moverKey = "$kind $size"

    LaunchedEffect(tab, kind, size, topic, limit, taps) {
        var force = taps != handled
        handled = taps
        error = ""
        loading = false
        val key = when (tab) { "Overview" -> "pulse"; "Movers" -> "$moverKey $limit"; else -> "news $topic" }
        activity.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                if (Freshness.due(key, force)) {
                    loading = true
                    try {
                        when (tab) {
                            "Overview" -> {
                                val wanted = (headline + smaller + sectors + world).map { it.first } + VIX
                                val result = YahooFinance.fetchAll(wanted)
                                check(result.quotes.isNotEmpty()) { result.error ?: "No prices" }
                                Last.quotes = Last.quotes + result.quotes
                            }
                            "Movers" -> Last.movers = Last.movers +
                                    (moverKey to MarketData.movers(kind, size, limit))
                            else -> Last.news = Last.news + (topic to MarketData.news(topic, force))
                        }
                        Freshness.done(key)
                        error = ""
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        error = "Couldn't load: ${e.message}"
                    }
                    loading = false
                    force = false
                }
                delay(60_000)
            }
        }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        RefreshBar(loading, "") { taps++ }
        Segments(listOf("Overview", "Movers", "News"), tab, { it }) {
            tab = it
            sort = -1
        }
        if (tab == "Movers") {
            Spacer(Modifier.height(6.dp))
            Segments(MoverKind.values().toList(), kind, { it.label }) {
                kind = it
                limit = 50
                sort = -1
            }
            Spacer(Modifier.height(6.dp))
            Segments(CapSize.values().toList(), size, { it.label }) { size = it }
        }
        if (tab == "News") {
            Spacer(Modifier.height(6.dp))
            Segments(NewsTopic.values().toList(), topic, { it.label }) { topic = it }
        }
        if (error.isNotEmpty()) {
            Text(error, fontSize = 12.sp, color = Warning, modifier = Modifier.padding(top = 6.dp))
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(top = 10.dp),
            verticalArrangement = Arrangement.spacedBy(if (tab == "Movers") 0.dp else 10.dp),
            contentPadding = PaddingValues(bottom = 16.dp)
        ) {
            when (tab) {
                "Overview" -> {
                    val quotes = Last.quotes
                    item { PortfolioCard(onPortfolio) }
                    item { Title("Benchmarks") }
                    item { Indices(headline, quotes) }
                    item { Title("Small and micro caps") }
                    item { Indices(smaller, quotes) }
                    item { Mood(changeOf(quotes[VIX]), quotes[VIX]?.price) }
                    item { Title("Sectors") }
                    item { Heatmap(quotes) }
                    item { Title("Global") }
                    item { World(quotes) }
                    item { Note("Yahoo Finance. Prices may be delayed.") }
                }
                "Movers" -> {
                    val list = Last.movers[moverKey].orEmpty()
                    // -1 keeps the screener's own ranking.
                    val sorted = when (sort) {
                        0 -> list.sortedBy { it.symbol }
                        1 -> list.sortedBy { it.cap }
                        2 -> list.sortedBy { it.price }
                        3 -> list.sortedBy { it.change }
                        else -> list
                    }.let { if (sort >= 0 && descending) it.reversed() else it }
                    if (list.isEmpty()) item { Note(if (loading) "Loading…" else "Nothing to show. Tap Refresh.") }
                    else item {
                        TableHeader(listOf("Stock", "M.Cap", "Price", "Change"), sort, descending) {
                            if (sort == it) descending = !descending else { sort = it; descending = it != 0 }
                        }
                    }
                    items(sorted) { mover ->
                        TableRow(
                            listOf(
                                GridCell(mover.symbol, mover.company),
                                GridCell(capText(mover.cap)),
                                GridCell("₹${money(mover.price)}",
                                    if (mover.volume.isNaN()) "" else "Vol ${shortVolume(mover.volume)}"),
                                GridCell("${signed(mover.change)}%", color = toneOf(mover.change))
                            )
                        ) { StockNav.ticker = MarketData.yahooTicker(mover.symbol) }
                    }
                    if (list.size >= limit && limit < 300) {
                        item {
                            Box(Modifier.fillMaxWidth().padding(top = 8.dp), contentAlignment = Alignment.Center) {
                                Pill("Show 50 more", false) { limit += 50 }
                            }
                        }
                    }
                    item { Note("TradingView public screener, NSE. May be delayed.") }
                }
                else -> {
                    val list = Last.news[topic].orEmpty()
                    if (list.isEmpty() && !loading) item { Note("No news found.") }
                    itemsIndexed(list) { index, news -> NewsRow(news, null, index == 0) }
                }
            }
        }
    }
}

/** Last update time, pause switch and manual refresh. */
@Composable
internal fun RefreshBar(loading: Boolean, status: String, onRefresh: () -> Unit) {
    val context = LocalContext.current
    val paused = AppSettings.marketMinutes == 0
    Row(
        Modifier.padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        val text = status.ifEmpty {
            (if (Market.isOpen()) "Market open" else "Market closed") +
                    if (Freshness.updated.isEmpty()) "" else " · updated ${Freshness.updated}"
        }
        Text(text, fontSize = 11.sp, color = TextSecondary, modifier = Modifier.weight(1f))
        Pill(if (paused) "Paused" else "Auto ${AppSettings.marketMinutes}m", paused) {
            AppSettings.marketMinutes = if (paused) 30 else 0
            AppSettings.save(context)
        }
        Pill(if (loading) "…" else "↻ Refresh", loading) { onRefresh() }
    }
}

/** An equal-width selector, so nothing ever scrolls sideways. */
@Composable
internal fun <T> Segments(options: List<T>, selected: T, label: (T) -> String, onPick: (T) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(InsetColor).padding(3.dp)
    ) {
        options.forEach { option ->
            val on = option == selected
            Box(
                Modifier.weight(1f).clip(RoundedCornerShape(10.dp))
                    .background(if (on) CardColor else Color.Transparent)
                    .clickable { onPick(option) }.padding(vertical = 7.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    label(option), fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    fontWeight = if (on) FontWeight.Bold else FontWeight.Medium,
                    color = if (on) Accent else TextSecondary
                )
            }
        }
    }
}

@Composable
private fun Tile(modifier: Modifier = Modifier.fillMaxWidth(), content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = modifier.clip(shape).background(CardColor).border(1.dp, Outline, shape).padding(12.dp),
        content = content
    )
}

@Composable
private fun Title(text: String) =
    Text(text, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = TextPrimary,
        modifier = Modifier.padding(top = 4.dp))

@Composable
private fun Note(text: String) = Text(text, fontSize = 11.sp, color = TextSecondary)

@Composable
private fun Badge(text: String, color: Color) = Text(
    text, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = color, maxLines = 1,
    modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(color.copy(alpha = 0.15f))
        .padding(horizontal = 7.dp, vertical = 3.dp)
)

@Composable
private fun Indices(list: List<Pair<String, String>>, quotes: Map<String, Quote>) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        list.forEach { (symbol, name) ->
            val quote = quotes[symbol]
            val change = changeOf(quote)
            val tone = change?.let { toneOf(it) } ?: TextSecondary
            Column(
                Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).background(tone.copy(alpha = 0.12f))
                    .border(1.dp, tone.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
                    .padding(10.dp)
            ) {
                Text(name, fontSize = 11.sp, color = TextSecondary, maxLines = 1)
                Text(quote?.let { whole(it.price) } ?: "—", fontSize = 16.sp,
                    fontWeight = FontWeight.Bold, color = TextPrimary, maxLines = 1)
                Text(change?.let { "${signed(it)}%" } ?: "—", fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold, color = tone)
            }
        }
    }
}

@Composable
private fun Mood(vixChange: Double?, vix: Double?) {
    if (vix == null) return
    val (mood, color) = when {
        vix < 13 -> "Calm" to Positive
        vix < 18 -> "Normal" to Accent
        vix < 24 -> "Nervous" to Warning
        else -> "Fearful" to toneOf(-1.0)
    }
    Tile {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Note("Market mood · India VIX")
                Text("${money(vix)}" + (vixChange?.let { "  (${signed(it)}%)" } ?: ""),
                    fontSize = 15.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
            }
            Badge(mood, color)
        }
    }
}

@Composable
private fun Heatmap(quotes: Map<String, Quote>) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        sectors.chunked(4).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { (symbol, name) ->
                    val change = changeOf(quotes[symbol])
                    val tone = change?.let { toneOf(it) } ?: TextSecondary
                    val depth = 0.10f + (minOf(abs(change ?: 0.0), 2.5) / 2.5).toFloat() * 0.35f
                    Column(
                        Modifier.weight(1f).clip(RoundedCornerShape(12.dp))
                            .background(tone.copy(alpha = depth)).padding(vertical = 10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(name, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                            color = TextPrimary, maxLines = 1)
                        Text(change?.let { "${signed(it)}%" } ?: "—", fontSize = 11.sp, color = TextPrimary)
                    }
                }
            }
        }
    }
}

@Composable
private fun World(quotes: Map<String, Quote>) {
    Tile {
        world.forEach { (symbol, name) ->
            val quote = quotes[symbol]
            val change = changeOf(quote)
            Row(Modifier.padding(vertical = 5.dp)) {
                Text(name, fontSize = 13.sp, color = TextPrimary, modifier = Modifier.weight(1f))
                Text(quote?.let { money(it.price) } ?: "—", fontSize = 13.sp, color = TextPrimary)
                Text(change?.let { "${signed(it)}%" } ?: "—", fontSize = 12.sp,
                    color = change?.let { toneOf(it) } ?: TextSecondary,
                    textAlign = TextAlign.End, modifier = Modifier.width(64.dp))
            }
        }
    }
}