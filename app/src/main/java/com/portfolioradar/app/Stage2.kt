package com.portfolioradar.app

import android.content.Context
import kotlinx.coroutines.CancellationException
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

/** `sessions` is how long the stock has been in Stage 2. */
class Stage2Stock(val stock: Mover, val sessions: Int, val sinceMs: Long)

/**
 * NSE stocks in Stage 2, using the same rule as the stock page: price and 50-day average
 * above a 200-day average that is higher than 20 sessions ago.
 */
object Stage2 {
    /** Dips out of the rule this short don't restart the count. */
    private const val GAP = 5

    suspend fun scan(
        context: Context,
        size: CapSize,
        limit: Int,
        progress: (done: Int, total: Int, found: List<Stage2Stock>) -> Unit
    ): List<Stage2Stock> {
        val candidates = MarketData.stageCandidates(size).let { all ->
            // Your holdings are always checked, however small.
            val held = HoldingsStore.lots.map { it.ticker }.toSet()
            all.filterIndexed { i, stock -> i < limit || MarketData.yahooTicker(stock.symbol) in held }
        }
        val prefs = context.getSharedPreferences("stage2", Context.MODE_PRIVATE)
        val today = (System.currentTimeMillis() + 19_800_000) / 86_400_000
        val found = mutableListOf<Stage2Stock>()
        var done = 0
        val gate = Semaphore(6)
        coroutineScope {
            candidates.map { stock ->
                async {
                    // Each stock's history is read once a day.
                    val saved = prefs.getString(stock.symbol, null)?.split(':')
                        ?.takeIf { it.size == 3 && it[0] == today.toString() }
                    var result = saved?.let { it[1].toInt() to it[2].toLong() }
                    if (result == null) {
                        result = gate.withPermit {
                            try {
                                streak(MarketData.yahooTicker(stock.symbol))
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                null
                            }
                        }
                        result?.let {
                            prefs.edit().putString(stock.symbol, "$today:${it.first}:${it.second}").apply()
                        }
                    }
                    // Runs on the caller's thread, so the list needs no locking.
                    done++
                    result?.takeIf { it.first >= 0 }?.let { found.add(Stage2Stock(stock, it.first, it.second)) }
                    if (done % 10 == 0 || done == candidates.size) {
                        progress(done, candidates.size, found.toList())
                    }
                }
            }.awaitAll()
        }
        return found
    }

    /** (sessions in Stage 2, start time), or -1 sessions if it isn't in Stage 2 now. */
    private suspend fun streak(ticker: String): Pair<Int, Long> = withContext(Dispatchers.IO) {
        val encoded = URLEncoder.encode(ticker, "UTF-8")
        val connection = URL(
            "https://query1.finance.yahoo.com/v8/finance/chart/$encoded?interval=1d&range=2y"
        ).openConnection() as HttpURLConnection
        connection.connectTimeout = 7000
        connection.readTimeout = 7000
        connection.setRequestProperty("User-Agent", "Mozilla/5.0")
        val body = try {
            check(connection.responseCode == 200) { "HTTP ${connection.responseCode}" }
            connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
        val chart = JSONObject(body).getJSONObject("chart").getJSONArray("result").getJSONObject(0)
        val times = chart.getJSONArray("timestamp")
        val raw = chart.getJSONObject("indicators").getJSONArray("quote")
            .getJSONObject(0).getJSONArray("close")
        val bars = (0 until times.length()).mapNotNull { i ->
            raw.optDouble(i).takeIf { !it.isNaN() && it > 0 }?.let { times.getLong(i) * 1000 to it }
        }
        val sums = DoubleArray(bars.size + 1)
        bars.forEachIndexed { i, bar -> sums[i + 1] = sums[i] + bar.second }
        fun average(i: Int, n: Int) = (sums[i + 1] - sums[i + 1 - n]) / n
        fun advancing(i: Int): Boolean {
            val long = average(i, 200)
            return bars[i].second > long && average(i, 50) > long && long > average(i - 20, 200)
        }
        val first = 219
        check(bars.size > first) { "Short history" }
        if (!advancing(bars.lastIndex)) return@withContext -1 to 0L
        var start = bars.lastIndex
        var misses = 0
        var i = bars.lastIndex - 1
        while (i >= first && misses <= GAP) {
            if (advancing(i)) { start = i; misses = 0 } else misses++
            i--
        }
        (bars.lastIndex - start) to bars[start].first
    }
}