package com.portfolioradar.app

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.core.view.WindowCompat
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import java.util.Locale

private const val PREFS_NAME = "portfolio_radar"
private const val SNAPSHOT_KEY = "imported_snapshot"

// Compose redraws anything that reads these colours when darkMode changes.
internal var darkMode by mutableStateOf(true)

/** Privacy switch for rupee amounts inside the app. */
internal var hideAmounts by mutableStateOf(false)
internal fun masked(text: String): String = if (hideAmounts) "₹••••" else text

internal val Background: Color get() = if (darkMode) Color(0xFF000000) else Color(0xFFF4F5F7)
internal val CardColor: Color get() = if (darkMode) Color(0xFF141416) else Color(0xFFFFFFFF)
internal val InsetColor: Color get() = if (darkMode) Color(0xFF202024) else Color(0xFFECEEF2)
internal val Outline: Color get() = if (darkMode) Color(0xFF2E2E34) else Color(0xFFDCDFE5)
internal val Accent: Color get() = if (darkMode) Color(0xFF7AA2FF) else Color(0xFF2F5BEA)
internal val Positive: Color get() = if (darkMode) Color(0xFF34D399) else Color(0xFF0A7D4B)
internal val Negative: Color get() = if (darkMode) Color(0xFFFB7185) else Color(0xFFC62F3E)
internal val Warning: Color get() = if (darkMode) Color(0xFFFBBF24) else Color(0xFF915B00)
internal val TextPrimary: Color get() = if (darkMode) Color(0xFFF5F5F7) else Color(0xFF121317)
internal val TextSecondary: Color get() = if (darkMode) Color(0xFFA1A1AA) else Color(0xFF575D69)

private val stockOrder = listOf(
    "FIEMIND", "HALDYNGL", "INFOBEAN", "JASH", "RACLGEAR",
    "SSEGL", "VIVIANA", "NRBBEARING", "REMSONSIND", "TIMETECHNO"
)

data class StockSnapshot(
    val symbol: String,
    val company: String,
    val close: Double,
    val change: Double,
    val sma20Pct: Double,
    val sma50Pct: Double,
    val sma200Pct: Double,
    val stage: String,
    val rsiDaily: Double,
    val rsiWeekly: Double,
    val macdValue: Double,
    val macdSignal: Double,
    val adx: Double,
    val atrPercent: Double,
    val high52: Double,
    val low52: Double,
    val volumeRatio: Double,
    val relativeStrength: String,
    val support: Double,
    val resistance: Double,
    val emaCross: String,
    val trend: String
)

private enum class StageFilter(val label: String) {
    ALL("All"), ADVANCING("Stage 2"), DECLINING("Stage 4"), OTHER("Other");

    fun matches(stock: StockSnapshot): Boolean = when (this) {
        ALL -> true
        ADVANCING -> stock.stage.startsWith("Stage 2")
        DECLINING -> stock.stage.startsWith("Stage 4")
        OTHER -> !ADVANCING.matches(stock) && !DECLINING.matches(stock)
    }
}

private enum class SortMode(val label: String) {
    WATCHLIST("Watchlist"), CHANGE("Day change"), RSI("Daily RSI"), SMA200("vs 200D")
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        HoldingsStore.load(this)
        QuoteStore.load(this)
        PortfolioWidget.schedule(this)
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 1)
        }
        lifecycleScope.launch { HoldingsStore.sync(applicationContext) }

        val themePrefs = getSharedPreferences("theme", Context.MODE_PRIVATE)
        darkMode = themePrefs.getBoolean("dark", true)
        hideAmounts = themePrefs.getBoolean("hide", false)

        setContent {
            SideEffect {
                window.statusBarColor = Background.toArgb()
                window.navigationBarColor = CardColor.toArgb()
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !darkMode
                    isAppearanceLightNavigationBars = !darkMode
                }
            }
            val base = if (darkMode) darkColorScheme() else lightColorScheme()
            MaterialTheme(
                colorScheme = base.copy(
                    primary = Accent,
                    onPrimary = if (darkMode) Color.Black else Color.White,
                    background = Background,
                    onBackground = TextPrimary,
                    surface = CardColor,
                    onSurface = TextPrimary,
                    onSurfaceVariant = TextSecondary,
                    surfaceContainerHigh = CardColor,
                    outline = Outline
                )
            ) {
                Surface(modifier = Modifier.fillMaxSize(), color = Background) {
                    AppTabs(this@MainActivity)
                }
            }
        }
    }
}

