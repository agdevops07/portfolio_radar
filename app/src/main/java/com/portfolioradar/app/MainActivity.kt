package com.portfolioradar.app

import android.content.Context
import android.os.Bundle
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.unit.Density
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.shape.CircleShape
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

internal val Background: Color get() = Color(shades.background)
internal val CardColor: Color get() = Color(shades.card)
internal val InsetColor: Color get() = Color(shades.inset)
internal val Outline: Color get() = Color(shades.outline)
internal val Accent: Color get() = Color(shades.accent)
internal val Positive: Color get() =
    if (AppSettings.colorBlind) Color(if (darkMode) 0xFF38BDF8 else 0xFF0369A1)
    else if (darkMode) Color(0xFF22C55E) else Color(0xFF059669)
internal val Negative: Color get() =
    if (AppSettings.colorBlind) Color(if (darkMode) 0xFFFB923C else 0xFFC2410C)
    else if (darkMode) Color(0xFFF43F5E) else Color(0xFFE11D48)
internal val Warning: Color get() =
    if (AppSettings.colorBlind) Color(if (darkMode) 0xFFFDE047 else 0xFF7C5E00)
    else if (darkMode) Color(0xFFF59E0B) else Color(0xFFB45309)
internal val TextPrimary: Color get() = if (darkMode) Color(0xFFF1F5F9) else Color(0xFF0F172A)
internal val TextSecondary: Color get() = if (darkMode) Color(0xFF94A3B8) else Color(0xFF64748B)
internal const val TABULAR_NUMS = "tnum"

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

private var pendingTab by mutableStateOf<Int?>(null)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        readOpenTab(intent)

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
        compactView = themePrefs.getBoolean("compact", false)
        colorTheme = ColorTheme.values().firstOrNull { it.name == themePrefs.getString("color", null) }
            ?: ColorTheme.OCEAN
        AppSettings.load(this)
        if (savedInstanceState == null) Freshness.reset()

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
                shapes = Shapes(
                    extraSmall = RoundedCornerShape(12.dp),
                    small = RoundedCornerShape(12.dp),
                    medium = RoundedCornerShape(16.dp),
                    large = RoundedCornerShape(16.dp),
                    extraLarge = RoundedCornerShape(20.dp)
                ),
                colorScheme = base.copy(
                    primary = Accent,
                    onPrimary = if (darkMode) Color.Black else Color.White,
                    background = Background,
                    onBackground = TextPrimary,
                    surface = CardColor,
                    onSurface = TextPrimary,
                    onSurfaceVariant = TextSecondary,
                    surfaceContainerHigh = CardColor,
                    surfaceContainer = CardColor,
                    surfaceContainerLow = CardColor,
                    surfaceContainerHighest = InsetColor,
                    surfaceVariant = InsetColor,
                    surfaceTint = CardColor,
                    primaryContainer = InsetColor,
                    onPrimaryContainer = TextPrimary,
                    secondaryContainer = InsetColor,
                    onSecondaryContainer = TextPrimary,
                    outlineVariant = Outline,
                    outline = Outline
                )
            ) {
                Surface(modifier = Modifier.fillMaxSize(), color = Background) {
                    // Compact draws every page a size smaller, so more fits and nothing is squeezed.
                    val normal = LocalDensity.current
                    val density = if (compactView) Density(normal.density * 0.85f, normal.fontScale) else normal
                    CompositionLocalProvider(LocalDensity provides density) {
                        AppTabs(this@MainActivity)
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        readOpenTab(intent)
    }

    private fun readOpenTab(intent: android.content.Intent?) {
        if (intent?.hasExtra(EXTRA_OPEN_TAB) == true) {
            pendingTab = intent.getIntExtra(EXTRA_OPEN_TAB, 0).coerceIn(0, TAB_TITLES.lastIndex)
            intent.removeExtra(EXTRA_OPEN_TAB)
        }
    }
}

private val TAB_TITLES = listOf("Portfolio", "Radar", "Settings", "Watch", "Home", "Scans")

@Composable
private fun AppTabs(context: Context) {
    var tab by rememberSaveable { mutableStateOf(4) }
    LaunchedEffect(pendingTab) {
        pendingTab?.let {
            StockNav.ticker = null
            tab = it
            pendingTab = null
        }
    }
    // Keeps each tab's scroll position and filters while you switch.
    val saved = rememberSaveableStateHolder()
    val prefs = context.getSharedPreferences("theme", Context.MODE_PRIVATE)

    BackHandler(enabled = tab != 4) { tab = 4 }

    Column(modifier = Modifier.fillMaxSize()) {
        if (StockNav.ticker != null || StockNav.subPage) {
            Spacer(Modifier.statusBarsPadding())
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Background)
                    .statusBarsPadding()
                    .padding(start = 16.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        TAB_TITLES[tab],
                        fontSize = 23.sp,
                        fontWeight = FontWeight.Bold,
                        color = TextPrimary,
                        letterSpacing = (-0.4).sp
                    )
                    if (tab == 0) Text(
                        (if (Market.isOpen()) "● " else "○ ") + QuoteStore.timeText(),
                        fontSize = 10.sp,
                        maxLines = 1,
                        color = if (Market.isOpen()) Positive else TextSecondary
                    )
                }
                if (tab == 0) HeaderToggleChip(if (portfolioLoading) "…" else "↻", portfolioLoading) {
                    if (!portfolioLoading) portfolioRefresh++
                }
                HeaderIcon("compact", compactView, "Compact view") {
                    compactView = !compactView
                    prefs.edit().putBoolean("compact", compactView).apply()
                }
                HeaderIcon("eye", hideAmounts, if (hideAmounts) "Show amounts" else "Hide amounts") {
                    hideAmounts = !hideAmounts
                    prefs.edit().putBoolean("hide", hideAmounts).apply()
                    PortfolioWidget.updateAll(context)
                }
                HeaderIcon("gear", tab == 2, "Settings") { tab = 2 }
            }
        }
        HorizontalDivider(color = Outline.copy(alpha = 0.7f))
        Box(Modifier.weight(1f).consumeWindowInsets(WindowInsets.navigationBars)) {
            val open = StockNav.ticker
            if (open != null) StockScreen(open) else saved.SaveableStateProvider(tab) {
                when (tab) {
                    0 -> PortfolioScreen()
                    1 -> Dashboard(context)
                    3 -> WatchScreen()
                    4 -> MarketScreen { tab = 0 }
                    5 -> ScansScreen()
                    else -> SettingsScreen()
                }
            }
        }
        HorizontalDivider(color = Outline.copy(alpha = 0.8f))
        NavigationBar(
            containerColor = CardColor,
            tonalElevation = 0.dp
        ) {
            listOf(4, 0, 1, 5, 3).forEach { index ->
                val title = TAB_TITLES[index]
                NavigationBarItem(
                    selected = tab == index,
                    onClick = { StockNav.ticker = null; tab = index },
                    icon = { TabIcon(index) },
                    label = {
                        Text(
                            title,
                            fontSize = 11.sp,
                            fontWeight = if (tab == index) FontWeight.SemiBold else FontWeight.Medium
                        )
                    },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = Accent,
                        selectedTextColor = Accent,
                        indicatorColor = Accent.copy(alpha = 0.14f),
                        unselectedIconColor = TextSecondary,
                        unselectedTextColor = TextSecondary
                    )
                )
            }
        }
    }
}

