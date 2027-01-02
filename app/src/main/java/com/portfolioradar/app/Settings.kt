package com.portfolioradar.app

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** User-configurable values, shared by the app, widgets and Live mode. */
object AppSettings {
    var appSeconds by mutableStateOf(15)
    var liveSeconds by mutableStateOf(60)
    var bustSeconds by mutableStateOf(5)
    var alertsOn by mutableStateOf(true)
    var movePercent by mutableStateOf(5)
    var averageAlert by mutableStateOf(true)
    var colorBlind by mutableStateOf(true)
    var volumeTimes by mutableStateOf(2)
    /** How often market and scan data reload; 0 means only when you tap refresh. */
    var marketMinutes by mutableStateOf(30)

    private fun prefs(context: Context) =
        context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun load(context: Context) {
        val p = prefs(context)
        appSeconds = p.getInt("app", 15)
        liveSeconds = p.getInt("live", 60)
        bustSeconds = p.getInt("bust", 5)
        alertsOn = p.getBoolean("alerts", true)
        movePercent = p.getInt("move", 5)
        averageAlert = p.getBoolean("average", true)
        colorBlind = p.getBoolean("colorblind", true)
        volumeTimes = p.getInt("volume", 2)
        marketMinutes = p.getInt("market", 30)
    }

    fun save(context: Context) {
        prefs(context).edit()
            .putInt("app", appSeconds)
            .putInt("live", liveSeconds)
            .putInt("bust", bustSeconds)
            .putBoolean("alerts", alertsOn)
            .putInt("move", movePercent)
            .putBoolean("average", averageAlert)
            .putBoolean("colorblind", colorBlind)
            .putInt("volume", volumeTimes)
            .putInt("market", marketMinutes)
            .apply()
    }
}

private enum class Page(val title: String, val summary: String) {
    HOLDINGS("Holdings", "Add, edit, upload and sync with GitHub"),
    TOOLS("Tools", "Record a sale and work out averages"),
    REFRESH("Refresh and Live mode", "How often prices are fetched"),
    ALERTS("Alerts", "Price and 200-day average notifications"),
    APPEARANCE("Appearance and privacy", "Theme and hidden amounts")
}

@Composable
fun SettingsScreen() {
    var page by rememberSaveable { mutableStateOf<Page?>(null) }
    BackHandler(enabled = page != null) { page = null }
    DisposableEffect(page) {
        StockNav.subPage = page != null
        onDispose { StockNav.subPage = false }
    }

    val current = page
    if (current == null) {
        SettingsColumn {
            Page.values().forEach { item ->
                Panel(Modifier.clickable { page = item }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Title(item.title)
                            Hint(item.summary)
                        }
                        Text("›", fontSize = 22.sp, color = TextSecondary)
                    }
                }
            }
        }
        return
    }

    val back = { page = null }
    // Tools draws its own top bar, so that back goes from a tool to the tool list first.
    if (current == Page.TOOLS) {
        ToolsPage(onBack = back)
        return
    }

    Column(Modifier.fillMaxSize()) {
        TopBar(current.title, back)
        when (current) {
            Page.HOLDINGS -> HoldingsScreen()
            Page.TOOLS -> Unit
            Page.REFRESH -> RefreshPage()
            Page.ALERTS -> AlertsPage()
            Page.APPEARANCE -> AppearancePage()
        }
    }
}

/** A 24 dp arrow, drawn here so that no icon library is needed. */
@Composable
private fun BackArrow() {
    val color = TextPrimary
    Canvas(Modifier.size(24.dp)) {
        fun point(x: Int, y: Int) = Offset(x.dp.toPx(), y.dp.toPx())
        fun line(from: Offset, to: Offset) =
            drawLine(color, from, to, strokeWidth = 2.5.dp.toPx(), cap = StrokeCap.Round)
        val tip = point(3, 12)
        line(tip, point(21, 12))
        line(tip, point(11, 4))
        line(tip, point(11, 20))
    }
}

