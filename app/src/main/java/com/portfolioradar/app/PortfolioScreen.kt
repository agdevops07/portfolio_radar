package com.portfolioradar.app

import androidx.activity.ComponentActivity
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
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

private const val REFRESH_MS = 15_000L

private enum class Order(val label: String) {
    VALUE("Value"), DAY("Day %"), TOTAL("Total %"), NAME("Name")
}

@Composable
fun PortfolioScreen() {
    val activity = LocalContext.current as ComponentActivity
    var holder by rememberSaveable { mutableStateOf<String?>(null) }
    var user by rememberSaveable { mutableStateOf<String?>(null) }
    var pricesOnly by rememberSaveable { mutableStateOf(false) }
    var order by rememberSaveable { mutableStateOf(Order.VALUE) }
    var refreshCount by remember { mutableStateOf(0) }
    var loading by remember { mutableStateOf(false) }
    val quotes = QuoteStore.quotes
    val failed = QuoteStore.failed

    val tickers = HoldingsStore.lots.map { it.ticker }.distinct()
    val users = HoldingsStore.lots.map { it.user }.distinct()
    val holders = HoldingsStore.lots.map { it.holder }.distinct()
    // Drop a filter whose user or holder was edited away.
    val activeUser = user?.takeIf { it in users }
    val activeHolder = holder?.takeIf { it in holders }

    var handledTaps by remember { mutableStateOf(0) }

    // Every 15 seconds in market hours. Outside them, only to fill missing or pre-close prices.
    LaunchedEffect(refreshCount, tickers) {
        activity.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var first = true
            while (true) {
                val tapped = refreshCount > handledTaps
                val missing = first && tickers.any { it !in QuoteStore.quotes }
                if (tapped || missing || Market.needsFetch(QuoteStore.fetchedAt)) {
                    handledTaps = refreshCount
                    loading = true
                    try {
                        Refresher.refresh(activity.applicationContext)
                    } finally {
                        loading = false
                    }
                }
                first = false
                delay(REFRESH_MS)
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

    LazyColumn(
        modifier = Modifier.fillMaxSize().navigationBarsPadding(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    QuoteStore.timeText() +
                            if (Market.isOpen()) "" else " · market closed",
                    modifier = Modifier.weight(1f),
                    fontSize = 12.sp,
                    color = TextSecondary
                )
                TextButton(enabled = !loading, onClick = { refreshCount++ }) {
                    Text(if (loading) "Refreshing…" else "Refresh")
                }
            }
        }

        if (failed.isNotEmpty() && !loading) {
            item {
                Text(
                    "Couldn't fetch: ${failed.joinToString()}\n${QuoteStore.error.orEmpty()}",
                    fontSize = 12.sp,
                    color = Warning
                )
            }
        }

        item {
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                DropChip(activeUser ?: "All users", activeUser != null, listOf("All users") + users) {
                    user = if (it == 0) null else users[it - 1]
                }
                DropChip(activeHolder ?: "All holders", activeHolder != null, listOf("All holders") + holders) {
                    holder = if (it == 0) null else holders[it - 1]
                }
                DropChip("Sort: ${order.label}", false, Order.values().map { it.label }) {
                    order = Order.values()[it]
                }
                Pill("Prices only", pricesOnly) { pricesOnly = !pricesOnly }
            }
        }

        if (!pricesOnly && rows.isNotEmpty()) {
            item { Totals(rows, quotes) }
            if (!hideAmounts) item { PortfolioChart(rows) }
        }

        if (rows.isEmpty()) {
            item { Text(
                if (tickers.isEmpty()) "No holdings yet. Add them in the Holdings tab."
                else "No holdings for this combination.",
                color = TextSecondary
            ) }
        }

        items(rows, key = { it.ticker }) { position ->
            val quote = quotes[position.ticker]
            val weight = if (quote != null && totalValue > 0)
                position.quantity * quote.price / totalValue * 100 else null
            PositionCard(position, quote, pricesOnly, position.ticker in failed, weight)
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
    val gain = value - cost

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(CardColor)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row {
            Stat("Current value", masked("₹${whole(value)}"), TextPrimary, Modifier.weight(1f))
            Stat("Invested", masked("₹${whole(cost)}"), TextPrimary, Modifier.weight(1f))
        }
        Row {
            val before = priced.sumOf { p ->
                val q = quotes.getValue(p.ticker)
                q.previousClose?.let { p.quantity * it } ?: 0.0
            }
            val dayPercent = if (before > 0) day / before * 100 else 0.0
            Stat(
                "Day P&L (${signed(dayPercent)}%)",
                masked(signedRupees(day)),
                toneOf(day),
                Modifier.weight(1f)
            )
            val percent = if (cost > 0) gain / cost * 100 else 0.0
            Stat(
                "Total P&L (${signed(percent)}%)",
                masked(signedRupees(gain)),
                toneOf(gain),
                Modifier.weight(1f)
            )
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
private fun PositionCard(position: Position, quote: Quote?, pricesOnly: Boolean, stale: Boolean, weight: Double?) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val symbol = position.ticker.removeSuffix(".NS").removeSuffix("-SM")
    val previous = quote?.previousClose
    val change = if (quote != null && previous != null) quote.price - previous else null

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(CardColor)
            .clickable { expanded = !expanded }
            .animateContentSize()
            .padding(14.dp)
    ) {
        Row {
            Column(modifier = Modifier.weight(1f)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        position.ticker.substringBefore('.').removeSuffix("-SM"),
                        modifier = Modifier.alignByBaseline(),
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = TextPrimary,
                        maxLines = 1
                    )
                    Text(
                        "Prev ${previous?.let { "₹${whole(it)}" } ?: "—"}",
                        modifier = Modifier.alignByBaseline(),
                        fontSize = 12.sp,
                        color = TextSecondary,
                        maxLines = 1
                    )
                }
                if (!pricesOnly) {
                    Text(
                        (if (hideAmounts) "Qty ••" else "${position.quantity} @ ₹${whole(position.averagePrice)}") +
                                (weight?.let { " · ${String.format(java.util.Locale.US, "%.1f", it)}%" } ?: ""),
                        fontSize = 12.sp,
                        color = TextSecondary
                    )
                }
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    quote?.let { "₹${whole(it.price)}" } ?: "—",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = TextPrimary
                )
                if (change != null && previous != null) {
                    Text(
                        "${signed(change)} (${signed(change / previous * 100)}%)",
                        fontSize = 12.sp,
                        color = toneOf(change)
                    )
                }
                if (stale && quote != null) {
                    Text("Old price", fontSize = 11.sp, color = Warning)
                }
            }
        }

        if (!pricesOnly) {
            Spacer(Modifier.height(8.dp))
            HorizontalDivider(color = Outline)
            Spacer(Modifier.height(8.dp))
            Row {
                Column(modifier = Modifier.weight(1f)) {
                    val dayGain = change?.let { position.quantity * it }
                    Text("Day P&L", fontSize = 11.sp, color = TextSecondary)
                    Text(
                        dayGain?.let { masked(signedRupees(it)) } ?: "—",
                        fontSize = 13.sp,
                        color = dayGain?.let { toneOf(it) } ?: TextSecondary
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
                        color = gain?.let { toneOf(it) } ?: TextSecondary
                    )
                }
            }
        }

        if (expanded) {
            Spacer(Modifier.height(12.dp))
            StockChart(symbol)
            Spacer(Modifier.height(12.dp))
            FundamentalsCard(symbol)
        }
    }
}