@Composable
private fun HeaderToggleChip(label: String, active: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Text(
        label,
        modifier = Modifier
            .clip(shape)
            .background(if (active) Accent.copy(alpha = 0.16f) else CardColor)
            .border(1.dp, if (active) Accent else Outline, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 6.dp),
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
        color = if (active) Accent else TextSecondary,
        maxLines = 1
    )
}

/** A round header button with a drawn symbol. */
@Composable
private fun HeaderIcon(kind: String, active: Boolean, label: String, onClick: () -> Unit) {
    val color = if (active) Accent else TextSecondary
    Box(
        Modifier.size(36.dp).clip(CircleShape)
            .background(if (active) Accent.copy(alpha = 0.16f) else CardColor)
            .border(1.dp, if (active) Accent else Outline, CircleShape)
            .clickable(onClickLabel = label, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.size(19.dp)) {
            val w = 1.7.dp.toPx()
            val line = Stroke(w, cap = androidx.compose.ui.graphics.StrokeCap.Round)
            when (kind) {
                "eye" -> {
                    drawOval(color, Offset(w / 2, size.height * 0.22f),
                        androidx.compose.ui.geometry.Size(size.width - w, size.height * 0.56f), style = line)
                    drawCircle(color, size.minDimension * 0.13f, center)
                    // Struck through while amounts are hidden.
                    if (active) drawLine(color, Offset(w, size.height - w), Offset(size.width - w, w), w)
                }
                "compact" -> listOf(0.1f, 0.56f).forEach { x ->
                    listOf(0.1f, 0.56f).forEach { y ->
                        drawRect(color, Offset(size.width * x, size.height * y),
                            androidx.compose.ui.geometry.Size(size.width * 0.34f, size.height * 0.34f), style = line)
                    }
                }
                else -> {
                    drawCircle(color, size.minDimension * 0.28f, center, style = line)
                    drawCircle(color, size.minDimension * 0.08f, center)
                    for (i in 0 until 8) {
                        val angle = Math.PI / 4 * i
                        val x = kotlin.math.cos(angle).toFloat()
                        val y = kotlin.math.sin(angle).toFloat()
                        val inner = size.minDimension * 0.32f
                        val outer = size.minDimension * 0.47f
                        drawLine(color, center + Offset(x * inner, y * inner),
                            center + Offset(x * outer, y * outer), w * 1.3f)
                    }
                }
            }
        }
    }
}

