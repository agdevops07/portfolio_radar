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
    var quotes: Map<String, Quote> = emptyMap()
    var movers: Map<String, List<Mover>> = emptyMap()
    var stockNews: Map<String, List<Pair<String, NewsItem>>> = emptyMap()
    var filings: Map<String, List<Filing>> = emptyMap()
}

private fun changeOf(quote: Quote?): Double? =
    quote?.previousClose?.takeIf { it > 0 }?.let { (quote.price / it - 1) * 100 }

@Composable
fun MarketScreen() {
    val activity = LocalContext.current as ComponentActivity
    var tab by rememberSaveable { mutableStateOf("Pulse") }
    var kind by rememberSaveable { mutableStateOf(MoverKind.GAINERS) }
    var size by rememberSaveable { mutableStateOf(CapSize.SMALL_MICRO) }
    var topic by rememberSaveable { mutableStateOf(NewsTopic.MARKETS) }
    var scope by rememberSaveable { mutableStateOf("Portfolio") }
    var keyOnly by rememberSaveable { mutableStateOf(false) }
    var taps by remember { mutableStateOf(0) }
    var handled by remember { mutableStateOf(0) }
    var loading by remember { mutableStateOf(false) }
    var limit by rememberSaveable { mutableStateOf(50) }
    var sort by rememberSaveable { mutableStateOf(-1) }
    var descending by rememberSaveable { mutableStateOf(true) }
    var freshOnly by rememberSaveable { mutableStateOf(true) }
    var stage by remember { mutableStateOf(mapOf<CapSize, List<Stage2Stock>>()) }
    var progress by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var updated by remember { mutableStateOf("") }
    var quotes by remember { mutableStateOf(Last.quotes) }
    var movers by remember { mutableStateOf(Last.movers) }
    var topicNews by remember { mutableStateOf(mapOf<NewsTopic, List<NewsItem>>()) }
    var stockNews by remember { mutableStateOf(Last.stockNews) }
    var filings by remember { mutableStateOf(Last.filings) }

    val held = HoldingsStore.lots.map { it.ticker }.distinct()
    val watched = WatchStore.tickers().filter { it !in held }
    val mine = if (scope == "Portfolio") held else watched
    val moverKey = "$kind $size"

    LaunchedEffect(tab, kind, size, topic, scope, taps, mine, limit) {
        val force = taps != handled
        handled = taps
        error = ""
        activity.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                loading = true
                try {
                    when (tab) {
                        "Pulse" -> {
                            val wanted = (headline + smaller + sectors + world).map { it.first } + VIX + held
                            quotes = quotes + YahooFinance.fetchAll(wanted).quotes
                            Last.quotes = quotes
                        }
                        "Movers" -> {
                            movers = movers + (moverKey to MarketData.movers(kind, size, limit))
                            Last.movers = movers
                        }
                        "Stage 2" -> {
                            val result = Stage2.scan(activity.applicationContext, size) { done, total, found ->
                                progress = if (done < total) "Checking $done of $total…" else ""
                                stage = stage + (size to found)
                            }
                            stage = stage + (size to result)
                            progress = ""
                        }
                        "News" -> topicNews = topicNews + (topic to MarketData.news(topic, force))
                        "My news" -> {
                            stockNews = stockNews + (scope to MarketData.stockNews(mine))
                            Last.stockNews = stockNews
                        }
                        else -> {
                            filings = filings + (scope to MarketData.filings(mine, force))
                            Last.filings = filings
                        }
                    }
                    error = ""
                    updated = SimpleDateFormat("HH:mm", Locale.US).format(Date())
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    error = "Couldn't load: ${e.message}"
                }
                loading = false
                if (!Market.isOpen()) break
                delay(if (tab == "Pulse" || tab == "Movers") 60_000L else 10 * 60_000L)
            }
        }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(Modifier.padding(top = 12.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Market", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val open = Market.isOpen()
                    Box(Modifier.size(7.dp).clip(CircleShape).background(if (open) Positive else TextSecondary))
                    Text(
                        "  ${if (open) "Live" else "Closed"}" + if (updated.isEmpty()) "" else " · updated $updated",
                        fontSize = 11.sp, color = TextSecondary
                    )
                }
            }
            Pill("↻", false) { taps++ }
        }
        Segments(listOf("Pulse", "Movers", "Stage 2", "My news", "Filings", "News"), tab, { it }) {
            tab = it
            sort = -1
        }
        Box(Modifier.padding(vertical = 4.dp).height(2.dp).fillMaxWidth()) {
            if (loading) LinearProgressIndicator(Modifier.fillMaxSize(), color = Accent, trackColor = InsetColor)
        }

        when (tab) {
            "Movers" -> {
                Segments(MoverKind.values().toList(), kind, { it.label }) {
                    kind = it
                    limit = 50
                    sort = -1
                }
                Spacer(Modifier.height(6.dp))
                Segments(CapSize.values().toList(), size, { it.label }) { size = it }
            }
            "Stage 2" -> {
                Segments(listOf(true, false), freshOnly, { if (it) "Entered in 30 sessions" else "All in Stage 2" }) { freshOnly = it }
                Spacer(Modifier.height(6.dp))
                Segments(CapSize.values().toList(), size, { it.label }) { size = it }
                if (progress.isNotEmpty()) Note(progress)
            }
            "News" -> Segments(NewsTopic.values().toList(), topic, { it.label }) { topic = it }
            "My news" -> Segments(listOf("Portfolio", "Watchlist"), scope, { it }) { scope = it }
            "Filings" -> {
                Segments(listOf("Portfolio", "Watchlist"), scope, { it }) { scope = it }
                Spacer(Modifier.height(6.dp))
                Segments(listOf(false, true), keyOnly, { if (it) "Key only" else "All filings" }) { keyOnly = it }
            }
        }
        if (error.isNotEmpty()) {
            Text(error, fontSize = 12.sp, color = Warning, modifier = Modifier.padding(top = 6.dp))
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(top = 8.dp),
            verticalArrangement = Arrangement.spacedBy(if (tab == "Movers" || tab == "Stage 2") 0.dp else 8.dp),
            contentPadding = PaddingValues(bottom = 16.dp)
        ) {
            when (tab) {
                "Pulse" -> {
                    item { Indices(smaller, quotes) }
                    item { Indices(headline, quotes) }
                    item { Mood(changeOf(quotes[VIX]), quotes[VIX]?.price) }
                    item { MyDay(held, quotes) }
                    item { Title("Sectors today") }
                    item { Heatmap(quotes) }
                    item { Title("Global cues") }
                    item { World(quotes) }
                    item { Note("Prices from Yahoo Finance and may be delayed.") }
                }
                "Movers" -> {
                    val list = movers[moverKey].orEmpty()
                    // -1 keeps the order the screener sent, which is the ranking itself.
                    val sorted = when (sort) {
                        0 -> list.sortedBy { it.symbol }
                        1 -> list.sortedBy { it.cap }
                        2 -> list.sortedBy { it.price }
                        3 -> list.sortedBy { it.change }
                        else -> list
                    }.let { if (sort >= 0 && descending) it.reversed() else it }
                    if (list.isEmpty() && !loading) item { Note("Nothing to show right now.") }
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
                "Stage 2" -> {
                    val list = stage[size].orEmpty().filter { !freshOnly || it.sessions <= 30 }
                    val sorted = when (sort) {
                        0 -> list.sortedBy { it.stock.symbol }
                        1 -> list.sortedBy { it.stock.cap }
                        2 -> list.sortedBy { it.stock.change }
                        3 -> list.sortedBy { it.sessions }
                        // Newest entries first until a column is picked.
                        else -> list.sortedBy { it.sessions }
                    }.let { if (sort >= 0 && descending) it.reversed() else it }
                    if (list.isEmpty() && !loading) item { Note("No stocks found.") }
                    else item {
                        TableHeader(listOf("Stock", "M.Cap", "Price", "Since"), sort, descending) {
                            if (sort == it) descending = !descending else { sort = it; descending = it == 1 || it == 2 }
                        }
                    }
                    items(sorted) { entry ->
                        val stock = entry.stock
                        TableRow(
                            listOf(
                                GridCell(stock.symbol, stock.company),
                                GridCell(capText(stock.cap)),
                                GridCell("₹${money(stock.price)}", "${signed(stock.change)}%",
                                    subColor = toneOf(stock.change)),
                                GridCell("${entry.sessions}d",
                                    SimpleDateFormat("d MMM yy", Locale.US).format(Date(entry.sinceMs)))
                            )
                        ) { StockNav.ticker = MarketData.yahooTicker(stock.symbol) }
                    }
                    item {
                        Note("${list.size} stocks. Price and 50-day average above a rising 200-day average, " +
                                "counted in trading sessions. Checks up to 800 candidates, largest first.")
                    }
                }
                "News" -> {
                    val list = topicNews[topic].orEmpty()
                    if (list.isEmpty() && !loading) item { Note("No news found.") }
                    itemsIndexed(list) { index, news -> NewsRow(news, null, index == 0) }
                }
                "My news" -> {
                    val list = stockNews[scope].orEmpty()
                    if (mine.isEmpty()) item { Note("Your ${scope.lowercase()} is empty.") }
                    else if (list.isEmpty() && !loading) item { Note("No recent news found.") }
                    items(list.take(60)) { NewsRow(it.second, it.first, false) }
                }
                else -> {
                    val list = filings[scope].orEmpty().filter { !keyOnly || it.important }
                    if (mine.isEmpty()) item { Note("Your ${scope.lowercase()} is empty.") }
                    else if (list.isEmpty() && !loading) item { Note("No filings found.") }
                    items(list.take(80)) { FilingRow(it) }
                    item { Note("NSE announcements, with Screener.in for BSE and as a backup.") }
                }
            }
        }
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
private fun MyDay(held: List<String>, quotes: Map<String, Quote>) {
    val moves = held.mapNotNull { ticker -> changeOf(quotes[ticker])?.let { ticker to it } }
        .sortedByDescending { it.second }
    if (moves.isEmpty()) return
    val up = moves.count { it.second > 0 }
    val down = moves.count { it.second < 0 }
    Tile {
        Text("Your stocks today", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
        Row(
            Modifier.padding(vertical = 8.dp).fillMaxWidth().height(8.dp).clip(CircleShape)
                .background(InsetColor)
        ) {
            if (up > 0) Box(Modifier.weight(up.toFloat()).fillMaxHeight().background(toneOf(1.0)))
            val flat = moves.size - up - down
            if (flat > 0) Spacer(Modifier.weight(flat.toFloat()))
            if (down > 0) Box(Modifier.weight(down.toFloat()).fillMaxHeight().background(toneOf(-1.0)))
        }
        Note("$up up · $down down")
        listOf("Best" to moves.first(), "Worst" to moves.last()).forEach { (label, move) ->
            Row(Modifier.fillMaxWidth().clickable { StockNav.ticker = move.first }.padding(top = 8.dp)) {
                Text("$label  ", fontSize = 12.sp, color = TextSecondary)
                Text(shortName(move.first), fontSize = 12.sp, fontWeight = FontWeight.Bold,
                    color = TextPrimary, modifier = Modifier.weight(1f))
                Text("${signed(move.second)}%", fontSize = 12.sp, color = toneOf(move.second))
            }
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

@Composable
private fun NewsRow(news: NewsItem, ticker: String?, lead: Boolean) {
    val links = LocalUriHandler.current
    Tile(Modifier.fillMaxWidth().clickable { runCatching { links.openUri(news.link) } }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (ticker != null) {
                Box(Modifier.clickable { StockNav.ticker = ticker }) { Badge(shortName(ticker), Accent) }
                Spacer(Modifier.width(8.dp))
            } else if (lead) {
                Badge("Latest", Warning)
                Spacer(Modifier.width(8.dp))
            }
            Note("${news.source} · ${news.ageText}")
        }
        Text(
            news.title, color = TextPrimary, modifier = Modifier.padding(top = 5.dp),
            fontSize = if (lead) 16.sp else 13.sp, lineHeight = if (lead) 21.sp else 18.sp,
            fontWeight = if (lead) FontWeight.Bold else FontWeight.Medium,
            maxLines = 3, overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun FilingRow(filing: Filing) {
    val links = LocalUriHandler.current
    Tile(Modifier.fillMaxWidth().clickable { runCatching { links.openUri(filing.link) } }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.clickable { StockNav.ticker = filing.ticker }) {
                Badge(shortName(filing.ticker), Accent)
            }
            Spacer(Modifier.width(6.dp))
            Badge(filing.tag, if (filing.important) Warning else TextSecondary)
            Spacer(Modifier.weight(1f))
            Note("${filing.exchange} · ${filing.whenText}")
        }
        Text(filing.title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary,
            modifier = Modifier.padding(top = 6.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (filing.detail.isNotBlank()) {
            Text(filing.detail, fontSize = 11.5.sp, lineHeight = 15.sp, color = TextSecondary,
                maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
    }
}