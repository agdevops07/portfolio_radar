package com.portfolioradar.app

import androidx.activity.ComponentActivity
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay

/** The one-page holdings list, switched from the top bar. */
internal var compactView by mutableStateOf(false)
internal var portfolioRefresh by mutableStateOf(0)
internal var portfolioLoading by mutableStateOf(false)

private enum class Order(val label: String) {
    VALUE("Value"), DAY("Day %"), TOTAL("Total %"), NAME("Name")
}

@Composable
fun PortfolioScreen() {
    val activity = LocalContext.current as ComponentActivity
    var holder by rememberSaveable { mutableStateOf<String?>(null) }
    var user by rememberSaveable { mutableStateOf<String?>(null) }
    var order by rememberSaveable { mutableStateOf(Order.VALUE) }
    var view by rememberSaveable { mutableStateOf("Holdings") }
    val quotes = QuoteStore.quotes
    val failed = QuoteStore.failed

    val tickers = HoldingsStore.lots.map { it.ticker }.distinct()
    val users = HoldingsStore.lots.map { it.user }.distinct()
    val holders = HoldingsStore.lots.map { it.holder }.distinct()
    // Drop a filter whose user or holder was edited away.
    val activeUser = user?.takeIf { it in users }
    val activeHolder = holder?.takeIf { it in holders }

    var handledTaps by remember { mutableStateOf(portfolioRefresh) }

    // Every 15 seconds in market hours. Outside them, only to fill missing or pre-close prices.
    LaunchedEffect(portfolioRefresh, tickers) {
        activity.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var first = true
            while (true) {
                val tapped = portfolioRefresh > handledTaps
                val missing = first && tickers.any { it !in QuoteStore.quotes }
                if (tapped || missing || Market.needsFetch(QuoteStore.fetchedAt)) {
                    handledTaps = portfolioRefresh
                    portfolioLoading = true
                    try {
                        Refresher.refresh(activity.applicationContext)
                    } finally {
                        portfolioLoading = false
                    }
                }
                first = false
                delay(AppSettings.appSeconds * 1000L)
            }
        }
    }

    val rows = positions(activeHolder, activeUser)
        .let { list ->
            fun value(p: Position) = p.quantity * (quotes[p.ticker]?.price ?: p.averagePrice)
            when (order) {
                Order.VALUE -> list.sortedByDescending { value(it) }
                Order.DAY -> list.sortedByDescending { p ->
                    val q = quotes[p.ticker]
                    val previous = q?.previousClose
                    if (q != null && previous != null) q.price / previous else 0.0
                }
                Order.TOTAL -> list.sortedByDescending { value(it) / it.invested }
                Order.NAME -> list.sortedBy { it.ticker }
            }
        }
    val totalValue = rows.sumOf { it.quantity * (quotes[it.ticker]?.price ?: 0.0) }

    val filters: @Composable () -> Unit = {
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            DropChip(activeUser ?: "All users", activeUser != null, listOf("All users") + users) {
                user = if (it == 0) null else users[it - 1]
            }
            DropChip(activeHolder ?: "All portfolios", activeHolder != null, listOf("All portfolios") + holders) {
                holder = if (it == 0) null else holders[it - 1]
            }
            DropChip("Sort: ${order.label}", false, Order.values().map { it.label }) {
                order = Order.values()[it]
            }
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (failed.isNotEmpty() && !portfolioLoading) {
            item {
                Text(
                    "Couldn't fetch: ${failed.joinToString()}\n${QuoteStore.error.orEmpty()}",
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Warning.copy(alpha = 0.12f))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    fontSize = 12.sp,
                    color = Warning
                )
            }
        }

        item { filters() }
        item { Segments(listOf("Holdings", "Insights", "Signals", "News", "Filings"), view, { it }) { view = it } }

        if (rows.isNotEmpty() && view == "Insights") {
            item(key = "insights") {
                PortfolioInsights(rows, quotes, HoldingsStore.lots.filter {
                    (activeHolder == null || it.holder == activeHolder) && (activeUser == null || it.user == activeUser)
                })
            }
        }

        if (view == "Signals") {
            item(key = view) { PortfolioSignals(rows.map { it.ticker }) }
        }

        if (view == "News" || view == "Filings") {
            item(key = view) { StockFeed(rows.map { it.ticker }, view == "Filings") }
        }

        if (rows.isNotEmpty() && view == "Holdings") {
            item(key = "totals") { Totals(rows, quotes) }
            // A fixed key keeps the chosen period when the error banner comes and goes.
            if (!hideAmounts) item(key = "chart") { PortfolioChart(rows) }
        }

        if (rows.isEmpty()) {
            item {
                Text(
                    if (tickers.isEmpty()) "No holdings yet. Add them in Settings → Holdings."
                    else "No holdings for this combination.",
                    modifier = Modifier.fillMaxWidth().padding(vertical = 32.dp),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    color = TextSecondary
                )
            }
        }

        items(if (view == "Holdings") rows else emptyList(), key = { it.ticker }) { position ->
            val quote = quotes[position.ticker]
            val weight = if (quote != null && totalValue > 0)
                position.quantity * quote.price / totalValue * 100 else null
            PositionCard(position, quote, position.ticker in failed, weight)
        }
    }
}

