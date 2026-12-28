package com.portfolioradar.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

data class Series(val name: String, val bars: List<Bar>)

/** Time in epoch milliseconds. */
data class Tick(val time: Long, val price: Double)

/** Price history: Yahoo, with Upstox for NSE SME stocks and as a fallback. */
object History {
    private val dailyCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, Series>>()

    // From your repo's data/stocks_db.json; other tickers are looked up there when needed.
    private val isins = java.util.concurrent.ConcurrentHashMap(
        mapOf(
            "SSEGL-SM.NS" to "INE0RFP01011",
            "VILAS-SM.NS" to "INE0AZY01017",
            "RAJESH.BO" to "INE0VN801010"
        )
    )

    private const val FULL_HISTORY = 250

    /** More bars, as long as it isn't more than a week behind. */
    private fun isBetter(next: Series, current: Series?): Boolean {
        val latest = next.bars.lastOrNull()?.day ?: return false
        val had = current?.bars?.lastOrNull()?.day ?: return true
        return next.bars.size > current.bars.size && latest >= had - 7
    }

    suspend fun daily(ticker: String): Series = withContext(Dispatchers.IO) {
        val cached = dailyCache[ticker]
        if (cached != null && System.currentTimeMillis() - cached.first < 15 * 60_000) {
            return@withContext cached.second
        }
        val sme = ticker.contains("-SM.")
        val first = runCatching { if (sme) upstoxDaily(ticker) else yahooDaily(ticker) }
        // The 200-day measures need about a year of bars. If the first source has
        // less, also try BSE (non-SME) and the other provider, and keep the longest.
        var best = first.getOrNull()
        val others = listOf<() -> Series?>(
            { bseTwin(ticker)?.let { yahooDaily(it) } },
            { if (sme) yahooDaily(ticker) else upstoxDaily(ticker) }
        )
        for (other in others) {
            if ((best?.bars?.size ?: 0) >= FULL_HISTORY) break
            val next = runCatching { other() }.getOrNull() ?: continue
            if (isBetter(next, best)) best = next
        }
        val series = best ?: first.getOrThrow()
        check(series.bars.isNotEmpty()) { "No history" }
        dailyCache[ticker] = System.currentTimeMillis() to series
        series
    }

    /** The latest session's prices. */
    suspend fun intraday(ticker: String): List<Tick> = withContext(Dispatchers.IO) {
        val first = runCatching {
            if (ticker.contains("-SM.")) upstoxIntraday(ticker) else yahooIntraday(ticker)
        }.getOrDefault(emptyList())
        first.ifEmpty {
            bseTwin(ticker)?.let { runCatching { yahooIntraday(it) }.getOrNull() }
                ?.takeIf { it.isNotEmpty() }
                ?: if (ticker.contains("-SM.")) yahooIntraday(ticker) else upstoxIntraday(ticker)
        }
    }

    fun bseTwin(ticker: String): String? =
        if (ticker.endsWith(".NS") && !ticker.contains("-SM.")) ticker.dropLast(3) + ".BO" else null