private val TAB_TITLES = listOf("Portfolio", "Radar", "Holdings")

@Composable
private fun AppTabs(context: Context) {
    var tab by rememberSaveable { mutableStateOf(0) }
    // Keeps each tab's scroll position and filters while you switch.
    val saved = rememberSaveableStateHolder()
    val prefs = context.getSharedPreferences("theme", Context.MODE_PRIVATE)

    BackHandler(enabled = tab != 0) { tab = 0 }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().statusBarsPadding()
                .padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                TAB_TITLES[tab],
                modifier = Modifier.weight(1f),
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                color = TextPrimary
            )
            TextButton(onClick = {
                hideAmounts = !hideAmounts
                prefs.edit().putBoolean("hide", hideAmounts).apply()
            }) { Text(if (hideAmounts) "Show ₹" else "Hide ₹") }
            TextButton(onClick = {
                darkMode = !darkMode
                prefs.edit().putBoolean("dark", darkMode).apply()
            }) { Text(if (darkMode) "☀ Day" else "☾ Night") }
        }
        Box(Modifier.weight(1f).consumeWindowInsets(WindowInsets.navigationBars)) {
            saved.SaveableStateProvider(tab) {
                when (tab) {
                    0 -> PortfolioScreen()
                    1 -> Dashboard(context)
                    else -> HoldingsScreen()
                }
            }
        }
        NavigationBar(containerColor = CardColor) {
            TAB_TITLES.forEachIndexed { index, title ->
                NavigationBarItem(
                    selected = tab == index,
                    onClick = { tab = index },
                    icon = { TabIcon(index) },
                    label = { Text(title) }
                )
            }
        }
    }
}

/** Drawn here so no icon library is needed. */
@Composable
private fun TabIcon(index: Int) {
    val color = LocalContentColor.current
    Canvas(Modifier.size(22.dp)) {
        val w = 2.dp.toPx()
        val line = Stroke(w)
        when (index) {
            0 -> {
                drawCircle(color, size.minDimension / 2 - w, style = line)
                drawLine(color, center, Offset(center.x, w), w)
                drawLine(color, center, Offset(size.width - w, center.y), w)
            }
            1 -> {
                drawCircle(color, size.minDimension / 2 - w, style = line)
                drawCircle(color, size.minDimension / 5, style = line)
                drawLine(color, center, Offset(size.width * 0.82f, size.height * 0.18f), w)
            }
            else -> listOf(0.25f, 0.5f, 0.75f).forEach {
                drawLine(color, Offset(w, size.height * it), Offset(size.width - w, size.height * it), w)
            }
        }
    }
}

