package com.portfolioradar.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap

enum class EventType { DIVIDEND, SPLIT }

data class CorporateEvent(
    val type: EventType,
    val epochSeconds: Long,
    val dateText: String,
    val title: String,
    val detail: String,
    val amount: Double? = null,
    val isRecentSplit: Boolean = false
)

/** Corporate actions (dividends and splits/bonuses) from Yahoo Finance chart events. */
object Events {
    private val cache = ConcurrentHashMap<String, Pair<Long, List<CorporateEvent>>>()
    private const val CACHE_TTL_MS = 30 * 60_000L
    private const val RECENT_SPLIT_SEC = 180L * 86_400L

    suspend fun load(ticker: String): List<CorporateEvent> = withContext(Dispatchers.IO) {
        cache[ticker]?.takeIf { System.currentTimeMillis() - it.first < CACHE_TTL_MS }?.let {
            return@withContext it.second
        }
        val candidates = listOfNotNull(ticker, History.bseTwin(ticker))
        var failure: Throwable? = null
        for (symbol in candidates) {
            val result = runCatching {
                val encoded = URLEncoder.encode(symbol, "UTF-8")
                val body = get(
                    "https://query1.finance.yahoo.com/v8/finance/chart/$encoded" +
                        "?interval=1d&range=2y&events=div,split&_=${System.currentTimeMillis() / 10_000}"
                )
                val chart = JSONObject(body).getJSONObject("chart").getJSONArray("result").getJSONObject(0)
                parseCorporateEvents(chart)
            }
            if (result.isSuccess) {
                val events = result.getOrThrow()
                if (events.isNotEmpty() || symbol == candidates.last()) {
                    cache[ticker] = System.currentTimeMillis() to events
                    return@withContext events
                }
            } else {
                failure = result.exceptionOrNull()
            }
        }
        throw failure ?: IllegalStateException("No events available")
    }

    internal fun parseCorporateEvents(
        result: JSONObject,
        nowSeconds: Long = System.currentTimeMillis() / 1000L
    ): List<CorporateEvent> {
        val eventsObj = result.optJSONObject("events") ?: return emptyList()
        val items = mutableListOf<CorporateEvent>()
        val fmt = SimpleDateFormat("d MMM yyyy", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("Asia/Kolkata")
        }

        eventsObj.optJSONObject("dividends")?.let { divs ->
            val keys = divs.keys()
            while (keys.hasNext()) {
                val obj = divs.optJSONObject(keys.next()) ?: continue
                val date = obj.optLong("date", 0L)
                val amount = obj.optDouble("amount", Double.NaN)
                if (date <= 0L || amount.isNaN() || amount <= 0.0) continue
                items += CorporateEvent(
                    type = EventType.DIVIDEND,
                    epochSeconds = date,
                    dateText = fmt.format(Date(date * 1000L)),
                    title = "Dividend · ₹${money(amount)}/share",
                    detail = "Ex-date",
                    amount = amount
                )
            }
        }

        eventsObj.optJSONObject("splits")?.let { splits ->
            val keys = splits.keys()
            while (keys.hasNext()) {
                val obj = splits.optJSONObject(keys.next()) ?: continue
                val date = obj.optLong("date", 0L)
                if (date <= 0L) continue
                val num = obj.optDouble("numerator", Double.NaN)
                val den = obj.optDouble("denominator", Double.NaN)
                val rawRatio = obj.optString("splitRatio").trim()
                val ratioText = when {
                    rawRatio.isNotEmpty() -> rawRatio
                    num.isFinite() && den.isFinite() && den > 0 -> "${formatRatio(num)}:${formatRatio(den)}"
                    else -> ""
                }
                val recent = nowSeconds - date <= RECENT_SPLIT_SEC
                items += CorporateEvent(
                    type = EventType.SPLIT,
                    epochSeconds = date,
                    dateText = fmt.format(Date(date * 1000L)),
                    title = if (ratioText.isNotEmpty()) "Split / Bonus $ratioText" else "Split / Bonus",
                    detail = if (recent) "Verify CSV lot qty & buy price if unadjusted" else "Ex-date",
                    isRecentSplit = recent
                )
            }
        }

        return items.sortedByDescending { it.epochSeconds }
    }

    private fun formatRatio(value: Double): String =
        if (value == value.toLong().toDouble()) value.toLong().toString()
        else String.format(Locale.US, "%.2f", value).trimEnd('0').trimEnd('.')

    private fun get(address: String): String {
        val connection = URL(address).openConnection() as HttpURLConnection
        connection.useCaches = false
        connection.connectTimeout = 8000
        connection.readTimeout = 8000
        connection.setRequestProperty(
            "User-Agent",
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
        )
        try {
            check(connection.responseCode == 200) { "HTTP ${connection.responseCode}" }
            return connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }
}

/** Recent dividends, splits, and bonus actions for one stock. */
@Composable
fun EventsCard(ticker: String, heldQty: Double = 0.0) {
    var events by remember(ticker) { mutableStateOf(emptyList<CorporateEvent>()) }
    var message by remember(ticker) { mutableStateOf("Loading events…") }
    val tabular = TextStyle(fontFeatureSettings = TABULAR_NUMS)

    LaunchedEffect(ticker) {
        message = "Loading events…"
        try {
            events = Events.load(ticker)
            message = if (events.isEmpty()) "No dividends or splits in the last 2 years." else ""
        } catch (e: Exception) {
            message = "Events unavailable: ${e.message}"
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "Corporate events · Yahoo Finance",
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = TextSecondary
        )
        if (message.isNotEmpty()) {
            Text(message, fontSize = 12.sp, color = TextSecondary)
        }
        events.take(8).forEach { event ->
            val badgeColor = if (event.type == EventType.DIVIDEND) Positive else Warning
            val badgeText = if (event.type == EventType.DIVIDEND) "DIV" else "SPLIT"
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(InsetColor)
                    .border(
                        1.dp,
                        if (event.isRecentSplit) Warning.copy(alpha = 0.35f) else Outline.copy(alpha = 0.5f),
                        RoundedCornerShape(10.dp)
                    )
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    badgeText,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(badgeColor.copy(alpha = 0.16f))
                        .padding(horizontal = 7.dp, vertical = 3.dp),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = badgeColor
                )
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        event.title,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = TextPrimary,
                        style = tabular
                    )
                    val subtitle = buildString {
                        append(event.dateText)
                        if (event.type == EventType.DIVIDEND && event.amount != null && heldQty > 0) {
                            append(" · Est. ")
                            append(masked("₹${whole(heldQty * event.amount)}"))
                        } else if (event.isRecentSplit) {
                            append(" · ")
                            append(event.detail)
                        }
                    }
                    Text(
                        subtitle,
                        fontSize = 11.sp,
                        color = if (event.isRecentSplit) Warning else TextSecondary,
                        style = tabular
                    )
                }
            }
        }
    }
}
