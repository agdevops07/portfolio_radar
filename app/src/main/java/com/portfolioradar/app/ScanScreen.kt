package com.portfolioradar.app

import androidx.activity.ComponentActivity
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private fun tone(bull: Boolean?) = when (bull) {
    true -> toneOf(1.0)
    false -> toneOf(-1.0)
    null -> Accent
}

@Composable
private fun SignalBox(onClick: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(CardColor).border(1.dp, Outline, shape)
            .clickable(onClick = onClick).padding(12.dp),
        content = content
    )
}

/** One stock with the scans it came under, two to a line. */
@Composable
private fun SignalCard(hit: Hit, scans: List<Scan>) {
    SignalBox({ StockNav.ticker = hit.ticker }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(shortName(hit.ticker), fontSize = 14.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
                Text("M.Cap ${capText(hit.cap)}", fontSize = 11.sp, color = TextSecondary)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text("₹${money(hit.price)}", fontSize = 13.sp, color = TextPrimary)
                Text("${signed(hit.change)}%", fontSize = 12.sp, color = toneOf(hit.change))
            }
        }
        scans.chunked(2).forEach { pair ->
            Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                pair.forEach { scan ->
                    val color: Color = tone(scan.bull)
                    Text(
                        scan.label, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = color,
                        modifier = Modifier.clip(RoundedCornerShape(6.dp))
                            .background(color.copy(alpha = 0.15f))
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }
        }
    }
}

/** The bullish and bearish overview: stocks matching the most scans come first. */
fun LazyListScope.signalItems(hits: List<Hit>, bullish: Boolean, shown: Int, onMore: () -> Unit) {
    val list = hits.map { it to if (bullish) it.bullish else it.bearish }
        .filter { it.second.isNotEmpty() }
        .sortedWith(compareByDescending<Pair<Hit, List<Scan>>> { it.second.size }
            .thenByDescending { if (it.first.cap.isNaN()) 0.0 else it.first.cap })
    item {
        Text("${list.size} stocks · ${list.count { it.second.size > 1 }} in two or more scans",
            fontSize = 11.sp, color = TextSecondary)
    }
    items(list.take(shown), key = { it.first.ticker }) { SignalCard(it.first, it.second) }
    if (list.size > shown) item { Pill("Show more", false) { onMore() } }
}

/** Each scan with its match count; the chosen one lists its stocks. */
fun LazyListScope.byScanItems(
    hits: List<Hit>, group: ScanGroup, open: Scan?, shown: Int, onMore: () -> Unit, onOpen: (Scan?) -> Unit
) {
    Scan.values().filter { it.group == group }.forEach { scan ->
        val matches = hits.filter { scan in it.scans }
        item {
            SignalBox({ onOpen(if (open == scan) null else scan) }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(scan.label, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = tone(scan.bull))
                        Text(scan.rule, fontSize = 11.sp, color = TextSecondary)
                    }
                    Text("  ${matches.size} ${if (open == scan) "▲" else "▼"}", fontSize = 13.sp,
                        color = TextPrimary)
                }
            }
        }
        if (open == scan) {
            items(matches.sortedByDescending { it.change }.take(shown)) { SignalCard(it, listOf(scan)) }
            if (matches.size > shown) item { Pill("Show more", false) { onMore() } }
        }
    }
}

