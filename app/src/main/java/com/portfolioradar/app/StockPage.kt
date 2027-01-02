package com.portfolioradar.app

import androidx.activity.compose.BackHandler
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** The latest session's volume and the average of the 20 sessions before it. */
class VolumeStats(val latest: Double, val average: Double, val isToday: Boolean) {
    val times: Double get() = latest / average
}

fun volumeStats(bars: List<Bar>): VolumeStats? {
    val last = bars.lastOrNull() ?: return null
    val before = bars.dropLast(1).takeLast(20).map { it.volume }
    val average = if (before.isEmpty()) 0.0 else before.average()
    if (last.volume <= 0 || average <= 0) return null
    val today = (System.currentTimeMillis() + 19_800_000) / 86_400_000
    return VolumeStats(last.volume, average, last.day == today)
}

fun shortVolume(value: Double): String {
    fun two(v: Double) = String.format(java.util.Locale.US, "%.2f", v)
    return when {
        value >= 1e7 -> "${two(value / 1e7)} Cr"
        value >= 1e5 -> "${two(value / 1e5)} L"
        value >= 1e3 -> "${two(value / 1e3)} K"
        else -> "${value.toLong()}"
    }
}

/** The stock whose page is open, if any. */
object StockNav {
    var ticker by mutableStateOf<String?>(null)
    /** True while a screen draws its own back bar. */
    var subPage by mutableStateOf(false)
}

