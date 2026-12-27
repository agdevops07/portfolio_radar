package com.portfolioradar.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Daily history from Yahoo, turned into the Radar cards. Kept in memory only. */
object LiveRadar {
    var stocks by mutableStateOf<List<StockSnapshot>>(emptyList())
        private set
    var loading by mutableStateOf(false)
        private set
    var status by mutableStateOf("Not loaded yet")
        private set
    var problem by mutableStateOf("")
        private set
    private var loadedAt = 0L

    suspend fun refresh(force: Boolean, context: android.content.Context? = null) {
        val tickers = HoldingsStore.lots.map { it.ticker }.distinct()
        val fresh = System.currentTimeMillis() - loadedAt < 15 * 60_000
        if (loading || (!force && fresh)) return
        loading = true
        try {
            val index = runCatching { History.daily("^NSEI").bars }.getOrDefault(emptyList())
            val results = mutableListOf<Pair<String, Result<StockSnapshot>>>()
            // Four at a time, to stay gentle on Yahoo.
            for (group in tickers.chunked(4)) {
                results += coroutineScope {
                    group.map { ticker ->
                        async {
                            ticker to runCatching {
                                val (name, bars) = History.daily(ticker)
                                check(bars.size >= 30) { "Too little history" }
                                val symbol = ticker.removeSuffix(".NS").removeSuffix("-SM")
                                Indicators.snapshot(symbol, name, bars, index)
                            }
                        }
                    }.awaitAll()
                }
            }
            val loaded = results.mapNotNull { it.second.getOrNull() }
            if (loaded.isNotEmpty()) {
                stocks = loaded
                loadedAt = System.currentTimeMillis()
                status = "Live · " + SimpleDateFormat("d MMM, HH:mm", Locale.US).format(Date())
                context?.let {
                    RadarPulseCache.save(it.applicationContext, loaded)
                    RadarPulseWidget.updateAll(it.applicationContext)
                    SingleStockWidget.updateAll(it.applicationContext)
                }
            }
            problem = results.filter { it.second.isFailure }.joinToString("\n") {
                "${it.first}: ${it.second.exceptionOrNull()?.message}"
            }
        } finally {
            loading = false
        }
    }
}