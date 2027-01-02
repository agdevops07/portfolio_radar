package com.portfolioradar.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Calendar
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap

/** `day` is the IST day (since 1970) of the last trade; 0 when unknown. */
data class Quote(val price: Double, val previousClose: Double?, val day: Long = 0)

data class FetchResult(val quotes: Map<String, Quote>, val error: String?)

// No CORS proxy needed: that restriction applies to browsers, not Android apps.
// This has no UI code, so a home screen widget can reuse it later.
object YahooFinance {
    private val hosts = listOf("query1.finance.yahoo.com", "query2.finance.yahoo.com")

    // Four history downloads at a time, to stay gentle on Yahoo.
    private val historyLimit = Semaphore(4)

    /** A quote and the IST day (since 1970) of its last trade. */
    private class Dated(val quote: Quote, val day: Long)

    /** Continuous trading, plus a few minutes for the official close to be published. */
    private fun inSession(): Boolean {
        val now = Calendar.getInstance(TimeZone.getTimeZone("Asia/Kolkata"))
        val minutes = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
        val weekday = now.get(Calendar.DAY_OF_WEEK)
        return weekday != Calendar.SATURDAY && weekday != Calendar.SUNDAY &&
                minutes in (9 * 60 + 15) until (15 * 60 + 40)
    }

    /**
     * After the session the last traded price can differ from the official close,
     * so use the same daily bars as Radar. Keeps the live quote if the history
     * doesn't include that day yet.
     */
    private suspend fun official(ticker: String, latest: Dated): Quote {
        // Yahoo's daily bars for indices can skip a day, which gives a wrong previous close.
        if (inSession() || isIndex(ticker)) return latest.quote
        val bars = historyLimit.withPermit {
            runCatching { History.daily(ticker).bars }.getOrNull()
        } ?: return latest.quote
        if (bars.size < 2 || bars.last().day != latest.day) return latest.quote
        return Quote(bars.last().close, bars[bars.size - 2].close, latest.day)
    }

    /** Quotes for the tickers that worked, plus one failure reason if any did not. */
    suspend fun fetchAll(tickers: List<String>): FetchResult = coroutineScope {
        val results = tickers.map { ticker -> async { ticker to fetch(ticker) } }.awaitAll()
        FetchResult(
            quotes = results.mapNotNull { (ticker, result) ->
                result.getOrNull()?.let { ticker to it }
            }.toMap(),
            error = results.firstNotNullOfOrNull { (ticker, result) ->
                result.exceptionOrNull()?.let {
                    "$ticker: ${it.javaClass.simpleName}: ${it.message}"
                }
            }
        )
    }

    private suspend fun fetch(ticker: String): Result<Quote> = withContext(Dispatchers.IO) {
        var result: Result<Dated> = Result.failure(IllegalStateException("Not tried"))
        // If the NSE symbol fails, try the same symbol on BSE.
        for (symbol in listOfNotNull(ticker, History.bseTwin(ticker))) for (host in hosts) {
            if (result.isSuccess) break
            val bust = System.currentTimeMillis() / (AppSettings.bustSeconds * 1000L)
            result = runCatching {
                val base = "https://$host/v8/finance/chart/${URLEncoder.encode(symbol, "UTF-8")}?_=$bust"
                if (isIndex(symbol)) index(base) else request("$base&interval=2m&range=1d")
            }
        }
        result.map { official(ticker, it) }
    }

    // Full histories are large, so each is reused for 15 minutes.
    private val fullHistory = ConcurrentHashMap<String, Pair<Long, Map<Long, Double>>>()