private fun parseSnapshot(jsonText: String): Pair<String, List<StockSnapshot>> {
    val root = JSONObject(jsonText)
    val asOf = root.getString("asOf")

    require(asOf.matches(Regex("\\d{4}-\\d{2}-\\d{2}"))) {
        "The asOf date must use YYYY-MM-DD format."
    }

    val array = root.getJSONArray("stocks")
    require(array.length() == stockOrder.size) {
        "The import must contain exactly 10 stocks."
    }

    val parsed = mutableListOf<StockSnapshot>()

    for (i in 0 until array.length()) {
        val o = array.getJSONObject(i)
        val symbol = o.getString("symbol").uppercase()

        require(symbol in stockOrder) { "Unknown stock symbol: $symbol" }
        require(parsed.none { it.symbol == symbol }) { "Duplicate symbol: $symbol" }

        fun number(key: String): Double {
            val value = o.getDouble(key)
            require(value.isFinite()) { "$symbol: $key is not a valid number." }
            return value
        }

        val stock = StockSnapshot(
            symbol = symbol,
            company = o.getString("company"),
            close = number("close"),
            change = number("change"),
            sma20Pct = number("sma20Pct"),
            sma50Pct = number("sma50Pct"),
            sma200Pct = number("sma200Pct"),
            stage = o.getString("stage"),
            rsiDaily = number("rsiDaily"),
            rsiWeekly = number("rsiWeekly"),
            macdValue = number("macdValue"),
            macdSignal = number("macdSignal"),
            adx = number("adx"),
            atrPercent = number("atrPercent"),
            high52 = number("high52"),
            low52 = number("low52"),
            volumeRatio = number("volumeRatio"),
            relativeStrength = o.getString("relativeStrength"),
            support = number("support"),
            resistance = number("resistance"),
            emaCross = o.getString("emaCross"),
            trend = o.getString("trend")
        )

        require(stock.close > 0) { "$symbol: closing price must be positive." }
        require(stock.low52 > 0 && stock.high52 >= stock.low52) {
            "$symbol: invalid 52-week range."
        }
        require(stock.rsiDaily in 0.0..100.0 && stock.rsiWeekly in 0.0..100.0) {
            "$symbol: RSI must be between 0 and 100."
        }
        require(stock.adx in 0.0..100.0) { "$symbol: invalid ADX." }
        require(stock.atrPercent >= 0 && stock.volumeRatio >= 0) {
            "$symbol: ATR and volume ratio cannot be negative."
        }

        parsed.add(stock)
    }

    require(parsed.map { it.symbol }.toSet() == stockOrder.toSet()) {
        "One or more watchlist stocks are missing."
    }

    return Pair(asOf, stockOrder.map { symbol ->
        parsed.first { it.symbol == symbol }
    })
}

private fun saveSnapshot(context: Context, json: String) {
    context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .edit()
        .putString(SNAPSHOT_KEY, json)
        .apply()
}

private fun loadSavedSnapshot(context: Context): Pair<String, List<StockSnapshot>>? {
    val json = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .getString(SNAPSHOT_KEY, null) ?: return null

    return try {
        parseSnapshot(json)
    } catch (_: Exception) {
        null
    }
}

