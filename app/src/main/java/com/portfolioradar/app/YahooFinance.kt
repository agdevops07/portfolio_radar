package com.portfolioradar.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class Quote(val price: Double, val previousClose: Double?)

data class FetchResult(val quotes: Map<String, Quote>, val error: String?)

// No CORS proxy needed: that restriction applies to browsers, not Android apps.
// This has no UI code, so a home screen widget can reuse it later.
object YahooFinance {
    // The URL changes every 5 s, so a cached copy of an older request isn't reused.
    private const val BUST_MS = 5_000L

    private val hosts = listOf("query1.finance.yahoo.com", "query2.finance.yahoo.com")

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
        var result: Result<Quote> = Result.failure(IllegalStateException("Not tried"))
        // If the NSE symbol fails, try the same symbol on BSE.
        for (symbol in listOfNotNull(ticker, History.bseTwin(ticker))) for (host in hosts) {
            if (result.isSuccess) break
            val bust = System.currentTimeMillis() / BUST_MS
            result = runCatching {
                request("https://$host/v8/finance/chart/${URLEncoder.encode(symbol, "UTF-8")}?interval=2m&range=1d&_=$bust")
            }
        }
        result
    }

    private fun request(address: String): Quote {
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
            return Quote(price, previous.takeIf { !it.isNaN() && it > 0 })
        } finally {
            connection.disconnect()
        }
    }
}