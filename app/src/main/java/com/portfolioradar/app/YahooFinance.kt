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

data class Quote(val price: Double, val previousClose: Double?)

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
        if (inSession() || ticker.startsWith("^")) return latest.quote
        val bars = historyLimit.withPermit {
            runCatching { History.daily(ticker).bars }.getOrNull()
        } ?: return latest.quote
        if (bars.size < 2 || bars.last().day != latest.day) return latest.quote
        return Quote(bars.last().close, bars[bars.size - 2].close)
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
                request("https://$host/v8/finance/chart/${URLEncoder.encode(symbol, "UTF-8")}?interval=2m&range=1d&_=$bust")
            }
        }
        result.map { official(ticker, it) }
    }

    private fun request(address: String): Dated {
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
            val meta = JSONObject(body)
                .getJSONObject("chart")
                .getJSONArray("result")
                .getJSONObject(0)
                .getJSONObject("meta")

            val price = meta.optDouble("regularMarketPrice")
            check(!price.isNaN() && price > 0) { "No price in response" }

            // With range=1d, chartPreviousClose is the prior session's close.
            val previous = meta.optDouble("chartPreviousClose", meta.optDouble("previousClose"))
            val day = (meta.optLong("regularMarketTime") + 19_800) / 86_400
            return Dated(Quote(price, previous.takeIf { !it.isNaN() && it > 0 }), day)
        } finally {
            connection.disconnect()
        }
    }
}