/** The Portfolio screen's view of which scans each holding has come under. */
@Composable
fun PortfolioSignals(held: List<String>) {
    val context = LocalContext.current.applicationContext
    var filter by rememberSaveable { mutableStateOf("All") }
    var source by rememberSaveable { mutableStateOf("Both") }
    remember { WatchStore.load(context); true }
    val watched = WatchStore.watch.toList()
    val tickers = when (source) {
        "Holdings" -> held
        "Watchlist" -> watched
        else -> (held + watched).distinct()
    }
    var taps by remember { mutableStateOf(0) }
    var handled by remember { mutableStateOf(0) }
    var loading by remember { mutableStateOf(true) }

    LaunchedEffect(held, watched, taps) {
        val force = taps != handled
        handled = taps
        loading = true
        ScanStore.scanMine(context, force)
        loading = false
    }

    val hits = tickers.mapNotNull { ScanStore.hits[it] }
    val missing = tickers.filter { it !in ScanStore.hits.keys }
    // The side with more signals names the stock; a tie is mixed.
    fun stance(hit: Hit) = when {
        hit.bullish.size > hit.bearish.size -> "Bullish"
        hit.bearish.size > hit.bullish.size -> "Bearish"
        hit.scans.isNotEmpty() -> "Mixed"
        else -> "No signal"
    }
    val counts = hits.groupingBy { stance(it) }.eachCount()
    val shown = hits.filter { it.scans.isNotEmpty() && (filter == "All" || stance(it) == filter) }
        .sortedByDescending { it.scans.size }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Segments(listOf("Both", "Holdings", "Watchlist"), source, { it }) { source = it }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Bullish" to true, "Bearish" to false, "Mixed" to null).forEach { (name, bull) ->
                Column(
                    Modifier.weight(1f).clip(RoundedCornerShape(14.dp))
                        .background(tone(bull).copy(alpha = if (filter == name) 0.28f else 0.12f))
                        .clickable { filter = if (filter == name) "All" else name }.padding(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text("${counts[name] ?: 0}", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = tone(bull))
                    Text(name, fontSize = 11.sp, color = TextPrimary)
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (loading) "Checking your stocks…"
                else "${tickers.size} stocks · ${shown.size} shown",
                fontSize = 11.sp, color = TextSecondary, modifier = Modifier.weight(1f)
            )
            Pill(if (loading) "…" else "↻", loading) { if (!loading) taps++ }
        }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Accent, trackColor = InsetColor)

        shown.forEach { hit ->
            SignalBox({ StockNav.ticker = hit.ticker }) {
                val verdict = stance(hit)
                val color = tone(when (verdict) { "Bullish" -> true; "Bearish" -> false; else -> null })
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(shortName(hit.ticker), fontSize = 15.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
                        Text("₹${money(hit.price)}  ${signed(hit.change)}%", fontSize = 12.sp,
                            color = toneOf(hit.change))
                    }
                    Text(
                        verdict.uppercase(), fontSize = 11.sp, fontWeight = FontWeight.Bold, color = color,
                        modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(color.copy(alpha = 0.16f))
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
                hit.scans.sortedBy { it.bull != true }.forEach { scan ->
                    Row(Modifier.padding(top = 8.dp)) {
                        Text(when (scan.bull) { true -> "▲"; false -> "▼"; else -> "●" },
                            fontSize = 11.sp, color = tone(scan.bull), modifier = Modifier.width(18.dp))
                        Column(Modifier.weight(1f)) {
                            Text("${scan.label} · ${scan.group.label}", fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold, color = TextPrimary)
                            Text(scan.rule, fontSize = 11.sp, color = TextSecondary)
                        }
                    }
                }
            }
        }
        // Every stock is accounted for, including those with nothing to report.
        if (filter == "All") {
            hits.filter { it.scans.isEmpty() }.forEach { hit ->
                SignalBox({ StockNav.ticker = hit.ticker }) {
                    Row {
                        Text(shortName(hit.ticker), fontSize = 13.sp, fontWeight = FontWeight.Bold,
                            color = TextPrimary, modifier = Modifier.weight(1f))
                        Text("No scan matches today", fontSize = 12.sp, color = TextSecondary)
                    }
                }
            }
            if (!loading) missing.forEach { ticker ->
                SignalBox({ StockNav.ticker = ticker }) {
                    Row {
                        Text(shortName(ticker), fontSize = 13.sp, fontWeight = FontWeight.Bold,
                            color = TextPrimary, modifier = Modifier.weight(1f))
                        Text("Price history didn't load", fontSize = 12.sp, color = Warning)
                    }
                }
            }
        }
        if (tickers.isEmpty()) {
            Text("Nothing here yet.", fontSize = 12.sp, color = TextSecondary)
        }
    }
}

