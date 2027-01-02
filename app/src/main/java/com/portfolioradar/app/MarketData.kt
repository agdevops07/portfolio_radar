package com.portfolioradar.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap

class Mover(val symbol: String, val company: String, val price: Double, val change: Double, val volume: Double, val cap: Double)

enum class MoverKind(val label: String) { GAINERS("Gainers"), LOSERS("Losers"), ACTIVE("Active"), HIGH("52W high") }

/** Company size bands by market value, in rupees: 100 Cr is 1e9. */
enum class CapSize(val label: String, val floor: Double, val ceiling: Double) {
    SMALL_MICRO("Small+Micro", 1e9, 1.5e11),
    MICRO("Micro", 1e9, 1e10),
    SMALL("Small", 1e10, 1.5e11),
    MID_LARGE("Mid+Large", 1.5e11, 1e16),
    ALL("All", 1e9, 1e16)
}

enum class NewsTopic(val label: String, val query: String) {
    MARKETS("Markets", "Sensex Nifty stock market when:2d"),
    ECONOMY("Economy", "India economy RBI OR inflation OR GDP when:3d"),
    IPO("IPO", "India IPO listing subscription when:3d"),
    GLOBAL("Global", "Wall Street OR Fed OR Asian markets when:2d"),
    COMMODITY("Metals/Oil", "gold OR silver OR crude oil price India when:2d")
}

class Filing(
    val ticker: String,
    val title: String,
    val detail: String,
    val link: String,
    val timeMs: Long,
    val whenText: String,
    val tag: String,
    val exchange: String
) {
    val important: Boolean get() = tag != "Update"
}

fun shortName(ticker: String): String = ticker.substringBefore('.').removeSuffix("-SM")

/** More than NSE lists, so a screen with this limit returns everything. */
const val EVERY_STOCK = 5000

/** Network data for the Market screen. */
object MarketData {
    private const val AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
    private val newsCache = ConcurrentHashMap<NewsTopic, Pair<Long, List<NewsItem>>>()
    private val filingCache = ConcurrentHashMap<String, Pair<Long, List<Filing>>>()
    @Volatile private var nseCookie: Pair<Long, String>? = null
    @Volatile private var nseBlockedUntil = 0L

    private fun open(address: String, headers: Map<String, String> = emptyMap()): HttpURLConnection {
        val connection = URL(address).openConnection() as HttpURLConnection
        connection.useCaches = false
        connection.connectTimeout = 7000
        connection.readTimeout = 7000
        connection.setRequestProperty("User-Agent", AGENT)
        connection.setRequestProperty("Accept-Language", "en-US,en;q=0.9")
        headers.forEach { (key, value) -> connection.setRequestProperty(key, value) }
        return connection
    }

    private fun text(connection: HttpURLConnection): String = try {
        check(connection.responseCode == 200) { "HTTP ${connection.responseCode}" }
        connection.inputStream.bufferedReader().use { it.readText() }
    } finally {
        connection.disconnect()
    }

    /** TradingView writes '_' where NSE symbols have '&' or '-'. */
    fun yahooTicker(symbol: String): String {
        val amp = symbol in listOf("M_M", "M_MFIN", "J_KBANK", "GVT_D")
        return symbol.replace('_', if (amp) '&' else '-') + ".NS"
    }

    private fun rule(left: String, operation: String, right: Any) =
        JSONObject().put("left", left).put("operation", operation).put("right", right)

    private fun screen(body: JSONObject): JSONArray {
        val connection = open("https://scanner.tradingview.com/india/scan",
            mapOf("Content-Type" to "application/json"))
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.outputStream.use { it.write(body.toString().toByteArray()) }
        return JSONObject(text(connection)).getJSONArray("data")
    }

    private fun scanStocks(size: CapSize, extra: List<JSONObject>, sortBy: String, ascending: Boolean, limit: Int): List<Mover> {
        val filter = JSONArray()
            .put(rule("exchange", "equal", "NSE"))
            .put(rule("type", "equal", "stock"))
            .put(rule("market_cap_basic", "in_range", JSONArray().put(size.floor).put(size.ceiling)))
        extra.forEach { filter.put(it) }
        val data = screen(JSONObject()
            .put("filter", filter)
            .put("columns", JSONArray(listOf("name", "description", "close", "change", "volume", "market_cap_basic")))
            .put("sort", JSONObject().put("sortBy", sortBy).put("sortOrder", if (ascending) "asc" else "desc"))
            .put("range", JSONArray(listOf(0, limit))))
        return (0 until data.length()).map {
            val row = data.getJSONObject(it).getJSONArray("d")
            Mover(row.getString(0), row.optString(1), row.getDouble(2), row.getDouble(3),
                row.optDouble(4), row.optDouble(5))
        }
    }

    /** The day's standouts on NSE, from TradingView's public screener. */
    suspend fun movers(kind: MoverKind, size: CapSize, limit: Int): List<Mover> = withContext(Dispatchers.IO) {
        val extra = if (kind == MoverKind.HIGH) listOf(rule("high", "egreater", "price_52_week_high")) else emptyList()
        scanStocks(size, extra, if (kind == MoverKind.ACTIVE) "Value.Traded" else "change",
            kind == MoverKind.LOSERS, limit)
    }

