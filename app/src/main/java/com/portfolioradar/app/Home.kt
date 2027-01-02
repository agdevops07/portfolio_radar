package com.portfolioradar.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Your whole portfolio at a glance, at the top of the home screen. */
@Composable
fun PortfolioCard(onOpen: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val rows = positions(null, null)
    val tickers = rows.map { it.ticker }
    LaunchedEffect(tickers) {
        if (tickers.any { it !in QuoteStore.quotes } || Market.needsFetch(QuoteStore.fetchedAt)) {
            runCatching { Refresher.refresh(context) }
        }
    }

    // Stocks with no price are left out, not counted as zero.
    val priced = rows.mapNotNull { p -> QuoteStore.quotes[p.ticker]?.let { p to it } }
    val value = priced.sumOf { (p, q) -> p.quantity * q.price }
    val cost = priced.sumOf { it.first.invested }
    val day = priced.sumOf { (p, q) -> q.previousClose?.let { p.quantity * (q.price - it) } ?: 0.0 }
    val before = value - day
    val moves = priced.mapNotNull { (_, q) -> q.previousClose?.let { q.price - it } }

    val shape = RoundedCornerShape(18.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(Accent.copy(alpha = 0.10f))
            .border(1.dp, Accent.copy(alpha = 0.35f), shape).clickable(onClick = onOpen).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("My portfolio", fontSize = 12.sp, color = TextSecondary, modifier = Modifier.weight(1f))
            Text("Details ›", fontSize = 12.sp, color = Accent, fontWeight = FontWeight.SemiBold)
        }
        if (priced.isEmpty()) {
            Text(if (rows.isEmpty()) "Add holdings in Settings" else "Loading prices…",
                fontSize = 15.sp, color = TextPrimary)
            return@Column
        }
        Text(masked("₹${whole(value)}"), fontSize = 28.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
        Row {
            listOf(
                Triple("Today", day, if (before > 0) day / before * 100 else 0.0),
                Triple("Total", value - cost, if (cost > 0) (value - cost) / cost * 100 else 0.0)
            ).forEach { (label, amount, percent) ->
                Column(Modifier.weight(1f)) {
                    Text(label, fontSize = 11.sp, color = TextSecondary)
                    Text(
                        if (hideAmounts) "${signed(percent)}%" else "${signedRupees(amount)} (${signed(percent)}%)",
                        fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = toneOf(amount)
                    )
                }
            }
        }
        Text("${moves.count { it > 0 }} stocks up · ${moves.count { it < 0 }} down",
            fontSize = 11.sp, color = TextSecondary)
    }
}