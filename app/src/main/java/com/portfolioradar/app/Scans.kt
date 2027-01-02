package com.portfolioradar.app

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

class Hit(
    val ticker: String,
    val company: String,
    val cap: Double,
    val price: Double,
    val change: Double,
    val scans: List<Scan>
) {
    val bullish get() = scans.filter { it.bull == true }
    val bearish get() = scans.filter { it.bull == false }
}

object ScanStore {
    /** Every stock checked so far, including those no scan matched. */
    var hits by mutableStateOf(mapOf<String, Hit>())
        private set
    private val universes = mutableMapOf<CapSize, List<String>>()
    private val markets = mutableMapOf<CapSize, List<Mover>>()

    fun universe(size: CapSize): List<Hit> = universes[size].orEmpty().mapNotNull { hits[it] }

    /** How many stocks the size band holds, once its list has been fetched. */
    fun total(size: CapSize): Int = markets[size]?.size ?: 0

    fun mine(): List<String> = (HoldingsStore.lots.map { it.ticker } + WatchStore.watch).distinct()

    /** The `limit` most traded stocks in this size band, plus your own. */
    suspend fun scan(context: Context, size: CapSize, limit: Int, force: Boolean, progress: (Int, Int) -> Unit) {
        val known = markets[size]?.takeIf { !force }
        val list = known ?: MarketData.universe(size).also { markets[size] = it }
        val market = list.take(limit).associateBy { MarketData.yahooTicker(it.symbol) }
        universes[size] = (mine() + market.keys).distinct()
        load(context, (mine() + market.keys).distinct(), market, progress, force = force)
    }

    suspend fun scanMine(context: Context, force: Boolean = false) {
        val tickers = mine()
        val profiles = runCatching { MarketData.profiles(tickers) }.getOrDefault(emptyMap())
        load(context, tickers, emptyMap(), { _, _ -> }, profiles.mapValues { it.value.first }, force)
    }

    /** Shows saved results at once, then fetches only what is missing or old. */
    private suspend fun load(
        context: Context,
        tickers: List<String>,
        market: Map<String, Mover>,
        progress: (Int, Int) -> Unit,
        caps: Map<String, Double> = emptyMap(),
        force: Boolean = false
    ) {
        val prefs = context.getSharedPreferences("scans2", Context.MODE_PRIVATE)
        val own = mine().toSet()
        val minutes = AppSettings.marketMinutes
        val keep = (if (minutes > 0) maxOf(minutes, 30) else 24 * 60) * 60_000L
        fun capOf(ticker: String) = market[ticker]?.cap ?: caps[ticker] ?: hits[ticker]?.cap ?: Double.NaN
        fun companyOf(ticker: String) = market[ticker]?.company ?: hits[ticker]?.company ?: ""

        val found = mutableMapOf<String, Hit>()
        val stale = mutableListOf<String>()
        for (ticker in tickers) {
            // Saved as time|price|change|scans.
            val saved = prefs.getString(ticker, null)?.split('|')?.takeIf { it.size == 4 }
            if (saved == null) {
                stale += ticker
                continue
            }
            val at = saved[0].toLong()
            if (force || (System.currentTimeMillis() - at >= keep && Market.needsFetch(at))) stale += ticker
            val scans = saved[3].split(',').mapNotNull { name -> Scan.values().firstOrNull { it.name == name } }
            found[ticker] = Hit(ticker, companyOf(ticker), capOf(ticker), saved[1].toDouble(),
                saved[2].toDouble(), scans)
        }
        hits = hits + found

        var done = tickers.size - stale.size
        progress(done, tickers.size)
        val gate = Semaphore(8)
        val fresh = mutableMapOf<String, Hit>()
        val edit = prefs.edit()
        try {
            coroutineScope {
                stale.map { ticker ->
                    async {
                        val hit = gate.withPermit {
                            try {
                                val cap = capOf(ticker)
                                val company = companyOf(ticker)
                                val bars = history(ticker, ticker in own)
                                withContext(Dispatchers.Default) {
                                    val change = (bars.last().close / bars[bars.size - 2].close - 1) * 100
                                    Hit(ticker, company, cap, bars.last().close, change, Patterns.find(bars))
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                null
                            }
                        }
                        done++
                        if (hit != null) {
                            fresh[ticker] = hit
                            edit.putString(ticker, "${System.currentTimeMillis()}|${hit.price}|${hit.change}|" +
                                    hit.scans.joinToString(",") { it.name })
                        }
                        if (done % 25 == 0) {
                            hits = hits + fresh
                            progress(done, tickers.size)
                        }
                    }
                }.awaitAll()
            }
        } finally {
            // Kept even if you leave the screen part way.
            edit.apply()
            hits = hits + fresh
        }
        progress(done, tickers.size)
    }

    /**
     * Daily candles from Yahoo: five years for your own stocks, two for the market.
     * Your own fall back to the app's full loader (no open prices) if Yahoo has too little.
     */
    private suspend fun history(ticker: String, own: Boolean): List<Candle> = withContext(Dispatchers.IO) {
        val symbols = listOfNotNull(ticker, if (own) History.bseTwin(ticker) else null)
        var best = emptyList<Candle>()
        for (symbol in symbols) {
            val next = runCatching { yahoo(symbol, if (own) "5y" else "2y") }.getOrDefault(emptyList())
            if (next.size > best.size) best = next
            if (best.size >= 250) break
        }
        if (own && best.size < 250) {
            val full = runCatching { History.daily(ticker).bars }.getOrDefault(emptyList())
            if (full.size > best.size) {
                best = full.map { Candle(Double.NaN, it.high, it.low, it.close, it.volume) }
            }
        }
        check(best.size >= 2) { "No history" }
        best
    }

    private fun yahoo(symbol: String, range: String): List<Candle> {
        val connection = URL(
            "https://query1.finance.yahoo.com/v8/finance/chart/" +
                    "${URLEncoder.encode(symbol, "UTF-8")}?interval=1d&range=$range"
        ).openConnection() as HttpURLConnection
        connection.connectTimeout = 6000
        connection.readTimeout = 6000
        connection.setRequestProperty("User-Agent", "Mozilla/5.0")
        val body = try {
            check(connection.responseCode == 200) { "HTTP ${connection.responseCode}" }
            connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
        val chart = JSONObject(body).getJSONObject("chart").getJSONArray("result").getJSONObject(0)
        val quote = chart.getJSONObject("indicators").getJSONArray("quote").getJSONObject(0)
        val open = quote.getJSONArray("open")
        val high = quote.getJSONArray("high")
        val low = quote.getJSONArray("low")
        val close = quote.getJSONArray("close")
        val volume = quote.getJSONArray("volume")
        return (0 until close.length()).mapNotNull { i ->
            val c = close.optDouble(i)
            if (c.isNaN() || c <= 0) null else Candle(
                open.optDouble(i), high.optDouble(i, c), low.optDouble(i, c), c, volume.optDouble(i, 0.0)
            )
        }
    }
}