@Composable
fun Dashboard(context: Context) {
    val saved = remember { loadSavedSnapshot(context) }
    var imported by remember { mutableStateOf(saved?.second ?: emptyList()) }
    var asOf by remember { mutableStateOf(saved?.first.orEmpty()) }
    var live by rememberSaveable { mutableStateOf(true) }
    var refreshTaps by remember { mutableStateOf(0) }
    val stocks = if (live) LiveRadar.stocks else imported
    val tickers = HoldingsStore.lots.map { it.ticker }.distinct()
    var handled by remember { mutableStateOf(0) }

    LaunchedEffect(live, refreshTaps, tickers) {
        if (live) {
            val tapped = refreshTaps > handled
            handled = refreshTaps
            LiveRadar.refresh(force = tapped)
        }
    }

    var filter by rememberSaveable { mutableStateOf(StageFilter.ALL) }
    var sort by rememberSaveable { mutableStateOf(SortMode.WATCHLIST) }
    var showImport by remember { mutableStateOf(false) }
    var importSuccess by remember { mutableStateOf("") }

    val visible = remember(stocks, filter, sort) {
        val filtered = stocks.filter { filter.matches(it) }
        when (sort) {
            SortMode.WATCHLIST -> filtered
            SortMode.CHANGE -> filtered.sortedByDescending { it.change }
            SortMode.RSI -> filtered.sortedByDescending { it.rsiDaily }
            SortMode.SMA200 -> filtered.sortedByDescending {
                if (it.sma200Pct.isNaN()) -Double.MAX_VALUE else it.sma200Pct
            }
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Header(
                subtitle = if (live) LiveRadar.status else if (asOf.isBlank()) "Nothing imported yet" else "Imported snapshot $asOf",
                refreshLabel = when {
                    !live -> null
                    LiveRadar.loading -> "Loading…"
                    else -> "Refresh"
                },
                onRefresh = { if (!LiveRadar.loading) refreshTaps++ },
                onImport = {
                    importSuccess = ""
                    showImport = true
                }
            )
        }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill("Live", live, Modifier.weight(1f)) { live = true }
                Pill("Imported", !live, Modifier.weight(1f)) { live = false }
            }
        }

        if (live && LiveRadar.problem.isNotBlank()) {
            item { Banner("Couldn't load:\n${LiveRadar.problem}", Warning) }
        }
        if (!live && importSuccess.isNotBlank()) {
            item { Banner(importSuccess, Accent) }
        }

        if (stocks.isNotEmpty()) item { Summary(stocks) }

        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StageFilter.values().forEach { option ->
                        val count = stocks.count { option.matches(it) }
                        Pill(
                            text = "${option.label} $count",
                            selected = filter == option,
                            modifier = Modifier.weight(1f),
                            onClick = { filter = option }
                        )
                    }
                }
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Sort", fontSize = 12.sp, color = TextSecondary)
                    SortMode.values().forEach { option ->
                        Pill(
                            text = option.label,
                            selected = sort == option,
                            onClick = { sort = option }
                        )
                    }
                }
            }
        }

        if (visible.isEmpty()) {
            item {
                Text(
                    when {
                        stocks.isNotEmpty() -> "No stocks in this group."
                        !live -> "Tap Import to paste a StockScans snapshot."
                        LiveRadar.loading -> "Loading technicals…"
                        HoldingsStore.lots.isEmpty() -> "Add holdings to see their technicals."
                        else -> "Nothing loaded. Check your connection and tap Refresh."
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(32.dp),
                    textAlign = TextAlign.Center,
                    color = TextSecondary
                )
            }
        }

        items(visible, key = { it.symbol }) { stock ->
            StockCard(stock)
        }
    }

    if (showImport) {
        ImportDialog(
            onDismiss = { showImport = false },
            onImport = { text ->
                val result = parseSnapshot(text)
                saveSnapshot(context, JSONObject(text).toString())
                imported = result.second
                live = false
                asOf = result.first
                importSuccess = "Imported 10 stocks successfully."
                showImport = false
            }
        )
    }
}

@Composable
private fun Header(
    subtitle: String,
    refreshLabel: String?,
    onRefresh: () -> Unit,
    onImport: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                "Technicals",
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                color = TextPrimary
            )
            Text(subtitle, fontSize = 12.sp, color = TextSecondary)
        }
        if (refreshLabel != null) {
            TextButton(onClick = onRefresh) { Text(refreshLabel) }
        }
        Button(onClick = onImport, contentPadding = PaddingValues(horizontal = 16.dp)) {
            Text("Import")
        }
    }
}

@Composable
private fun Banner(message: String, color: Color) {
    Text(
        message,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(color.copy(alpha = 0.12f))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        fontSize = 12.sp,
        color = color
    )
}

@Composable
private fun Summary(stocks: List<StockSnapshot>) {
    val gainers = stocks.count { it.change > 0 }
    val losers = stocks.count { it.change < 0 }
    val average = if (stocks.isEmpty()) 0.0 else stocks.sumOf { it.change } / stocks.size
    val above200 = stocks.count { it.sma200Pct > 0 }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(CardColor)
            .padding(14.dp)
    ) {
        // Simple average of the day's % changes, not weighted by holding size.
        Stat("Avg. change", "${signed(average)}%", toneOf(average), Modifier.weight(1f))
        Stat("Up / Down", "$gainers / $losers", TextPrimary, Modifier.weight(1f))
        Stat("Above 200D", "$above200 of ${stocks.size}", TextPrimary, Modifier.weight(1f))
    }
}