@Composable
private fun DropChip(text: String, active: Boolean, options: List<String>, onPick: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Pill("$text ▾", active) { open = true }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEachIndexed { index, option ->
                DropdownMenuItem(
                    text = { Text(option) },
                    onClick = {
                        open = false
                        onPick(index)
                    }
                )
            }
        }
    }
}

@Composable
private fun Totals(rows: List<Position>, quotes: Map<String, Quote>) {
    // Stocks with no price are left out of value and P&L, not counted as zero.
    val priced = rows.filter { it.ticker in quotes }
    val value = priced.sumOf { it.quantity * quotes.getValue(it.ticker).price }
    val cost = priced.sumOf { it.invested }
    val day = priced.sumOf { p ->
        val q = quotes.getValue(p.ticker)
        q.previousClose?.let { p.quantity * (q.price - it) } ?: 0.0
    }
    val before = priced.sumOf { p ->
        val q = quotes.getValue(p.ticker)
        q.previousClose?.let { p.quantity * it } ?: 0.0
    }
    val dayPercent = if (before > 0) day / before * 100 else 0.0
    val gain = value - cost
    val totalPercent = if (cost > 0) gain / cost * 100 else 0.0
    val tabular = androidx.compose.ui.text.TextStyle(fontFeatureSettings = TABULAR_NUMS)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(CardColor)
            .border(1.dp, Outline, RoundedCornerShape(16.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Current value", fontSize = 11.sp, color = TextSecondary, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(2.dp))
                Text(
                    masked("₹${whole(value)}"),
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                    color = TextPrimary,
                    letterSpacing = (-0.6).sp,
                    style = tabular
                )
            }
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    "Day ${signed(dayPercent)}%",
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(toneOf(day).copy(alpha = 0.14f))
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = toneOf(day),
                    style = tabular
                )
                Text(
                    "Total ${signed(totalPercent)}%",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = toneOf(gain),
                    style = tabular
                )
            }
        }
        HorizontalDivider(color = Outline.copy(alpha = 0.8f))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Stat("Invested", masked("₹${whole(cost)}"), TextPrimary, Modifier.weight(1f))
            Stat("Day P&L", masked(signedRupees(day)), toneOf(day), Modifier.weight(1f))
            Stat("Total P&L", masked(signedRupees(gain)), toneOf(gain), Modifier.weight(1f))
        }
        if (priced.size < rows.size) {
            Text(
                "Covers ${priced.size} of ${rows.size} stocks (others have no price).",
                fontSize = 11.sp,
                color = Warning
            )
        }
    }
}