    private fun get(address: String): String {
        val connection = URL(address).openConnection() as HttpURLConnection
        connection.useCaches = false
        connection.connectTimeout = 8000
        connection.readTimeout = 8000
        connection.setRequestProperty("Accept", "application/json")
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

    private fun yahoo(ticker: String, query: String): JSONObject {
        val symbol = URLEncoder.encode(ticker, "UTF-8")
        val body = get(
            "https://query1.finance.yahoo.com/v8/finance/chart/$symbol" +
                    "?$query&_=${System.currentTimeMillis() / (AppSettings.bustSeconds * 1000L)}"
        )
        return JSONObject(body).getJSONObject("chart").getJSONArray("result").getJSONObject(0)
    }

    private fun yahooDaily(ticker: String): Series {
        val result = yahoo(ticker, "interval=1d&range=2y")
        val times = result.getJSONArray("timestamp")
        val q = result.getJSONObject("indicators").getJSONArray("quote").getJSONObject(0)
        val high = q.getJSONArray("high")
        val low = q.getJSONArray("low")
        val close = q.getJSONArray("close")
        val volume = q.getJSONArray("volume")
        val bars = (0 until times.length()).mapNotNull { i ->
            val c = close.optDouble(i)
            if (c.isNaN() || c <= 0) {
                null
            } else {
                Bar(
                    (times.getLong(i) + 19800) / 86400,
                    high.optDouble(i).let { if (it.isNaN()) c else it },
                    low.optDouble(i).let { if (it.isNaN()) c else it },
                    c,
                    volume.optDouble(i).let { if (it.isNaN()) 0.0 else it }
                )
            }
        }
        return Series(result.getJSONObject("meta").optString("longName", ticker), bars)
    }

    private fun yahooIntraday(ticker: String): List<Tick> {
        val result = yahoo(ticker, "interval=5m&range=1d")
        val times = result.optJSONArray("timestamp") ?: return emptyList()
        val close = result.getJSONObject("indicators").getJSONArray("quote")
            .getJSONObject(0).getJSONArray("close")
        return (0 until times.length()).mapNotNull { i ->
            val c = close.optDouble(i)
            if (c.isNaN() || c <= 0) null else Tick(times.getLong(i) * 1000, c)
        }
    }

    private fun upstoxKey(ticker: String): String {
        val isin = isins[ticker] ?: run {
            val all = JSONArray(
                get(
                    "https://raw.githubusercontent.com/agdevops07/" +
                            "portfolio-tracker-gh/main/data/stocks_db.json"
                )
            )
            (0 until all.length()).map { all.getJSONObject(it) }
                .firstOrNull { it.optString("yahooTicker").equals(ticker, true) }
                ?.optString("isin")
                ?.also { isins[ticker] = it }
        }
        checkNotNull(isin) { "No ISIN for $ticker" }
        val exchange = if (ticker.endsWith(".BO")) "BSE_EQ" else "NSE_EQ"
        return URLEncoder.encode("$exchange|$isin", "UTF-8")
    }

    private fun candles(address: String): List<JSONArray> {
        val array = JSONObject(get(address)).getJSONObject("data").getJSONArray("candles")
        // Upstox lists the newest first; ISO times sort correctly as text.
        return (0 until array.length()).map { array.getJSONArray(it) }.sortedBy { it.getString(0) }
    }

    private fun format(pattern: String) = SimpleDateFormat(pattern, Locale.US)
        .apply { timeZone = TimeZone.getTimeZone("Asia/Kolkata") }

    private fun upstoxDaily(ticker: String): Series {
        val day = format("yyyy-MM-dd")
        val from = Calendar.getInstance().apply { add(Calendar.YEAR, -2) }
        val bars = candles(
            "https://api.upstox.com/v2/historical-candle/${upstoxKey(ticker)}/day/" +
                    "${day.format(System.currentTimeMillis())}/${day.format(from.time)}"
        ).map {
            val time = day.parse(it.getString(0).take(10))!!.time
            Bar(
                (time + 19_800_000) / 86_400_000,
                it.getDouble(2), it.getDouble(3), it.getDouble(4), it.getDouble(5)
            )
        }
        return Series(ticker.substringBefore('.').removeSuffix("-SM"), bars)
    }

    private fun upstoxIntraday(ticker: String): List<Tick> {
        val key = upstoxKey(ticker)
        val base = "https://api.upstox.com/v2/historical-candle"
        val minute = format("yyyy-MM-dd'T'HH:mm:ss")
        var rows = candles("$base/intraday/$key/1minute")
        if (rows.isEmpty()) {
            // Market closed: take the most recent session from the last ten days.
            val day = format("yyyy-MM-dd")
            val from = Calendar.getInstance().apply { add(Calendar.DAY_OF_MONTH, -10) }
            val past = candles(
                "$base/$key/1minute/${day.format(System.currentTimeMillis())}/${day.format(from.time)}"
            )
            val last = past.lastOrNull()?.getString(0)?.take(10)
            rows = past.filter { it.getString(0).take(10) == last }
        }
        return rows.map { Tick(minute.parse(it.getString(0).take(19))!!.time, it.getDouble(4)) }
    }
}