    /** Seven years of daily closes by IST day, oldest first: 5Y plus room for the 200 day average. */
    suspend fun longHistory(ticker: String): Map<Long, Double> = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        fullHistory[ticker]?.takeIf { now - it.first < 900_000 }?.let { return@withContext it.second }
        historyLimit.withPermit {
            var result: Result<Map<Long, Double>> = Result.failure(IllegalStateException("No history"))
            for (symbol in listOfNotNull(ticker, History.bseTwin(ticker))) for (host in hosts) {
                if (result.isSuccess) break
                result = runCatching {
                    // Explicit dates, so the bars stay daily.
                    val address = "https://$host/v8/finance/chart/${URLEncoder.encode(symbol, "UTF-8")}" +
                            "?period1=${now / 1000 - 7 * 366 * 86_400L}&period2=${now / 1000}&interval=1d"
                    closes(load(address)).also { check(it.isNotEmpty()) { "No history" } }
                }
            }
            result.getOrThrow().also { fullHistory[ticker] = now to it }
        }
    }

    /** The last few days in five-minute steps, as (milliseconds, price). */
    suspend fun intraday(symbol: String): List<Pair<Long, Double>> = withContext(Dispatchers.IO) {
        val result = load(
            "https://${hosts[0]}/v8/finance/chart/${URLEncoder.encode(symbol, "UTF-8")}?interval=5m&range=5d"
        )
        val times = result.optJSONArray("timestamp") ?: return@withContext emptyList()
        val close = result.getJSONObject("indicators").getJSONArray("quote")
            .getJSONObject(0).getJSONArray("close")
        (0 until times.length()).mapNotNull { i ->
            close.optDouble(i).takeIf { !it.isNaN() && it > 0 }?.let { times.getLong(i) * 1000 to it }
        }
    }

    private fun isIndex(symbol: String) = symbol.startsWith("^") || symbol.startsWith("NIFTY_") ||
            symbol.startsWith("NIFTYSMLCAP")

    private fun istDay(seconds: Long): Long = (seconds + 19_800) / 86_400

    /** Closing prices by IST day, in time order, so the last bar of each day wins. */
    private fun closes(result: JSONObject): Map<Long, Double> {
        val times = result.optJSONArray("timestamp") ?: return emptyMap()
        val close = result.getJSONObject("indicators").getJSONArray("quote")
            .getJSONObject(0).getJSONArray("close")
        val days = mutableMapOf<Long, Double>()
        for (i in 0 until times.length()) {
            val value = close.optDouble(i)
            if (!value.isNaN() && value > 0) days[istDay(times.getLong(i))] = value
        }
        return days
    }

    /**
     * Yahoo's ready-made previous close for an index can be from the wrong day, so it is
     * never used. The intraday bars say which day traded last before today, and only that
     * day's close is accepted.
     */
    private fun index(base: String): Dated {
        val recent = load("$base&interval=5m&range=5d")
        val meta = recent.getJSONObject("meta")
        val price = meta.optDouble("regularMarketPrice")
        check(!price.isNaN() && price > 0) { "No price in response" }
        val day = istDay(meta.getLong("regularMarketTime"))

        val intraday = closes(recent)
        val previousDay = intraday.keys.filter { it < day }.maxOrNull()
        val previous = previousDay?.let { wanted ->
            val lastTick = intraday.getValue(wanted)
            val official = runCatching { closes(load("$base&interval=1d&range=1mo"))[wanted] }.getOrNull()
            // The daily bar is the official close; ignore it if it is missing or far off.
            official?.takeIf { Math.abs(it / lastTick - 1) < 0.01 } ?: lastTick
        }
        return Dated(Quote(price, previous, day), day)
    }

    private fun request(address: String): Dated {
        val meta = load(address).getJSONObject("meta")
        val price = meta.optDouble("regularMarketPrice")
        check(!price.isNaN() && price > 0) { "No price in response" }

        // With range=1d, chartPreviousClose is the prior session's close.
        val previous = meta.optDouble("chartPreviousClose", meta.optDouble("previousClose"))
        val day = istDay(meta.optLong("regularMarketTime"))
        return Dated(Quote(price, previous.takeIf { !it.isNaN() && it > 0 }, day), day)
    }

    /** The first chart result at this address. */
    private fun load(address: String): JSONObject {
        val connection = URL(address).openConnection() as HttpURLConnection
        connection.useCaches = false
        connection.connectTimeout = 8000
        connection.readTimeout = 8000
        // Same browser User-Agent your Cloudflare Worker sends.
        connection.setRequestProperty(
            "User-Agent",
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                    "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
        )
        try {
            val code = connection.responseCode
            check(code == 200) { "HTTP $code" }
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            return JSONObject(body)
                .getJSONObject("chart")
                .getJSONArray("result")
                .getJSONObject(0)
        } finally {
            connection.disconnect()
        }
    }
}