@Composable
private fun PositionCard(position: Position, quote: Quote?, stale: Boolean, weight: Double?) {
    val symbol = position.ticker.removeSuffix(".NS").removeSuffix("-SM")
    val previous = quote?.previousClose
    val change = if (quote != null && previous != null) quote.price - previous else null
    val changePct = if (change != null && previous != null && previous > 0) change / previous * 100 else null
    val tabular = androidx.compose.ui.text.TextStyle(fontFeatureSettings = TABULAR_NUMS)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(CardColor)
            .border(1.dp, Outline, RoundedCornerShape(16.dp))
            .clickable { StockNav.ticker = position.ticker }
            .padding(14.dp)
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        position.ticker.substringBefore('.').removeSuffix("-SM"),
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = TextPrimary,
                        maxLines = 1
                    )
                    if (weight != null) {
                        Text(
                            "${String.format(java.util.Locale.US, "%.1f", weight)}%",
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(InsetColor)
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = TextSecondary,
                            style = tabular
                        )
                    }
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    buildString {
                        append("Prev ${previous?.let { "₹${money(it)}" } ?: "—"}")
                        append(" · ")
                        append(if (hideAmounts) "Qty ••" else "${position.quantity} @ ₹${money(position.averagePrice)}")
                    },
                    fontSize = 12.sp,
                    color = TextSecondary,
                    style = tabular
                )
            }
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    quote?.let { "₹${money(it.price)}" } ?: "—",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = TextPrimary,
                    style = tabular
                )
                if (change != null && changePct != null) {
                    Text(
                        "${signed(changePct)}% (${signed(change)})",
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(toneOf(change).copy(alpha = 0.14f))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = toneOf(change),
                        style = tabular
                    )
                }
                if (stale && quote != null) {
                    Text("Old price", fontSize = 10.sp, color = Warning, fontWeight = FontWeight.Medium)
                }
            }
        }

        if (weight != null) {
            Spacer(Modifier.height(8.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .clip(RoundedCornerShape(50))
                    .background(InsetColor)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth((weight / 100.0).toFloat().coerceIn(0.01f, 1f))
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(50))
                        .background(Accent.copy(alpha = 0.75f))
                )
            }
        }

        Spacer(Modifier.height(10.dp))
        HorizontalDivider(color = Outline.copy(alpha = 0.7f))
        Spacer(Modifier.height(8.dp))
        Row {
            Column(modifier = Modifier.weight(1f)) {
                val dayGain = change?.let { position.quantity * it }
                Text("Day P&L", fontSize = 11.sp, color = TextSecondary)
                Text(
                    dayGain?.let { masked(signedRupees(it)) } ?: "—",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = dayGain?.let { toneOf(it) } ?: TextSecondary,
                    style = tabular
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                val gain = quote?.let { position.quantity * it.price - position.invested }
                Text("Total P&L", fontSize = 11.sp, color = TextSecondary)
                Text(
                    gain?.let {
                        "${masked(signedRupees(it))} (${signed(it / position.invested * 100)}%)"
                    } ?: "—",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = gain?.let { toneOf(it) } ?: TextSecondary,
                    style = tabular
                )
            }
        }
    }
}

/** Invested, current, day and total P&L in a two by two grid. */
@Composable
private fun CompactTotals(rows: List<Position>, quotes: Map<String, Quote>) {
    // Stocks with no price are left out, not counted as zero.
    val priced = rows.filter { it.ticker in quotes }
    val value = priced.sumOf { it.quantity * quotes.getValue(it.ticker).price }
    val cost = priced.sumOf { it.invested }
    var day = 0.0
    var before = 0.0
    priced.forEach { p ->
        val q = quotes.getValue(p.ticker)
        q.previousClose?.let {
            day += p.quantity * (q.price - it)
            before += p.quantity * it
        }
    }
    val gain = value - cost
    val dayPercent = if (before > 0) day / before * 100 else 0.0
    val totalPercent = if (cost > 0) gain / cost * 100 else 0.0

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(CardColor)
            .border(1.dp, Outline, RoundedCornerShape(12.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Line("Today", "${masked(signedRupees(day))} (${signed(dayPercent)}%)", toneOf(day), title = true)
        HorizontalDivider(color = Outline)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Stat("Invested", masked("₹${whole(cost)}"), TextPrimary, Modifier.weight(1f))
            Stat("Current", masked("₹${whole(value)}"), TextPrimary, Modifier.weight(1f))
            Stat("P&L ${signed(totalPercent)}%", masked(signedRupees(gain)), toneOf(gain), Modifier.weight(1f))
        }
        if (priced.size < rows.size) {
            Text("Covers ${priced.size} of ${rows.size} stocks.", fontSize = 11.sp, color = Warning)
        }
    }
}