    /** The most traded stocks in a size band. */
    suspend fun universe(size: CapSize): List<Mover> = withContext(Dispatchers.IO) {
        scanStocks(size, emptyList(), "Value.Traded", false, EVERY_STOCK)
    }

    /** Stocks that pass today's Stage 2 price test, largest first. */
    suspend fun stageCandidates(size: CapSize): List<Mover> = withContext(Dispatchers.IO) {
        scanStocks(size, listOf(rule("close", "egreater", "SMA200"), rule("SMA50", "egreater", "SMA200")),
            "market_cap_basic", false, EVERY_STOCK)
    }

    private val profileCache = ConcurrentHashMap<String, Pair<Double, String>>()

    /** Market value and sector for each ticker TradingView knows. */
    suspend fun profiles(tickers: List<String>): Map<String, Pair<Double, String>> = withContext(Dispatchers.IO) {
        val missing = tickers.filter { !profileCache.containsKey(it) }.associateBy {
            val exchange = if (it.endsWith(".BO")) "BSE" else "NSE"
            "$exchange:${shortName(it).replace('&', '_').replace('-', '_')}"
        }
        if (missing.isNotEmpty()) {
            val data = screen(JSONObject()
                .put("symbols", JSONObject().put("tickers", JSONArray(missing.keys.toList())))
                .put("columns", JSONArray(listOf("market_cap_basic", "sector"))))
            for (i in 0 until data.length()) {
                val item = data.getJSONObject(i)
                val ticker = missing[item.getString("s")] ?: continue
                val row = item.getJSONArray("d")
                profileCache[ticker] = row.optDouble(0) to (if (row.isNull(1)) "" else row.optString(1))
            }
        }
        tickers.mapNotNull { t -> profileCache[t]?.let { t to it } }.toMap()
    }

    suspend fun news(topic: NewsTopic, force: Boolean): List<NewsItem> = withContext(Dispatchers.IO) {
        newsCache[topic]?.takeIf { !force && System.currentTimeMillis() - it.first < 5 * 60_000L }
            ?.let { return@withContext it.second }
        val query = URLEncoder.encode(topic.query, "UTF-8")
        val xml = text(open("https://news.google.com/rss/search?q=$query&hl=en-IN&gl=IN&ceid=IN:en"))
        val items = News.parseRssNews(xml, limit = 40)
        newsCache[topic] = System.currentTimeMillis() to items
        items
    }

    /** Headlines for several stocks, newest first, each tagged with its ticker. */
    suspend fun stockNews(tickers: List<String>): List<Pair<String, NewsItem>> = coroutineScope {
        val gate = Semaphore(5)
        tickers.map { ticker ->
            async {
                gate.withPermit {
                    runCatching { News.load(shortName(ticker)) }.getOrDefault(emptyList())
                        .map { ticker to it }
                }
            }
        }.awaitAll().flatten()
            .distinctBy { it.second.title.lowercase(Locale.US) }
            .sortedByDescending { it.second.publishedAtMs }
    }

    /** Recent exchange announcements for several stocks, newest first. */
    suspend fun filings(tickers: List<String>, force: Boolean): List<Filing> = coroutineScope {
        val gate = Semaphore(3)
        val results = tickers.map { ticker ->
            async { gate.withPermit { runCatching { filingsFor(ticker, force) } } }
        }.awaitAll()
        if (results.isNotEmpty() && results.all { it.isFailure }) throw results.first().exceptionOrNull()!!
        results.flatMap { it.getOrDefault(emptyList()) }.sortedByDescending { it.timeMs }
    }

    private suspend fun filingsFor(ticker: String, force: Boolean): List<Filing> = withContext(Dispatchers.IO) {
        filingCache[ticker]?.takeIf { !force && System.currentTimeMillis() - it.first < 15 * 60_000L }
            ?.let { return@withContext it.second }
        var items = emptyList<Filing>()
        if (ticker.endsWith(".NS") && System.currentTimeMillis() > nseBlockedUntil) {
            runCatching { nse(ticker) }
                .onSuccess { items = it }
                // Don't make every stock wait if NSE is refusing us.
                .onFailure { nseBlockedUntil = System.currentTimeMillis() + 5 * 60_000L }
        }
        if (items.isEmpty()) items = screener(ticker)
        filingCache[ticker] = System.currentTimeMillis() to items
        items
    }

    /** NSE's API only answers once its website has handed out cookies. */
    private fun cookie(): String {
        nseCookie?.takeIf { System.currentTimeMillis() - it.first < 4 * 60_000L }?.let { return it.second }
        val connection = open("https://www.nseindia.com/companies-listing/corporate-filings-announcements",
            mapOf("Accept" to "text/html"))
        try {
            connection.responseCode
            val value = connection.headerFields
                .filterKeys { it.equals("Set-Cookie", ignoreCase = true) }
                .values.flatten().joinToString("; ") { it.substringBefore(';') }
            check(value.isNotEmpty()) { "NSE gave no session" }
            nseCookie = System.currentTimeMillis() to value
            return value
        } finally {
            connection.disconnect()
        }
    }