@Composable
internal fun Stat(label: String, value: String, color: Color, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        Text(label, fontSize = 11.sp, color = TextSecondary)
        Text(value, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = color)
    }
}

@Composable
internal fun Pill(
    text: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(50)
    Box(
        modifier = modifier
            .clip(shape)
            .background(if (selected) Accent.copy(alpha = 0.18f) else Color.Transparent)
            .border(1.dp, if (selected) Accent else Outline, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 9.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text,
            fontSize = 12.sp,
            color = if (selected) Accent else TextSecondary,
            maxLines = 1
        )
    }
}

@Composable
fun StockCard(stock: StockSnapshot) {
    var expanded by rememberSaveable { mutableStateOf(false) }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable { expanded = !expanded },
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = CardColor),
        border = BorderStroke(1.dp, Outline)
    ) {
        Column(
            modifier = Modifier
                .animateContentSize()
                .padding(14.dp)
        ) {
            Row(verticalAlignment = Alignment.Top) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        stock.symbol,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = TextPrimary
                    )
                    Text(
                        stock.company,
                        fontSize = 12.sp,
                        color = TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.width(8.dp))
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        "₹${money(stock.close)}",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = TextPrimary
                    )
                    Tag("${signed(stock.change)}%", toneOf(stock.change))
                }
            }

            Spacer(Modifier.height(10.dp))
            Tag(stock.stage, stageColor(stock))

            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SmaBox("vs 20D", stock.sma20Pct, Modifier.weight(1f))
                SmaBox("vs 50D", stock.sma50Pct, Modifier.weight(1f))
                SmaBox("vs 200D", stock.sma200Pct, Modifier.weight(1f))
            }

            Spacer(Modifier.height(10.dp))
            Row {
                Text(
                    "RSI daily ${money(stock.rsiDaily)}",
                    modifier = Modifier.weight(1f),
                    fontSize = 12.sp,
                    color = TextSecondary
                )
                Text(
                    "Weekly ${money(stock.rsiWeekly)}",
                    fontSize = 12.sp,
                    color = TextSecondary
                )
            }

            if (expanded) {
                Spacer(Modifier.height(14.dp))
                HorizontalDivider(color = Outline)
                Spacer(Modifier.height(12.dp))

                StockChart(stock.symbol)
                Spacer(Modifier.height(12.dp))
                FundamentalsCard(stock.symbol)
                Spacer(Modifier.height(12.dp))
                RangeBar("52-week range", stock.low52, stock.high52, stock.close)
                Spacer(Modifier.height(12.dp))
                RangeBar("Support to resistance", stock.support, stock.resistance, stock.close)

                Spacer(Modifier.height(14.dp))
                MetricPair("MACD / Signal", "${money(stock.macdValue)} / ${money(stock.macdSignal)}",
                    "ADX", money(stock.adx))
                MetricPair("ATR", "${money(stock.atrPercent)}%",
                    "Volume vs avg", "${money(stock.volumeRatio)}x")

                MetricLine("EMA cross", stock.emaCross)
                MetricLine("Relative strength", stock.relativeStrength)
                MetricLine("1Y trend", stock.trend)
            }

            Spacer(Modifier.height(8.dp))
            Text(
                if (expanded) "Show less ▲" else "Details ▼",
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.Center,
                fontSize = 11.sp,
                color = Accent
            )
        }
    }
}

@Composable
private fun Tag(text: String, color: Color) {
    Text(
        text,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(color.copy(alpha = 0.14f))
            .padding(horizontal = 8.dp, vertical = 3.dp),
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        color = color
    )
}

@Composable
private fun SmaBox(label: String, value: Double, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(InsetColor)
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(label, fontSize = 10.sp, color = TextSecondary)
        Text(
            "${signed(value)}%",
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = toneOf(value)
        )
    }
}