/** Text at the left and right edges of one line. */
@Composable
private fun Line(left: String, right: String, color: Color, title: Boolean = false) {
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            left, Modifier.weight(1f), maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            fontSize = if (title) 12.sp else 10.sp, lineHeight = 14.sp,
            fontWeight = if (title) FontWeight.Bold else FontWeight.Normal,
            color = if (title) TextPrimary else TextSecondary
        )
        Text(
            right, maxLines = 1, fontSize = if (title) 12.sp else 10.sp, lineHeight = 14.sp,
            fontWeight = FontWeight.SemiBold, color = color
        )
    }
}

/** Everything on one screen: the cards share the space left, so nothing scrolls. */
@Composable
private fun CompactPage(
    rows: List<Position>, quotes: Map<String, Quote>,
    failed: Set<String>, filters: @Composable () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        filters()
        if (failed.isNotEmpty()) Text(
            "Old or missing price: ${failed.joinToString { it.substringBefore('.') }}",
            fontSize = 11.sp, color = Warning, maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
        )
        if (rows.isNotEmpty()) CompactTotals(rows, quotes)
        if (rows.isEmpty()) Text("No holdings to show.", color = TextSecondary)
        else BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val columns = when {
                rows.size <= 5 -> 1
                rows.size <= 18 -> 2
                rows.size <= 36 -> 3
                else -> 4
            }
            val count = (rows.size + columns - 1) / columns
            val height = minOf((maxHeight - 4.dp * (count - 1)) / count, 96.dp)
            // How many text lines fit in a card at the phone's font size.
            val line = 15f * androidx.compose.ui.platform.LocalDensity.current.fontScale
            val lines = ((height.value - 6f) / line).toInt().coerceIn(1, 5)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                rows.chunked(columns).forEach { group ->
                    Row(
                        modifier = Modifier.height(height),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        group.forEach {
                            HoldingCard(
                                it, quotes[it.ticker], it.ticker in failed, lines, columns >= 3,
                                Modifier.weight(1f).fillMaxHeight()
                            )
                        }
                        repeat(columns - group.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}

/** One holding; smaller cards keep only the most useful lines. An amber border means an old price. */
@Composable
private fun HoldingCard(
    position: Position, quote: Quote?, stale: Boolean,
    lines: Int, narrow: Boolean, modifier: Modifier
) {
    val name = position.ticker.substringBefore('.').removeSuffix("-SM")
    val change = quote?.previousClose?.let { quote.price - it }
    val percent = quote?.previousClose?.let { (quote.price / it - 1) * 100 }
    val current = quote?.let { position.quantity * it.price }
    val gain = current?.let { it - position.invested }
    val dayTone = change?.let { toneOf(it) } ?: TextSecondary
    val gainTone = gain?.let { toneOf(it) } ?: TextSecondary
    val price = quote?.let { "₹${money(it.price)}" } ?: "—"
    val total = gain?.let { masked(signedRupees(it)) } ?: "—"
    val totalPercent = gain?.let { " ${signed(it / position.invested * 100)}%" } ?: ""
    val day = change?.let { masked(signedRupees(position.quantity * it)) } ?: "—"

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(CardColor)
            .border(1.dp, if (stale) Warning else Outline, RoundedCornerShape(8.dp))
            .clickable { StockNav.ticker = position.ticker }
            .padding(horizontal = 6.dp),
        verticalArrangement = Arrangement.Center
    ) {
        val dayPercent = percent?.let { "${signed(it)}%" } ?: "—"
        val today = if (narrow || change == null) "" else " ($dayPercent)"
        // The top line always names the stock; small cards show its day change there.
        Line(name, if (lines >= 3) price else dayPercent, if (lines >= 3) TextPrimary else dayTone, title = true)
        if (lines == 2) {
            Line("Day $day", if (narrow) "" else "P&L $total", dayTone)
        } else if (lines >= 3) {
            Line("Today", day + today, dayTone)
            if (lines >= 4) HorizontalDivider(color = Outline.copy(alpha = 0.6f))
            Line("P&L", total + if (narrow) "" else totalPercent, gainTone)
            if (lines >= 4) Line(
                "Inv ${masked(whole(position.invested))}",
                "Cur ${current?.let { masked(whole(it)) } ?: "—"}", TextPrimary
            )
            if (lines >= 5) Line(
                if (hideAmounts) "Qty ••" else "Qty ${position.quantity}",
                if (hideAmounts) "Avg ••" else "Avg ${money(position.averagePrice)}", TextSecondary
            )
        }
    }
}