/** Drawn here so no icon library is needed. */
@Composable
private fun TabIcon(index: Int) {
    val color = LocalContentColor.current
    Canvas(Modifier.size(21.dp)) {
        val w = 1.9.dp.toPx()
        val line = Stroke(w, cap = androidx.compose.ui.graphics.StrokeCap.Round)
        when (index) {
            0 -> {
                drawCircle(color, size.minDimension / 2 - w, style = line)
                drawLine(color, center, Offset(center.x, w + 1.dp.toPx()), w, cap = androidx.compose.ui.graphics.StrokeCap.Round)
                drawLine(color, center, Offset(size.width - w - 1.dp.toPx(), center.y), w, cap = androidx.compose.ui.graphics.StrokeCap.Round)
            }
            1 -> {
                drawCircle(color, size.minDimension / 2 - w, style = line)
                drawCircle(color, size.minDimension / 5, style = line)
                drawLine(color, center, Offset(size.width * 0.8f, size.height * 0.2f), w, cap = androidx.compose.ui.graphics.StrokeCap.Round)
            }
            3 -> {
                // An eye, for the watchlist.
                drawOval(
                    color, Offset(w, size.height * 0.22f),
                    androidx.compose.ui.geometry.Size(size.width - 2 * w, size.height * 0.56f), style = line
                )
                drawCircle(color, size.minDimension / 7, center)
            }
            4 -> listOf(0.25f to 0.6f, 0.5f to 0.25f, 0.75f to 0.45f).forEach { (x, top) ->
                // Bars, for the market.
                drawLine(
                    color, Offset(size.width * x, size.height - w), Offset(size.width * x, size.height * top),
                    w * 1.4f, cap = androidx.compose.ui.graphics.StrokeCap.Round
                )
            }
            5 -> {
                // A magnifier, for scans.
                drawCircle(color, size.minDimension * 0.3f, Offset(size.width * 0.42f, size.height * 0.42f), style = line)
                drawLine(color, Offset(size.width * 0.64f, size.height * 0.64f),
                    Offset(size.width - w, size.height - w), w, cap = androidx.compose.ui.graphics.StrokeCap.Round)
            }
            else -> listOf(0.26f to 0.65f, 0.5f to 0.35f, 0.74f to 0.55f).forEach { (it, knob) ->
                drawCircle(color, 2.6.dp.toPx(), Offset(size.width * knob, size.height * it))
                drawLine(
                    color,
                    Offset(w, size.height * it),
                    Offset(size.width - w, size.height * it),
                    w,
                    cap = androidx.compose.ui.graphics.StrokeCap.Round
                )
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
            LiveRadar.refresh(force = tapped, context = context.applicationContext)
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
        modifier = Modifier.fillMaxSize(),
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
                importSuccess = "Imported ${result.second.size} stocks successfully."
                showImport = false
            }
        )
    }
}