@Composable
fun StockScreen(ticker: String) {
    BackHandler { StockNav.ticker = null }
    val symbol = ticker.removeSuffix(".NS").removeSuffix("-SM")
    var stock by remember(ticker) { mutableStateOf<StockSnapshot?>(null) }
    var note by remember(ticker) { mutableStateOf("Loading technicals…") }
    var fetched by remember(ticker) { mutableStateOf<Quote?>(null) }
    var volume by remember(ticker) { mutableStateOf<VolumeStats?>(null) }

    // This page keeps its own price fresh while the market is open.
    LaunchedEffect(ticker) {
        while (true) {
            runCatching { YahooFinance.fetchAll(listOf(ticker)).quotes[ticker] }.getOrNull()
                ?.let { fetched = it }
            if (!Market.isOpen()) break
            delay(AppSettings.appSeconds * 1000L)
        }
    }

    LaunchedEffect(ticker) {
        try {
            val (name, bars) = History.daily(ticker)
            volume = volumeStats(bars)
            val index = runCatching { History.daily("^NSEI").bars }.getOrDefault(emptyList())
            check(bars.size >= 30) { "Too little history for technicals" }
            stock = Indicators.snapshot(symbol, name, bars, index)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            note = e.message ?: "Couldn't load technicals"
        }
    }

    val quote = fetched ?: QuoteStore.quotes[ticker]
    val change = quote?.previousClose?.let { (quote.price / it - 1) * 100 }
    val held = HoldingsStore.lots.filter { it.ticker == ticker }
    val quantity = held.sumOf { it.quantity }

    val context = LocalContext.current
    var section by rememberSaveable(ticker) { mutableStateOf("Technicals") }
    var editAlert by remember { mutableStateOf(false) }
    remember { WatchStore.load(context); true }
    var profile by remember(ticker) { mutableStateOf<Pair<Double, String>?>(null) }
    LaunchedEffect(ticker) {
        profile = runCatching { MarketData.profiles(listOf(ticker))[ticker] }.getOrNull()
    }
    val watched = ticker in WatchStore.watch

    Column(Modifier.fillMaxSize()) {
        TopBar(symbol) { StockNav.ticker = null }
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Price first, then the chart, your position and the research.
            Column {
                stock?.let { Text(it.company, fontSize = 13.sp, color = TextSecondary, maxLines = 1) }
                profile?.let { (cap, sector) ->
                    Text(
                        "M.Cap ₹${capText(cap)}" + if (sector.isBlank()) "" else " · $sector",
                        fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Accent
                    )
                }
                Text(
                    quote?.let { "₹${money(it.price)}" } ?: "—",
                    fontSize = 32.sp, fontWeight = FontWeight.Bold, color = TextPrimary
                )
                val previous = quote?.previousClose
                if (quote != null && previous != null && change != null) {
                    Text(
                        "${signed(quote.price - previous)} (${signed(change)}%) today",
                        fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = toneOf(change)
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    modifier = Modifier.weight(1f),
                    onClick = {
                        WatchStore.saveWatch(
                            context,
                            if (watched) WatchStore.watch - ticker else WatchStore.watch + ticker
                        )
                    }
                ) { Text(if (watched) "★ Watching" else "☆ Watch") }
                Button(modifier = Modifier.weight(1f), onClick = { editAlert = true }) { Text("🔔 Set alert") }
            }

            SectionCard { StockChart(symbol) }

            volume?.let { v ->
                val spike = AppSettings.volumeTimes > 0 && v.times >= AppSettings.volumeTimes
                SectionCard {
                    Row {
                        Figure(if (v.isToday) "Today's volume" else "Last session volume", shortVolume(v.latest))
                        Figure("20-day average", shortVolume(v.average))
                        Figure("Times average", String.format(java.util.Locale.US, "%.2fx", v.times))
                    }
                    if (spike) Text("Volume spike", fontSize = 12.sp, color = Warning)
                }
            }

            if (quantity > 0) {
                val invested = held.sumOf { it.quantity * it.buyPrice }
                val value = quote?.let { quantity * it.price }
                val gain = value?.let { it - invested }
                val day = quote?.previousClose?.let { quantity * (quote.price - it) }
                SectionCard {
                    Text("Your position", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
                    Row {
                        Figure("Current value", value?.let { masked("₹${whole(it)}") } ?: "—")
                        Figure("Invested", masked("₹${whole(invested)}"))
                    }
                    Row {
                        Figure("Quantity", if (hideAmounts) "••" else "$quantity")
                        Figure("Average price", "₹${money(invested / quantity)}")
                    }
                    Row {
                        Figure("Day P&L", day?.let { masked(signedRupees(it)) } ?: "—", day)
                        Figure(
                            "Total P&L",
                            gain?.let { "${masked(signedRupees(it))} (${signed(it / invested * 100)}%)" } ?: "—",
                            gain
                        )
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("Technicals", "Ratios", "Events", "News").forEach {
                    Pill(it, section == it) { section = it }
                }
            }
            when (section) {
                "Technicals" -> stock?.let { TechnicalDetails(it) }
                    ?: Text(note, fontSize = 12.sp, color = TextSecondary)
                "Ratios" -> FundamentalsCard(symbol)
                "Events" -> EventsCard(ticker, quantity)
                else -> NewsCard(symbol, stock?.company.orEmpty())
            }
            Spacer(Modifier.height(16.dp))
        }
    }

    if (editAlert) {
        AlertEditor(
            WatchStore.alerts.firstOrNull { it.ticker == ticker } ?: PriceAlert(ticker, null, null)
        ) { editAlert = false }
    }
}

@Composable
internal fun SectionCard(content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = Modifier.fillMaxWidth().clip(shape).background(CardColor)
            .border(1.dp, Outline, shape).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        content = content
    )
}

@Composable
private fun RowScope.Figure(label: String, value: String, tone: Double? = null) {
    Column(Modifier.weight(1f)) {
        Text(label, fontSize = 11.sp, color = TextSecondary)
        Text(
            value, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
            color = tone?.let { toneOf(it) } ?: TextPrimary
        )
    }
}

private val hintCache = java.util.concurrent.ConcurrentHashMap<String, List<Pair<String, String>>>()

private suspend fun search(text: String): List<Pair<String, String>> = withContext(Dispatchers.IO) {
    val address = "https://query1.finance.yahoo.com/v1/finance/search?quotesCount=20&newsCount=0&q=" +
            URLEncoder.encode(text, "UTF-8")
    val connection = URL(address).openConnection() as HttpURLConnection
    connection.connectTimeout = 8000
    connection.readTimeout = 8000
    connection.setRequestProperty("User-Agent", "Mozilla/5.0")
    // Not disconnected on success, so the next keystroke reuses the connection.
    check(connection.responseCode == 200)
    val array = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
        .getJSONArray("quotes")
    (0 until array.length()).map { array.getJSONObject(it) }
        .filter { it.optString("symbol").let { s -> s.endsWith(".NS") || s.endsWith(".BO") } }
        .map { it.getString("symbol") to it.optString("longname", it.optString("shortname")) }
        .take(6)
        .also { hintCache[text.lowercase()] = it }
}

/** A ticker box that suggests Indian stocks as a name or symbol is typed. */
@Composable
internal fun TickerField(
    label: String,
    value: String,
    modifier: Modifier = Modifier.fillMaxWidth(),
    onChange: (String) -> Unit
) {
    var typing by remember { mutableStateOf(false) }
    var hints by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }

    LaunchedEffect(value, typing) {
        val text = value.trim()
        if (!typing || text.length < 2) {
            hints = emptyList()
            return@LaunchedEffect
        }
        val cached = hintCache[text.lowercase()]
        if (cached != null) {
            hints = cached
            return@LaunchedEffect
        }
        // Your own stocks show at once; Yahoo's matches replace them when they arrive.
        val mine = (HoldingsStore.lots.map { it.ticker } + WatchStore.tickers()).distinct()
            .filter { it.startsWith(text, ignoreCase = true) }
            .map { it to "In your list" }
        if (mine.isNotEmpty()) hints = mine.take(6)
        delay(120)
        runCatching { search(text) }.getOrNull()?.let { if (it.isNotEmpty() || mine.isEmpty()) hints = it }
    }

    Column(modifier) {
        OutlinedTextField(
            value = value,
            onValueChange = { typing = true; onChange(it) },
            label = { Text(label, fontSize = 12.sp) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        hints.forEach { (symbol, name) ->
            Column(
                Modifier.fillMaxWidth()
                    .clickable { typing = false; onChange(symbol) }
                    .padding(horizontal = 8.dp, vertical = 6.dp)
            ) {
                Text(symbol, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
                Text(name, fontSize = 11.sp, color = TextSecondary, maxLines = 1)
            }
        }
    }
}