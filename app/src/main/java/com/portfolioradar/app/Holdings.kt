package com.portfolioradar.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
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
                it.ticker, it.quantity.toString(), it.buyPrice.toString().removeSuffix(".0"),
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

    /** True when the phone has changes that GitHub doesn't. */
    var pending by mutableStateOf(false)
        private set

    var busy by mutableStateOf(false)
        private set

    private fun prefs(context: Context) =
        context.getSharedPreferences("github", Context.MODE_PRIVATE)

    /** The GitHub file as last seen, rewritten in this app's CSV format. */
    private fun baseline(context: Context): String? =
        prefs(context).getString("csv", null)?.let { normalise(it) }

    private fun normalise(text: String): String =
        runCatching { toCsv(parseHoldings(text)) }.getOrDefault(text)

    private fun refreshPending(context: Context) {
        val base = baseline(context)
        pending = if (base == null) File(context.filesDir, FILE_NAME).exists()
        else base != toCsv(lots)
    }

    fun hasToken(context: Context) = token(context) != null

    fun setToken(context: Context, value: String) {
        prefs(context).edit().putString("token", Secret.encrypt(value.trim())).apply()
    }

    private fun token(context: Context): String? =
        prefs(context).getString("token", null)
            ?.let { runCatching { Secret.decrypt(it) }.getOrNull() }

    private fun api(token: String) = GitHubHoldings(
        "agdevops07", "portfolio-tracker-gh", "data/my_portfolio.csv", token
    )

    /** Uses the API when there is a token, as the raw link can lag behind a commit. */
    private suspend fun fetch(context: Context): String =
        token(context)?.let { api(it).load().text }
            ?: withContext(Dispatchers.IO) { download() }

    /**
     * Takes the GitHub copy when it has changed. Never overwrites changes
     * that haven't been sent, unless discard is true.
     */
    suspend fun sync(context: Context, discard: Boolean = false) {
        refreshPending(context)
        if (pending && !discard) return
        val now = System.currentTimeMillis()
        if (!discard && now - lastSync < 60_000) return
        lastSync = now
        try {
            val text = fetch(context)
            refreshPending(context) // an edit may have been made while downloading
            if (pending && !discard) return
            if (discard || text != prefs(context).getString("csv", null)) {
                val parsed = parseHoldings(text)
                require(parsed.isNotEmpty()) { "The file has no holdings" }
                save(context, parsed)
                prefs(context).edit().putString("csv", text).apply()
                refreshPending(context)
            }
            loadError = null
        } catch (e: Exception) {
            lastSync = 0L
            loadError = "GitHub sync failed: ${e.message}"
        }
    }

    /** Lines added (+) and removed (-) compared with GitHub. */
    fun changes(context: Context): List<String> {
        val old = baseline(context)?.lines().orEmpty().filter { it.isNotBlank() }
        val new = toCsv(lots).lines().filter { it.isNotBlank() }
        val added = new.toMutableList().apply { old.forEach { remove(it) } }
        val removed = old.toMutableList().apply { new.forEach { remove(it) } }
        return removed.map { "- $it" } + added.map { "+ $it" }
    }

    /** Commits all local changes to GitHub as one commit. */
    suspend fun push(context: Context): String = withContext(NonCancellable) {
        val key = checkNotNull(token(context)) { "Add your GitHub token first" }
        busy = true
        try {
            val remote = api(key).load()
            val text = toCsv(lots)
            if (normalise(remote.text) != text) {
                check(normalise(remote.text) == baseline(context)) {
                    "GitHub has newer changes. Export your copy, tap Discard, then redo your edits."
                }
                val lines = changes(context)
                val tickers = lines.map { it.drop(2).substringBefore(',') }.distinct()
                val message = "Update holdings: ${tickers.joinToString()}\n\n" +
                        lines.joinToString("\n")
                api(key).save(text, remote.sha, message)
            }
            prefs(context).edit().putString("csv", text).apply()
            refreshPending(context)
            "GitHub is up to date."
        } finally {
            busy = false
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
        refreshPending(context)
    }

    fun save(context: Context, updated: List<Lot>) {
        val temp = File(context.filesDir, "$FILE_NAME.tmp")
        temp.writeText(toCsv(updated))
        check(temp.renameTo(File(context.filesDir, FILE_NAME))) { "Couldn't save holdings" }
        lots = updated
        loadError = null
        refreshPending(context)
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

/** Encrypts the token with a key that stays inside the Android Keystore. */
private object Secret {
    private const val ALIAS = "github_token"

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as SecretKey?)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(
            ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            .apply { init(spec) }.generateKey()
    }

    fun encrypt(text: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val bytes = cipher.iv + cipher.doFinal(text.toByteArray())
        return Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    fun decrypt(stored: String): String {
        val bytes = Base64.decode(stored, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
        return String(cipher.doFinal(bytes, 12, bytes.size - 12))
    }
}