/** Every stock on one screen: the tiles share the space left, so nothing scrolls. */
@Composable
private fun CompactRadar(
    stocks: List<StockSnapshot>, live: Boolean, filter: StageFilter,
    onLive: (Boolean) -> Unit, onFilter: (StageFilter) -> Unit
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Pill(if (live) "Live ⇄" else "Imported ⇄", false) { onLive(!live) }
            StageFilter.values().forEach { Pill(it.label, filter == it, Modifier.weight(1f)) { onFilter(it) } }
        }
        if (stocks.isEmpty()) Text("No stocks to show.", color = TextSecondary)
        else BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val columns = when {
                stocks.size <= 6 -> 1
                stocks.size <= 18 -> 2
                else -> 3
            }
            val count = (stocks.size + columns - 1) / columns
            val height = minOf((maxHeight - 4.dp * (count - 1)) / count, 76.dp)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                stocks.chunked(columns).forEach { group ->
                    Row(Modifier.height(height), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        group.forEach { CompactStock(it, height >= 52.dp, Modifier.weight(1f).fillMaxHeight()) }
                        repeat(columns - group.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactStock(stock: StockSnapshot, detailed: Boolean, modifier: Modifier) {
    val shape = RoundedCornerShape(8.dp)
    Column(
        modifier = modifier.clip(shape).background(CardColor).border(1.dp, Outline, shape)
            .clickable {
                StockNav.ticker = HoldingsStore.lots.map { it.ticker }
                    .firstOrNull { it.removeSuffix(".NS").removeSuffix("-SM") == stock.symbol }
                    ?: "${stock.symbol}.NS"
            }
            .padding(horizontal = 6.dp),
        verticalArrangement = Arrangement.Center
    ) {
        Row {
            Text(stock.symbol, Modifier.weight(1f), fontSize = 12.sp, fontWeight = FontWeight.Bold,
                color = TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${signed(stock.change)}%", fontSize = 12.sp, color = toneOf(stock.change), maxLines = 1)
        }
        Text("₹${money(stock.close)}", fontSize = 11.sp, color = TextPrimary, maxLines = 1)
        if (detailed) Text(
            "RSI ${whole(stock.rsiDaily)} · 200D ${signed(stock.sma200Pct)}%",
            fontSize = 10.sp, color = stageColor(stock), maxLines = 1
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
    val flat = (stocks.size - gainers - losers).coerceAtLeast(0)
    val average = if (stocks.isEmpty()) 0.0 else stocks.sumOf { it.change } / stocks.size
    val above200 = stocks.count { it.sma200Pct > 0 }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(CardColor)
            .border(1.dp, Outline, RoundedCornerShape(16.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row {
            // Simple average of the day's % changes, not weighted by holding size.
            Stat("Avg. change", "${signed(average)}%", toneOf(average), Modifier.weight(1f))
            Stat("Up / Down", "$gainers / $losers", TextPrimary, Modifier.weight(1f))
            Stat("Above 200D", "$above200 of ${stocks.size}", TextPrimary, Modifier.weight(1f))
        }
        if (stocks.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(5.dp)
                    .clip(RoundedCornerShape(50))
                    .background(InsetColor),
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                if (gainers > 0) Box(Modifier.weight(gainers.toFloat()).fillMaxHeight().background(Positive))
                if (flat > 0) Box(Modifier.weight(flat.toFloat()).fillMaxHeight().background(TextSecondary.copy(alpha = 0.35f)))
                if (losers > 0) Box(Modifier.weight(losers.toFloat()).fillMaxHeight().background(Negative))
            }
        }
    }
}

@Composable
internal fun Stat(label: String, value: String, color: Color, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        Text(label, fontSize = 11.sp, color = TextSecondary, maxLines = 1)
        Spacer(Modifier.height(1.dp))
        Text(
            value,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            color = color,
            style = TextStyle(fontFeatureSettings = TABULAR_NUMS),
            maxLines = 1
        )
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
            .background(if (selected) Accent.copy(alpha = 0.16f) else CardColor)
            .border(1.dp, if (selected) Accent else Outline, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (selected) Accent else TextSecondary,
            maxLines = 1
        )
    }
}

@Composable
fun StockCard(stock: StockSnapshot) {
    val tabular = TextStyle(fontFeatureSettings = TABULAR_NUMS)

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable {
                StockNav.ticker = HoldingsStore.lots.map { it.ticker }
                    .firstOrNull { it.removeSuffix(".NS").removeSuffix("-SM") == stock.symbol }
                    ?: "${stock.symbol}.NS"
            },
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
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        "₹${money(stock.close)}",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = TextPrimary,
                        style = tabular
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
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "RSI daily ${money(stock.rsiDaily)}",
                        modifier = Modifier.weight(1f),
                        fontSize = 11.sp,
                        color = TextSecondary,
                        style = tabular
                    )
                    Text(
                        "Weekly ${money(stock.rsiWeekly)}",
                        fontSize = 11.sp,
                        color = TextSecondary,
                        style = tabular
                    )
                }
                if (stock.rsiDaily.isFinite()) {
                    RsiGauge(stock.rsiDaily)
                }
            }

        }
    }
}

