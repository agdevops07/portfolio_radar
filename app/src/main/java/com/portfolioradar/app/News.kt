package com.portfolioradar.app

import android.content.Intent
import android.net.Uri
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.StringReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap

data class NewsItem(
    val title: String,
    val source: String,
    val link: String,
    val publishedAtMs: Long,
    val ageText: String
)

/** Per-stock headlines from Google News RSS (no API key required). */
object News {
    private val cache = ConcurrentHashMap<String, Pair<Long, List<NewsItem>>>()
    private const val CACHE_TTL_MS = 20 * 60_000L

    suspend fun load(symbol: String, companyName: String = ""): List<NewsItem> =
        withContext(Dispatchers.IO) {
            val cacheKey = symbol.uppercase(Locale.US)
            cache[cacheKey]?.takeIf { System.currentTimeMillis() - it.first < CACHE_TTL_MS }?.let {
                return@withContext it.second
            }
            val cleanCompany = companyName
                .replace(Regex("\\b(Limited|Ltd\\.?|India|Private|Pvt\\.?)\\b", RegexOption.IGNORE_CASE), "")
                .replace(Regex("\\s+"), " ")
                .trim()
            val query = if (cleanCompany.length >= 3) "\"$cleanCompany\" OR $symbol" else symbol
            val encoded = URLEncoder.encode("$query NSE stock", "UTF-8")
            val xml = get("https://news.google.com/rss/search?q=$encoded&hl=en-IN&gl=IN&ceid=IN:en")
            val items = parseRssNews(xml)
            cache[cacheKey] = System.currentTimeMillis() to items
            items
        }

    internal fun parseRssNews(
        xml: String,
        limit: Int = 5,
        nowMs: Long = System.currentTimeMillis()
    ): List<NewsItem> {
        val factory = XmlPullParserFactory.newInstance()
        val parser = factory.newPullParser()
        parser.setInput(StringReader(xml))

        val items = mutableListOf<NewsItem>()
        var inItem = false
        var tag = ""
        var title = ""
        var link = ""
        var source = ""
        var pubDate = ""

        var eventType = parser.eventType
        while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    tag = parser.name.orEmpty()
                    if (tag.equals("item", ignoreCase = true)) {
                        inItem = true
                        title = ""
                        link = ""
                        source = ""
                        pubDate = ""
                    }
                }
                XmlPullParser.TEXT -> if (inItem) {
                    val text = parser.text.orEmpty()
                    when {
                        tag.equals("title", ignoreCase = true) -> title += text
                        tag.equals("link", ignoreCase = true) -> link += text
                        tag.equals("source", ignoreCase = true) -> source += text
                        tag.equals("pubDate", ignoreCase = true) -> pubDate += text
                    }
                }
                XmlPullParser.END_TAG -> {
                    val endTag = parser.name.orEmpty()
                    if (endTag.equals("item", ignoreCase = true) && inItem) {
                        inItem = false
                        val cleanedSource = source.trim()
                        val cleanedTitle = cleanHeadline(title.trim(), cleanedSource)
                        val cleanedLink = link.trim()
                        if (cleanedTitle.isNotEmpty() && cleanedLink.startsWith("http")) {
                            val publishedMs = parseRfc822(pubDate.trim())
                            items += NewsItem(
                                title = cleanedTitle,
                                source = cleanedSource.ifEmpty { "News" },
                                link = cleanedLink,
                                publishedAtMs = publishedMs,
                                ageText = formatNewsAge(publishedMs, nowMs)
                            )
                        }
                    }
                    tag = ""
                }
            }
            eventType = parser.next()
        }

        return items
            .distinctBy { it.title.lowercase(Locale.US) }
            .sortedByDescending { it.publishedAtMs }
            .take(limit)
    }

    internal fun cleanHeadline(title: String, source: String): String {
        val trimmed = title.trim()
        if (source.isNotEmpty() && trimmed.endsWith(" - $source", ignoreCase = true)) {
            return trimmed.dropLast(source.length + 3).trim()
        }
        return trimmed
    }

    internal fun formatNewsAge(publishedMs: Long, nowMs: Long = System.currentTimeMillis()): String {
        if (publishedMs <= 0L) return ""
        val diffMin = ((nowMs - publishedMs) / 60_000L).coerceAtLeast(0L)
        return when {
            diffMin < 1L -> "Just now"
            diffMin < 60L -> "${diffMin}m ago"
            diffMin < 24L * 60L -> "${diffMin / 60L}h ago"
            diffMin < 7L * 24L * 60L -> "${diffMin / (24L * 60L)}d ago"
            else -> SimpleDateFormat("d MMM", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("Asia/Kolkata")
            }.format(Date(publishedMs))
        }
    }

    private fun parseRfc822(dateText: String): Long {
        if (dateText.isBlank()) return 0L
        val patterns = listOf(
            "EEE, dd MMM yyyy HH:mm:ss Z",
            "EEE, dd MMM yyyy HH:mm:ss z"
        )
        for (pattern in patterns) {
            runCatching {
                return SimpleDateFormat(pattern, Locale.US).parse(dateText)?.time ?: 0L
            }
        }
        return 0L
    }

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

/** Top Google News RSS headlines for a single stock. Tapping opens the article. */
@Composable
fun NewsCard(symbol: String, companyName: String = "") {
    val context = LocalContext.current
    var items by remember(symbol) { mutableStateOf(emptyList<NewsItem>()) }
    var message by remember(symbol) { mutableStateOf("Loading news…") }

    LaunchedEffect(symbol, companyName) {
        message = "Loading news…"
        try {
            items = News.load(symbol, companyName)
            message = if (items.isEmpty()) "No recent headlines found." else ""
        } catch (e: Exception) {
            message = "News unavailable: ${e.message}"
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "Latest news · Google News",
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = TextSecondary
        )
        if (message.isNotEmpty()) {
            Text(message, fontSize = 12.sp, color = TextSecondary)
        }
        items.forEach { item ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(InsetColor)
                    .border(1.dp, Outline.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                    .clickable {
                        runCatching {
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW, Uri.parse(item.link))
                            )
                        }
                    }
                    .padding(horizontal = 10.dp, vertical = 9.dp),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        item.title,
                        fontSize = 12.5.sp,
                        lineHeight = 16.sp,
                        fontWeight = FontWeight.Medium,
                        color = TextPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        listOf(item.source, item.ageText).filter { it.isNotBlank() }.joinToString(" · "),
                        fontSize = 10.5.sp,
                        color = TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Text("↗", fontSize = 13.sp, color = Accent, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}