@Composable
fun ScansScreen() {
    val activity = LocalContext.current as ComponentActivity
    var view by rememberSaveable { mutableStateOf("Signals") }
    var size by rememberSaveable { mutableStateOf(CapSize.SMALL_MICRO) }
    var bullish by rememberSaveable { mutableStateOf(true) }
    var ownOnly by rememberSaveable { mutableStateOf(false) }
    var freshOnly by rememberSaveable { mutableStateOf(true) }
    var openScan by rememberSaveable { mutableStateOf<Scan?>(null) }
    var sort by rememberSaveable { mutableStateOf(-1) }
    var descending by rememberSaveable { mutableStateOf(true) }
    var taps by remember { mutableStateOf(0) }
    // Stocks checked so far, in steps, so nothing loads all at once.
    var batch by rememberSaveable { mutableStateOf(150) }
    var shown by rememberSaveable { mutableStateOf(30) }
    var group by rememberSaveable { mutableStateOf(ScanGroup.TREND) }
    var handled by remember { mutableStateOf(0) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var progress by remember { mutableStateOf("") }
    val stageView = view == "Stage 2"

    LaunchedEffect(size, stageView, batch, taps) {
        val force = taps != handled
        handled = taps
        error = ""
        progress = ""
        val key = "${if (stageView) "stage" else "scan"} $size $batch"
        loading = false
        var forced = force
        activity.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                if (Freshness.due(key, forced)) {
                    loading = true
                    try {
                        val context = activity.applicationContext
                        if (stageView) {
                            val result = Stage2.scan(context, size, batch) { done, total, found ->
                                progress = if (done < total) "Checking $done of $total…" else ""
                                StageResults.all = StageResults.all + (size to found)
                            }
                            StageResults.all = StageResults.all + (size to result)
                        } else {
                            ScanStore.scan(context, size, batch, forced) { done, total ->
                                progress = if (done < total) "Checking $done of $total…" else ""
                            }
                        }
                        Freshness.done(key)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        error = "Couldn't load: ${e.message}"
                    }
                    progress = ""
                    loading = false
                    forced = false
                }
                delay(60_000)
            }
        }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        RefreshBar(loading, progress) { taps++ }
        Segments(listOf("Signals", "By scan", "Stage 2"), view, { it }) {
            view = it
            sort = -1
        }
        Spacer(Modifier.height(6.dp))
        Segments(CapSize.values().toList(), size, { it.label }) { size = it; batch = 150 }
        Spacer(Modifier.height(6.dp))
        if (stageView) {
            Segments(listOf(true, false), freshOnly, { if (it) "Entered in 30 sessions" else "All in Stage 2" }) { freshOnly = it }
        } else if (view == "By scan") {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    Segments(ScanGroup.values().toList(), group, { it.label }) {
                        group = it
                        openScan = null
                    }
                }
                Pill("Mine", ownOnly) { ownOnly = !ownOnly }
            }
        } else if (view == "Signals") {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    Segments(listOf(true, false), bullish, { if (it) "▲ Bullish" else "▼ Bearish" }) { bullish = it }
                }
                Pill("My stocks", ownOnly) { ownOnly = !ownOnly }
            }
        }
        if (error.isNotEmpty()) {
            Text(error, fontSize = 12.sp, color = Warning, modifier = Modifier.padding(top = 6.dp))
        }

        val total = if (stageView) 0 else ScanStore.total(size)
        if (batch < EVERY_STOCK && (total == 0 || batch < total)) {
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill(if (total > 0) "Scan all $total" else "Scan all", false) { batch = EVERY_STOCK }
                Pill("Scan 150 more", false) { batch += 150 }
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(top = 10.dp),
            verticalArrangement = Arrangement.spacedBy(if (stageView) 0.dp else 8.dp),
            contentPadding = PaddingValues(bottom = 16.dp)
        ) {
            if (loading) {
                item {
                    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        LinearProgressIndicator(Modifier.fillMaxWidth(), color = Accent, trackColor = InsetColor)
                        Text(progress.ifEmpty { "Getting the stock list…" }, fontSize = 12.sp, color = TextSecondary)
                    }
                }
            }
            if (!stageView) {
                val hits = if (ownOnly) ScanStore.mine().mapNotNull { ScanStore.hits[it] }
                else ScanStore.universe(size)
                if (view == "Signals") signalItems(hits, bullish, shown) { shown += 30 }
                else byScanItems(hits, group, openScan, shown, { shown += 30 }) { openScan = it; shown = 30 }
                item { Text("Your stocks and the most traded in this size. Daily prices from Yahoo.",
                    fontSize = 11.sp, color = TextSecondary) }
            } else {
                val list = StageResults.all[size].orEmpty().filter { !freshOnly || it.sessions <= 30 }
                val sorted = when (sort) {
                    0 -> list.sortedBy { it.stock.symbol }
                    1 -> list.sortedBy { it.stock.cap }
                    2 -> list.sortedBy { it.stock.change }
                    3 -> list.sortedBy { it.sessions }
                    // Newest entries first until a column is picked.
                    else -> list.sortedBy { it.sessions }
                }.let { if (sort >= 0 && descending) it.reversed() else it }
                if (list.isEmpty() && !loading) item { Text(fontSize = 11.sp, color = TextSecondary, text = "No stocks found.") }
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
                    Text(fontSize = 11.sp, color = TextSecondary, text = "${list.size} stocks. Price and 50-day average above a rising 200-day average, " +
                            "counted in trading sessions. Checks up to 800 candidates, largest first.")
                }
            }
        }
    }
}

private object StageResults {
    var all by mutableStateOf(mapOf<CapSize, List<Stage2Stock>>())
}