/** Everything the daily history says about one stock. */
@Composable
internal fun TechnicalDetails(stock: StockSnapshot) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionCard {
            SectionTitle("Trend")
            Tag(stock.stage, stageColor(stock))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SmaBox("vs 20D", stock.sma20Pct, Modifier.weight(1f))
                SmaBox("vs 50D", stock.sma50Pct, Modifier.weight(1f))
                SmaBox("vs 200D", stock.sma200Pct, Modifier.weight(1f))
            }
            MetricLine("EMA cross", stock.emaCross)
            MetricLine("1Y trend", stock.trend)
            MetricLine("Relative strength", stock.relativeStrength)
        }
        SectionCard {
            SectionTitle("Momentum")
            MetricPair("RSI daily", money(stock.rsiDaily), "RSI weekly", money(stock.rsiWeekly))
            if (stock.rsiDaily.isFinite()) RsiGauge(stock.rsiDaily)
            MetricPair("MACD / Signal", "${money(stock.macdValue)} / ${money(stock.macdSignal)}",
                "ADX", money(stock.adx))
        }
        SectionCard {
            SectionTitle("Levels and volume")
            RangeBar("52-week range", stock.low52, stock.high52, stock.close)
            RangeBar("Support to resistance", stock.support, stock.resistance, stock.close)
            MetricPair("ATR", "${money(stock.atrPercent)}%",
                "Volume vs avg", "${money(stock.volumeRatio)}x")
        }
    }
}

@Composable
private fun SectionTitle(text: String) =
    Text(text, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = TextPrimary)

@Composable
private fun RsiGauge(rsi: Double) {
    val fraction = (rsi / 100.0).toFloat().coerceIn(0f, 1f)
    val color = when {
        rsi >= 70 -> Negative
        rsi <= 30 -> Positive
        else -> Accent
    }
    Canvas(modifier = Modifier.fillMaxWidth().height(8.dp)) {
        val track = 4.dp.toPx()
        val top = (size.height - track) / 2
        drawRoundRect(
            color = InsetColor,
            topLeft = Offset(0f, top),
            size = size.copy(height = track),
            cornerRadius = CornerRadius(track / 2)
        )
        drawLine(Outline, Offset(size.width * 0.3f, 0f), Offset(size.width * 0.3f, size.height), 1.dp.toPx())
        drawLine(Outline, Offset(size.width * 0.7f, 0f), Offset(size.width * 0.7f, size.height), 1.dp.toPx())
        drawCircle(color, 3.8.dp.toPx(), Offset(size.width * fraction, size.height / 2))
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
        color = color,
        style = TextStyle(fontFeatureSettings = TABULAR_NUMS)
    )
}

@Composable
private fun SmaBox(label: String, value: Double, modifier: Modifier = Modifier) {
    val tone = toneOf(value)
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (value.isFinite()) tone.copy(alpha = 0.08f) else InsetColor)
            .border(1.dp, if (value.isFinite()) tone.copy(alpha = 0.18f) else Outline, RoundedCornerShape(10.dp))
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(label, fontSize = 10.sp, color = TextSecondary)
        Text(
            "${signed(value)}%",
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = tone,
            style = TextStyle(fontFeatureSettings = TABULAR_NUMS)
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
            val radius = 5.5.dp.toPx()
            val track = 4.dp.toPx()
            val top = (size.height - track) / 2
            val x = radius + (size.width - radius * 2) * fraction

            drawRoundRect(
                color = InsetColor,
                topLeft = Offset(0f, top),
                size = size.copy(height = track),
                cornerRadius = CornerRadius(track / 2)
            )
            drawRoundRect(
                color = Accent.copy(alpha = 0.45f),
                topLeft = Offset(0f, top),
                size = size.copy(width = x, height = track),
                cornerRadius = CornerRadius(track / 2)
            )
            drawCircle(CardColor, radius, Offset(x, size.height / 2))
            drawCircle(Accent, radius, Offset(x, size.height / 2), style = Stroke(2.dp.toPx()))
        }
        Row {
            Text(
                "₹${money(low)}",
                modifier = Modifier.weight(1f),
                style = TextStyle(fontSize = 11.sp, color = TextPrimary, fontFeatureSettings = TABULAR_NUMS)
            )
            Text(
                "₹${money(high)}",
                style = TextStyle(fontSize = 11.sp, color = TextPrimary, fontFeatureSettings = TABULAR_NUMS)
            )
        }
    }
}

@Composable
private fun MetricPair(label1: String, value1: String, label2: String, value2: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.weight(1f)) { MetricLine(label1, value1) }
        Box(Modifier.weight(1f)) { MetricLine(label2, value2) }
    }
}

@Composable
fun MetricLine(label: String, value: String) {
    Column(modifier = Modifier.padding(vertical = 4.dp)) {
        Text(label, fontSize = 11.sp, color = TextSecondary)
        Text(
            value,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = TextPrimary,
            style = TextStyle(fontFeatureSettings = TABULAR_NUMS)
        )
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