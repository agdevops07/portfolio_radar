package com.portfolioradar.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/** The headline ratios at the top of a Screener.in company page. */
object Fundamentals {
    private val cache = java.util.concurrent.ConcurrentHashMap<String, List<Pair<String, String>>>()

    // Screener uses the BSE code for BSE-only companies.
    private val codes = mapOf("RAJESH.BO" to "544291")

    suspend fun load(ticker: String): List<Pair<String, String>> = withContext(Dispatchers.IO) {
        cache[ticker]?.let { return@withContext it }
        val symbol = codes[ticker] ?: ticker.substringBefore('.').removeSuffix("-SM")
        var best = emptyList<Pair<String, String>>()
        var failure: Throwable? = null
        for (path in listOf("$symbol/consolidated/", "$symbol/")) {
            val result = runCatching { parse(get("https://www.screener.in/company/$path")) }
            failure = result.exceptionOrNull() ?: failure
            val ratios = result.getOrDefault(emptyList())
            if (ratios.size > best.size) best = ratios
            // Companies without consolidated accounts show blanks there.
            if (ratios.any { it.first == "Stock P/E" }) break
        }
        if (best.isEmpty()) error(failure?.message ?: "No ratios found")
        cache[ticker] = best
        best
    }

    fun parse(html: String): List<Pair<String, String>> {
        val start = html.indexOf("id=\"top-ratios\"")
        if (start < 0) return emptyList()
        val list = html.substring(start, html.indexOf("</ul>", start).takeIf { it > 0 } ?: html.length)
        val name = Regex("class=\"name\"[^>]*>(.*?)</span>", RegexOption.DOT_MATCHES_ALL)
        return list.split("<li").drop(1).mapNotNull { item ->
            val match = name.find(item) ?: return@mapNotNull null
            val value = clean(item.substring(match.range.last + 1).substringBefore("</li>"))
            if (value.none { it.isDigit() }) null else clean(match.groupValues[1]) to value
        }
    }

    private fun clean(text: String) = text.replace(Regex("<[^>]*>"), " ")
        .replace("&#8377;", "₹").replace("&amp;", "&").replace("&nbsp;", " ")
        .replace(Regex("\\s+"), " ").trim()

    private fun get(address: String): String {
        val connection = URL(address).openConnection() as HttpURLConnection
        connection.connectTimeout = 8000
        connection.readTimeout = 8000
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
}