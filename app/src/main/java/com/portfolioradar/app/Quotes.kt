package com.portfolioradar.app

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Last fetched prices, saved so the app and widgets have them after a restart. */
object QuoteStore {
    private const val PREFS = "quotes"

    var quotes by mutableStateOf<Map<String, Quote>>(emptyMap())
        private set
    var fetchedAt by mutableStateOf(0L)
        private set
    var failed by mutableStateOf<List<String>>(emptyList())
        private set
    var error by mutableStateOf<String?>(null)
        private set

    fun load(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val json = JSONObject(prefs.getString("data", "{}") ?: "{}")
        quotes = json.keys().asSequence().associateWith { ticker ->
            val q = json.getJSONObject(ticker)
            Quote(q.getDouble("price"), if (q.has("prev")) q.getDouble("prev") else null)
        }
        fetchedAt = prefs.getLong("at", 0L)
        failed = prefs.getString("failed", "").orEmpty().split(",").filter { it.isNotBlank() }
    }

    fun update(context: Context, tickers: List<String>, result: FetchResult) {
        // A ticker that failed keeps its previous price and is listed in `failed`.
        quotes = quotes + result.quotes
        failed = tickers - result.quotes.keys
        error = result.error
        if (result.quotes.isNotEmpty()) fetchedAt = System.currentTimeMillis()

        val json = JSONObject()
        quotes.forEach { (ticker, q) ->
            val item = JSONObject().put("price", q.price)
            q.previousClose?.let { item.put("prev", it) }
            json.put(ticker, item)
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("data", json.toString())
            .putLong("at", fetchedAt)
            .putString("failed", failed.joinToString(","))
            .apply()
    }

    fun timeText(): String =
        if (fetchedAt == 0L) {
            "No prices yet"
        } else {
            SimpleDateFormat("d MMM, HH:mm:ss", Locale.US)
                .apply { timeZone = TimeZone.getTimeZone("Asia/Kolkata") }
                .format(Date(fetchedAt)) + " IST"
        }
}

/** The one place prices are fetched, for both the app and the widgets. */
object Refresher {
    private val mutex = Mutex()

    suspend fun refresh(context: Context) = mutex.withLock {
        AppSettings.load(context)
        HoldingsStore.sync(context)
        val holdingsTickers = HoldingsStore.lots.map { it.ticker }.distinct()
        WatchStore.load(context)
        val wanted = (holdingsTickers + WatchStore.tickers()).distinct()
        val tickers = if (RadarPulseWidget.hasWidgets(context)) {
            (wanted + NIFTY_TICKER).distinct()
        } else {
            wanted
        }
        QuoteStore.update(context, tickers, YahooFinance.fetchAll(tickers))
        PortfolioWidget.updateAll(context)
        // An alert problem must never break a price refresh.
        runCatching { Alerts.check(context) }
    }
}