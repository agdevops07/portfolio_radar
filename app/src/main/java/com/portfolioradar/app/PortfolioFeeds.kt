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

/** News and exchange filings for the stocks you hold or watch, shown on the Portfolio screen. */
@Composable
fun StockFeed(held: List<String>, filings: Boolean) {
    var scope by rememberSaveable { mutableStateOf("Holdings") }
    var keyOnly by rememberSaveable { mutableStateOf(false) }
    var taps by remember { mutableStateOf(0) }
    var handled by remember { mutableStateOf(0) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var shown by rememberSaveable { mutableStateOf(20) }
    val tickers = if (scope == "Holdings") held else WatchStore.watch.toList()
    val key = "${if (filings) "f" else "n"} $scope ${tickers.hashCode()}"

    LaunchedEffect(key, taps) {
        val force = taps != handled
        handled = taps
        error = ""
        loading = false
        if (!Freshness.due(key, force)) return@LaunchedEffect
        loading = true
        try {
            if (filings) Feeds.filings[key] = MarketData.filings(tickers, force)
            else Feeds.news[key] = MarketData.stockNews(tickers)
            Freshness.done(key)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = "Couldn't load: ${e.message}"
        }
        loading = false
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.weight(1f)) {
                Segments(listOf("Holdings", "Watchlist"), scope, { it }) { scope = it }
            }
            if (filings) Pill("Key only", keyOnly) { keyOnly = !keyOnly }
            Pill(if (loading) "…" else "↻", loading) { taps++ }
        }
        if (error.isNotEmpty()) Small(error)
        val documents = Feeds.filings[key].orEmpty().filter { !keyOnly || it.important }
        val headlines = Feeds.news[key].orEmpty()
        val count = if (filings) documents.size else headlines.size
        if (count == 0) Small(if (loading) "Loading…" else "Nothing found.")
        if (filings) documents.take(shown).forEach { FilingRow(it) }
        else headlines.take(shown).forEach { NewsRow(it.second, it.first, false) }
        if (count > shown) Pill("Show more", false) { shown += 20 }
    }
}

private object Feeds {
    val news = mutableStateMapOf<String, List<Pair<String, NewsItem>>>()
    val filings = mutableStateMapOf<String, List<Filing>>()
}

@Composable
private fun Small(text: String) = Text(text, fontSize = 11.sp, color = TextSecondary)

@Composable
private fun Chip(text: String, color: Color) = Text(
    text, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = color, maxLines = 1,
    modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(color.copy(alpha = 0.15f))
        .padding(horizontal = 7.dp, vertical = 3.dp)
)

@Composable
private fun FeedCard(modifier: Modifier = Modifier.fillMaxWidth(), content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = modifier.clip(shape).background(CardColor).border(1.dp, Outline, shape).padding(12.dp),
        content = content
    )
}

@Composable
internal fun NewsRow(news: NewsItem, ticker: String?, lead: Boolean) {
    val links = LocalUriHandler.current
    FeedCard(Modifier.fillMaxWidth().clickable { runCatching { links.openUri(news.link) } }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (ticker != null) {
                Box(Modifier.clickable { StockNav.ticker = ticker }) { Chip(shortName(ticker), Accent) }
                Spacer(Modifier.width(8.dp))
            } else if (lead) {
                Chip("Latest", Warning)
                Spacer(Modifier.width(8.dp))
            }
            Small("${news.source} · ${news.ageText}")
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
    FeedCard(Modifier.fillMaxWidth().clickable { runCatching { links.openUri(filing.link) } }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.clickable { StockNav.ticker = filing.ticker }) {
                Chip(shortName(filing.ticker), Accent)
            }
            Spacer(Modifier.width(6.dp))
            Chip(filing.tag, if (filing.important) Warning else TextSecondary)
            Spacer(Modifier.weight(1f))
            Small("${filing.exchange} · ${filing.whenText}")
        }
        Text(filing.title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary,
            modifier = Modifier.padding(top = 6.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (filing.detail.isNotBlank()) {
            Text(filing.detail, fontSize = 11.5.sp, lineHeight = 15.sp, color = TextSecondary,
                maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
    }
}