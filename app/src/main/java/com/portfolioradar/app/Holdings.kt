package com.portfolioradar.app

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class Lot(
    val ticker: String,
    val quantity: Int,
    val buyPrice: Double,
    val buyDate: String,
    val holder: String,
    val user: String
)

/** All lots of one stock combined. */
data class Position(val ticker: String, val quantity: Int, val invested: Double) {
    val averagePrice: Double get() = invested / quantity
}

private const val CSV_HEADER = "ticker,quantity,weighted_avg_buy_price,buy_date,Holder,User"
private val TICKER_PATTERN = Regex("[A-Z0-9&_.\\-]+")

/** Checks one lot's fields; the error message says which one is wrong. */
fun makeLot(
    ticker: String,
    quantity: String,
    price: String,
    date: String,
    holder: String,
    user: String
): Lot {
    val symbol = ticker.trim().uppercase()
    require(TICKER_PATTERN.matches(symbol)) { "Enter a Yahoo ticker such as JASH.NS" }
    val count = quantity.trim().replace(",", "").toIntOrNull()
    require(count != null && count > 0) { "Quantity must be a whole number above 0" }
    val cost = price.trim().replace(",", "").toDoubleOrNull()
    require(cost != null && cost.isFinite() && cost > 0) { "Buy price must be a number above 0" }
    require(holder.isNotBlank()) { "Holder is required" }
    require(user.isNotBlank()) { "User is required" }
    return Lot(symbol, count, cost, date.trim(), holder.trim(), user.trim())
}

/** Splits one CSV line, allowing quoted fields that contain commas. */
private fun splitCsv(line: String): List<String> {
    val fields = mutableListOf<String>()
    val current = StringBuilder()
    var quoted = false
    var i = 0
    while (i < line.length) {
        val c = line[i]
        when {
            c == '"' && quoted && i + 1 < line.length && line[i + 1] == '"' -> {
                current.append('"')
                i++
            }
            c == '"' -> quoted = !quoted
            c == ',' && !quoted -> {
                fields.add(current.toString())
                current.clear()
            }
            else -> current.append(c)
        }
        i++
    }
    fields.add(current.toString())
    return fields
}

fun parseHoldings(text: String): List<Lot> =
    text.removePrefix("\uFEFF").lines().mapIndexedNotNull { index, line ->
        if (line.isBlank() || line.trim().startsWith("ticker", ignoreCase = true)) {
            null
        } else {
            val c = splitCsv(line)
            try {
                require(c.size >= 6) { "Expected 6 columns" }
                makeLot(c[0], c[1], c[2], c[3], c[4], c[5])
            } catch (e: IllegalArgumentException) {
                throw IllegalArgumentException("Line ${index + 1}: ${e.message}")
            }
        }
    }

private fun quote(value: String): String =
    if (value.any { it == ',' || it == '"' }) "\"${value.replace("\"", "\"\"")}\"" else value

fun toCsv(lots: List<Lot>): String = buildString {
    appendLine(CSV_HEADER)
    lots.forEach {
        appendLine(
            listOf(
                it.ticker, it.quantity.toString(), it.buyPrice.toString(),
                it.buyDate, it.holder, it.user
            ).joinToString(",") { field -> quote(field) }
        )
    }
}

// No screen code here, so a home screen widget can call load() and read the same data.
object HoldingsStore {
    private const val FILE_NAME = "holdings.csv"

    var lots by mutableStateOf<List<Lot>>(emptyList())
        private set

    var loadError by mutableStateOf<String?>(null)
        private set

    private const val GITHUB_CSV = "https://raw.githubusercontent.com/" +
            "agdevops07/portfolio-tracker-gh/main/data/my_portfolio.csv"
    private var lastSync = 0L

    /**
     * Replaces the holdings when the file on GitHub has changed since the last sync.
     * If the download fails, the saved copy stays.
     */
    suspend fun sync(context: Context) {
        val now = System.currentTimeMillis()
        if (now - lastSync < 60_000) return
        lastSync = now
        try {
            val text = withContext(Dispatchers.IO) { download() }
            val prefs = context.getSharedPreferences("github", Context.MODE_PRIVATE)
            if (text != prefs.getString("csv", null)) {
                val parsed = parseHoldings(text)
                require(parsed.isNotEmpty()) { "The file has no holdings" }
                save(context, parsed)
                prefs.edit().putString("csv", text).apply()
            }
            loadError = null
        } catch (e: Exception) {
            lastSync = 0L
            loadError = "GitHub sync failed: ${e.message}"
        }
    }

    private fun download(): String {
        val url = URL("$GITHUB_CSV?_=${System.currentTimeMillis() / 60_000}")
        val connection = url.openConnection() as HttpURLConnection
        connection.useCaches = false
        connection.connectTimeout = 8000
        connection.readTimeout = 8000
        try {
            check(connection.responseCode == 200) { "HTTP ${connection.responseCode}" }
            return connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    fun load(context: Context) {
        val file = File(context.filesDir, FILE_NAME)
        lots = if (!file.exists()) {
            parseHoldings(DEFAULT_HOLDINGS_CSV)
        } else {
            try {
                parseHoldings(file.readText())
            } catch (e: Exception) {
                // Keep the unreadable file so the next save doesn't destroy it.
                file.copyTo(File(context.filesDir, "holdings.bad.csv"), overwrite = true)
                loadError = "Saved holdings couldn't be read (${e.message}). Showing defaults."
                parseHoldings(DEFAULT_HOLDINGS_CSV)
            }
        }
    }

    fun save(context: Context, updated: List<Lot>) {
        val temp = File(context.filesDir, "$FILE_NAME.tmp")
        temp.writeText(toCsv(updated))
        check(temp.renameTo(File(context.filesDir, FILE_NAME))) { "Couldn't save holdings" }
        lots = updated
        loadError = null
        PortfolioWidget.updateAll(context)
    }
}

/** A null holder or user means "all". */
fun positions(holder: String?, user: String?): List<Position> = HoldingsStore.lots
    .filter { (holder == null || it.holder == holder) && (user == null || it.user == user) }
    .groupBy { it.ticker }
    .map { (ticker, lots) ->
        Position(ticker, lots.sumOf { it.quantity }, lots.sumOf { it.quantity * it.buyPrice })
    }