    private fun nse(ticker: String): List<Filing> {
        val index = if (ticker.contains("-SM")) "sme" else "equities"
        val symbol = URLEncoder.encode(shortName(ticker), "UTF-8")
        val array = JSONArray(text(open(
            "https://www.nseindia.com/api/corporate-announcements?index=$index&symbol=$symbol",
            mapOf(
                "Accept" to "application/json",
                "Referer" to "https://www.nseindia.com/companies-listing/corporate-filings-announcements",
                "Cookie" to cookie()
            )
        )))
        val parse = india("yyyy-MM-dd HH:mm:ss")
        val show = india("d MMM, HH:mm")
        return (0 until minOf(array.length(), 8)).map {
            val row = array.getJSONObject(it)
            val title = row.optString("desc").ifBlank { "Announcement" }
            val detail = row.optString("attchmntText")
            val time = runCatching { parse.parse(row.optString("sort_date"))!!.time }.getOrDefault(0L)
            Filing(ticker, title, detail, row.optString("attchmntFile"), time,
                if (time > 0) show.format(Date(time)) else row.optString("an_dt"),
                tag("$title $detail"), "NSE")
        }
    }

    /** Screener.in lists each company's latest NSE and BSE announcements. */
    private fun screener(ticker: String): List<Filing> {
        val symbol = if (ticker == "RAJESH.BO") "544291" else shortName(ticker)
        val html = text(open("https://www.screener.in/company/${URLEncoder.encode(symbol, "UTF-8")}/"))
        val documents = html.indexOf("id=\"documents\"")
        val heading = if (documents < 0) -1 else html.indexOf("Announcements", documents)
        val start = if (heading < 0) -1 else html.indexOf("<ul", heading)
        if (start < 0) return emptyList()
        val end = html.indexOf("</ul>", start).takeIf { it > 0 } ?: return emptyList()
        val link = Regex("href=\"([^\"]+)\"[^>]*>(.*?)</a>", RegexOption.DOT_MATCHES_ALL)
        return html.substring(start, end).split("<li").drop(1).take(8).mapNotNull { item ->
            val match = link.find(item) ?: return@mapNotNull null
            val inner = match.groupValues[2]
            val cut = Regex("<(div|span)").find(inner)?.range?.first ?: inner.length
            val title = clean(inner.substring(0, cut))
            val meta = clean(inner.substring(cut))
            if (title.isEmpty()) return@mapNotNull null
            val address = match.groupValues[1].replace("&amp;", "&")
            val full = if (address.startsWith("/")) "https://www.screener.in$address" else address
            val time = screenerTime(meta)
            Filing(ticker, title, meta.substringAfter(" - ", ""), full, time,
                meta.substringBefore(" - "), tag("$title $meta"),
                if (full.contains("nseindia")) "NSE" else "BSE")
        }
    }

    /** Screener writes "3h", "2d", "14 Dec" or "14 Dec 2025". */
    private fun screenerTime(meta: String): Long {
        val now = System.currentTimeMillis()
        Regex("^(\\d+)\\s*([mhd])\\b").find(meta)?.let {
            val unit = when (it.groupValues[2]) { "m" -> 60_000L; "h" -> 3_600_000L; else -> 86_400_000L }
            return now - it.groupValues[1].toLong() * unit
        }
        val date = Regex("^(\\d{1,2} [A-Za-z]{3})( \\d{4})?").find(meta) ?: return 0L
        val year = date.groupValues[2].trim().ifEmpty { Calendar.getInstance().get(Calendar.YEAR).toString() }
        var time = runCatching { india("d MMM yyyy").parse("${date.groupValues[1]} $year")!!.time }
            .getOrDefault(0L)
        if (date.groupValues[2].isEmpty() && time > now + 86_400_000L) time -= 365 * 86_400_000L
        return time
    }

    private fun india(pattern: String) = SimpleDateFormat(pattern, Locale.US).apply {
        timeZone = TimeZone.getTimeZone("Asia/Kolkata")
    }

    private fun clean(value: String) = value.replace(Regex("<[^>]*>"), " ")
        .replace("&amp;", "&").replace("&nbsp;", " ").replace("&#x27;", "'").replace("&quot;", "\"")
        .replace(Regex("\\s+"), " ").trim()

    private fun tag(value: String): String {
        val words = value.lowercase(Locale.US)
        fun has(vararg keys: String) = keys.any { words.contains(it) }
        return when {
            has("financial result", "results for", "outcome of board") -> "Results"
            has("dividend") -> "Dividend"
            has("bonus", "stock split", "sub-division", "buyback", "buy back", "rights issue") -> "Corp action"
            has("acquisition", "merger", "amalgamation", "demerger") -> "M&A"
            has("order", "contract", "awarding") -> "Order"
            has("credit rating") -> "Rating"
            has("board meeting") -> "Board meet"
            has("shareholding", "insider", "sast", "pledge") -> "Holding"
            has("investor", "analyst", "transcript", "presentation") -> "Investor"
            else -> "Update"
        }
    }
}