/** Back arrow and screen title, at the top left. */
@Composable
fun TopBar(title: String, onBack: (() -> Unit)?) {
    Row(
        modifier = Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (onBack != null) {
            IconButton(onClick = onBack, modifier = Modifier.semantics { contentDescription = "Back" }) {
                BackArrow()
            }
        } else {
            Spacer(Modifier.width(12.dp))
        }
        Text(title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
    }
}

@Composable
private fun RefreshPage() {
    val context = LocalContext.current
    SettingsColumn {
        Choice(
            "Market and scan data", "Loads when you open the app, then at this interval",
            listOf(0, 15, 30, 60), AppSettings.marketMinutes, { if (it == 0) "Paused" else "$it min" }
        ) { AppSettings.marketMinutes = it; AppSettings.save(context) }
        Choice(
            "App refresh", "While Portfolio is on screen, in market hours",
            listOf(5, 10, 15, 30, 60), AppSettings.appSeconds, ::seconds
        ) { AppSettings.appSeconds = it; AppSettings.save(context) }
        Choice(
            "Live mode refresh", "Widgets and alerts while Live mode is on",
            listOf(30, 60, 120, 300), AppSettings.liveSeconds, ::seconds
        ) { AppSettings.liveSeconds = it; AppSettings.save(context) }
        Choice(
            "Cache bust", "How long an identical price request may be reused",
            listOf(5, 10, 30, 60), AppSettings.bustSeconds, ::seconds
        ) { AppSettings.bustSeconds = it; AppSettings.save(context) }
        Toggle("Live mode", "Stops by itself after market close", LiveService.running) {
            if (LiveService.running || Market.isOpen()) {
                LiveService.toggle(context)
            } else {
                android.widget.Toast.makeText(
                    context, "Market is closed", android.widget.Toast.LENGTH_SHORT
                ).show()
            }
        }
        Hint(
            "Very short intervals use more battery and data, and Yahoo may block " +
                    "frequent requests. Widgets refresh about every 15 minutes when Live mode is off."
        )
    }
}

@Composable
private fun AlertsPage() {
    val context = LocalContext.current
    SettingsColumn {
        Choice(
            "Volume spike", "Holdings and watchlist: today's volume against the 20-day average",
            listOf(0, 2, 3, 5, 10), AppSettings.volumeTimes, { if (it == 0) "Off" else "${it}x" }
        ) { AppSettings.volumeTimes = it; AppSettings.save(context) }
        Toggle("Price alerts", "At most once a day for each stock", AppSettings.alertsOn) {
            AppSettings.alertsOn = it
            AppSettings.save(context)
        }
        if (AppSettings.alertsOn) {
            Choice(
                "Big move", "Notify when a stock moves this much in a day",
                listOf(3, 5, 7, 10), AppSettings.movePercent, { "$it%" }
            ) { AppSettings.movePercent = it; AppSettings.save(context) }
            Toggle("200-day average", "Notify when a price falls below it", AppSettings.averageAlert) {
                AppSettings.averageAlert = it
                AppSettings.save(context)
            }
        }
    }
}

@Composable
private fun AppearancePage() {
    val context = LocalContext.current
    val prefs = context.getSharedPreferences("theme", Context.MODE_PRIVATE)
    SettingsColumn {
        Toggle("Dark mode", "Use the dark theme", darkMode) {
            darkMode = it
            prefs.edit().putBoolean("dark", it).apply()
        }
        Panel {
            Title("Colour theme")
            ColorTheme.values().toList().chunked(3).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { option ->
                        Pill(option.label, colorTheme == option) {
                            colorTheme = option
                            prefs.edit().putString("color", option.name).apply()
                        }
                    }
                }
            }
        }
        Toggle("Colour-blind colours", "Blue for up, orange for down", AppSettings.colorBlind) {
            AppSettings.colorBlind = it
            AppSettings.save(context)
        }
        Toggle("Hide amounts", "Mask rupee values and quantities", hideAmounts) {
            hideAmounts = it
            prefs.edit().putBoolean("hide", it).apply()
            PortfolioWidget.updateAll(context)
        }
    }
}

private fun seconds(value: Int): String = if (value < 60) "$value sec" else "${value / 60} min"

@Composable
private fun SettingsColumn(content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        content = content
    )
}

@Composable
private fun Panel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(CardColor)
            .border(1.dp, Outline, shape)
            .then(modifier)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content
    )
}

@Composable
private fun Title(text: String) =
    Text(text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)

@Composable
private fun Hint(text: String) = Text(text, fontSize = 12.sp, color = TextSecondary)

@Composable
private fun Choice(
    title: String,
    hint: String,
    options: List<Int>,
    selected: Int,
    label: (Int) -> String,
    onPick: (Int) -> Unit
) {
    Panel {
        Title(title)
        Hint(hint)
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            options.forEach { Pill(label(it), it == selected) { onPick(it) } }
        }
    }
}

@Composable
private fun Toggle(title: String, hint: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Title(title)
                Hint(hint)
            }
            Switch(checked = checked, onCheckedChange = onChange)
        }
    }
}