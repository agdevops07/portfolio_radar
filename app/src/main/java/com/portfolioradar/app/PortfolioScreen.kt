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
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    Modifier
                        .size(7.dp)
                        .clip(RoundedCornerShape(50))
                        .background(if (Market.isOpen()) Positive else TextSecondary.copy(alpha = 0.6f))
                )
                Text(
                    QuoteStore.timeText() +
                            if (Market.isOpen()) " · Live" else " · Market closed",
                    modifier = Modifier.weight(1f),
                    fontSize = 12.sp,
                    color = TextSecondary,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                )
                Pill(if (LiveService.running) "● Live on" else "Live off", LiveService.running) {
                    if (LiveService.running || Market.isOpen()) {
                        LiveService.toggle(activity)
                    } else {
                        android.widget.Toast.makeText(
                            activity, "Market is closed", android.widget.Toast.LENGTH_SHORT
                        ).show()
                    }
                }
                Text(
                    if (loading) "Refreshing…" else "↻ Refresh",
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(CardColor)
                        .border(1.dp, Outline, RoundedCornerShape(50))
                        .clickable(enabled = !loading) { refreshCount++ }
                        .padding(horizontal = 11.dp, vertical = 5.dp),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (loading) TextSecondary else Accent
                )
            }
        }

        if (failed.isNotEmpty() && !loading) {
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
            item {
                Text(
                    if (tickers.isEmpty()) "No holdings yet. Add them in the Holdings tab."
                    else "No holdings for this combination.",
                    modifier = Modifier.fillMaxWidth().padding(vertical = 32.dp),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    color = TextSecondary
                )
            }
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
            .clip(RoundedCornerShape(18.dp))
            .background(CardColor)
            .border(1.dp, Outline, RoundedCornerShape(18.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Current value", fontSize = 11.sp, color = TextSecondary, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(2.dp))
                Text(
                    masked("₹${whole(value)}"),
                    fontSize = 28.sp,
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
private fun PositionCard(position: Position, quote: Quote?, pricesOnly: Boolean, stale: Boolean, weight: Double?) {
    var expanded by rememberSaveable { mutableStateOf(false) }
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
            .clickable { expanded = !expanded }
            .animateContentSize()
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
                    if (weight != null && !pricesOnly) {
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
                        if (!pricesOnly) {
                            append(" · ")
                            append(if (hideAmounts) "Qty ••" else "${position.quantity} @ ₹${whole(position.averagePrice)}")
                        }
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

        if (!pricesOnly && weight != null) {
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

        if (!pricesOnly) {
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

        if (expanded) {
            Spacer(Modifier.height(12.dp))
            HorizontalDivider(color = Outline.copy(alpha = 0.7f))
            Spacer(Modifier.height(12.dp))
            StockDetailsTabs(
                ticker = position.ticker,
                symbol = symbol,
                heldQty = position.quantity
            )
        }

        Spacer(Modifier.height(6.dp))
        Text(
            if (expanded) "Show less ▲" else "Chart, events & news ▼",
            modifier = Modifier.fillMaxWidth(),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            color = Accent
        )
    }
}