@Composable
private fun RangeBar(title: String, low: Double, high: Double, current: Double) {
    // The marker stays at an end if the price is outside the range.
    val fraction = if (high > low && current.isFinite()) {
        ((current - low) / (high - low)).toFloat().coerceIn(0f, 1f)
    } else {
        0.5f
    }

    Column {
        Text(title, fontSize = 11.sp, color = TextSecondary)
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(16.dp)
        ) {
            val radius = 6.dp.toPx()
            val track = 4.dp.toPx()
            val top = (size.height - track) / 2
            val x = radius + (size.width - radius * 2) * fraction

            drawRoundRect(
                color = InsetColor,
                topLeft = Offset(0f, top),
                size = size.copy(height = track),
                cornerRadius = CornerRadius(track / 2)
            )
            drawCircle(Accent, radius, Offset(x, size.height / 2))
        }
        Row {
            Text(
                "₹${money(low)}",
                modifier = Modifier.weight(1f),
                style = TextStyle(fontSize = 11.sp, color = TextPrimary)
            )
            Text("₹${money(high)}", style = TextStyle(fontSize = 11.sp, color = TextPrimary))
        }
    }
}

@Composable
private fun MetricPair(label1: String, value1: String, label2: String, value2: String) {
    Row {
        Box(Modifier.weight(1f)) { MetricLine(label1, value1) }
        Box(Modifier.weight(1f)) { MetricLine(label2, value2) }
    }
}

@Composable
fun MetricLine(label: String, value: String) {
    Column(modifier = Modifier.padding(vertical = 4.dp)) {
        Text(label, fontSize = 11.sp, color = TextSecondary)
        Text(value, fontSize = 13.sp, color = TextPrimary)
    }
}

@Composable
private fun ImportDialog(onDismiss: () -> Unit, onImport: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Import StockScans JSON") },
        text = {
            Column {
                Text("Paste the complete JSON snapshot for all 10 watchlist stocks.", fontSize = 13.sp)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = text,
                    onValueChange = {
                        text = it
                        error = ""
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(260.dp),
                    placeholder = { Text("Paste JSON here…", fontSize = 12.sp) },
                    textStyle = TextStyle(fontSize = 11.sp),
                    isError = error.isNotBlank()
                )
                if (error.isNotBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Text(error, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = text.isNotBlank(),
                onClick = {
                    try {
                        onImport(text)
                    } catch (e: Exception) {
                        error = e.message ?: "Invalid JSON. Please check the data."
                    }
                }
            ) {
                Text("Import")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

internal fun toneOf(value: Double): Color = when {
    value > 0 -> Positive
    value < 0 -> Negative
    else -> TextSecondary
}

private fun stageColor(stock: StockSnapshot): Color = when {
    StageFilter.ADVANCING.matches(stock) -> Positive
    StageFilter.DECLINING.matches(stock) -> Negative
    else -> Warning
}

/** Indian digit grouping: 12,34,567.89 */
fun money(value: Double): String {
    if (!value.isFinite()) return "—"
    val plain = String.format(Locale.US, "%.2f", kotlin.math.abs(value))
    val whole = plain.substringBefore('.')
    val grouped = if (whole.length <= 3) {
        whole
    } else {
        val head = whole.dropLast(3).reversed().chunked(2).joinToString(",").reversed()
        "$head,${whole.takeLast(3)}"
    }
    val minus = if (value < 0 && plain != "0.00") "-" else ""
    return "$minus$grouped.${plain.substringAfter('.')}"
}

fun signed(value: Double): String =
    if (value > 0) "+${money(value)}" else money(value)

/** Whole rupees, for portfolio amounts. */
fun whole(value: Double): String = money(kotlin.math.round(value)).substringBefore('.')

/** Puts the sign before the rupee symbol: +₹1,250.00 */
fun signedRupees(value: Double): String {
    val text = whole(value)
    return when {
        text.startsWith("-") -> "-₹${text.drop(1)}"
        value > 0 -> "+₹$text"
        else -> "₹$text"
    }
}