package com.portfolioradar.app

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

data class PriceAlert(val ticker: String, val above: Double?, val below: Double?)

/** `give` shares of the acquirer are received for every `per` shares of the target. */
data class Merger(
    val id: Long, val target: String, val acquirer: String,
    val give: Double, val per: Double, val gap: Double
) {
    /** How far the swap value is above the target's price, in percent. */
    fun spread(targetPrice: Double, acquirerPrice: Double): Double =
        (acquirerPrice * give / per / targetPrice - 1) * 100
}

/** Watchlist, price alerts and mergers, kept on this phone. */
object WatchStore {
    var watch by mutableStateOf<List<String>>(emptyList())
        private set
    var alerts by mutableStateOf<List<PriceAlert>>(emptyList())
        private set
    var mergers by mutableStateOf<List<Merger>>(emptyList())
        private set

    private fun prefs(context: Context) = context.getSharedPreferences("watch", Context.MODE_PRIVATE)

    fun tickers(): List<String> =
        (watch + alerts.map { it.ticker } + mergers.flatMap { listOf(it.target, it.acquirer) }).distinct()

    private fun objects(text: String?): List<JSONObject> {
        val array = JSONArray(text ?: "[]")
        return (0 until array.length()).map { array.getJSONObject(it) }
    }

    fun load(context: Context) {
        val p = prefs(context)
        watch = p.getString("watch", "").orEmpty().split(',').filter { it.isNotBlank() }
        alerts = objects(p.getString("alerts", null)).map {
            PriceAlert(
                it.getString("ticker"),
                if (it.has("above")) it.getDouble("above") else null,
                if (it.has("below")) it.getDouble("below") else null
            )
        }
        mergers = objects(p.getString("mergers", null)).map {
            Merger(
                it.getLong("id"), it.getString("target"), it.getString("acquirer"),
                it.getDouble("give"), it.getDouble("per"), it.getDouble("gap")
            )
        }
    }

    fun saveWatch(context: Context, list: List<String>) {
        watch = list.distinct()
        prefs(context).edit().putString("watch", watch.joinToString(",")).apply()
    }

    fun saveAlerts(context: Context, list: List<PriceAlert>) {
        alerts = list
        val array = JSONArray()
        list.forEach { a ->
            val item = JSONObject().put("ticker", a.ticker)
            a.above?.let { item.put("above", it) }
            a.below?.let { item.put("below", it) }
            array.put(item)
        }
        prefs(context).edit().putString("alerts", array.toString()).apply()
    }

    fun saveMergers(context: Context, list: List<Merger>) {
        mergers = list
        val array = JSONArray()
        list.forEach {
            array.put(
                JSONObject().put("id", it.id).put("target", it.target).put("acquirer", it.acquirer)
                    .put("give", it.give).put("per", it.per).put("gap", it.gap)
            )
        }
        prefs(context).edit().putString("mergers", array.toString()).apply()
    }
}

private fun symbolOf(text: String): String {
    val t = text.trim().uppercase()
    return if (t.isEmpty() || '.' in t || t.startsWith("^")) t else "$t.NS"
}

private fun name(ticker: String) = ticker.substringBefore('.').removeSuffix("-SM")

private fun positive(text: String): Double? =
    text.replace(",", "").trim().toDoubleOrNull()?.takeIf { it > 0 }

private fun priceOf(ticker: String): String =
    QuoteStore.quotes[ticker]?.let { "₹${money(it.price)}" } ?: "—"

private enum class Section(val label: String) { LIST("Watchlist"), ALERTS("Price alerts"), MERGERS("Mergers") }

@Composable
fun WatchScreen() {
    val context = LocalContext.current
    val activity = context as ComponentActivity
    var section by rememberSaveable { mutableStateOf(Section.LIST) }
    var typed by remember { mutableStateOf("") }
    var alertFor by remember { mutableStateOf<PriceAlert?>(null) }
    var mergerFor by remember { mutableStateOf<Merger?>(null) }
    remember { WatchStore.load(context); true }
    val tickers = WatchStore.tickers()

    LaunchedEffect(tickers) {
        activity.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var first = true
            while (true) {
                val missing = first && tickers.any { it !in QuoteStore.quotes }
                if (missing || Market.needsFetch(QuoteStore.fetchedAt)) {
                    runCatching { Refresher.refresh(context.applicationContext) }
                }
                first = false
                delay(AppSettings.appSeconds * 1000L)
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).imePadding()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Section.values().forEach { Pill(it.label, section == it) { section = it } }
        }
        when (section) {
            Section.LIST -> {
                Row(
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TickerField("Stock name or ticker", typed, Modifier.weight(1f)) { typed = it }
                    Button(
                        enabled = typed.isNotBlank(),
                        onClick = {
                            WatchStore.saveWatch(context, WatchStore.watch + symbolOf(typed).replace(",", ""))
                            typed = ""
                        }
                    ) { Text("Add") }
                }
                WatchStore.watch.forEach { ticker ->
                    val quote = QuoteStore.quotes[ticker]
                    val change = quote?.previousClose?.let { (quote.price / it - 1) * 100 }
                    Item(onClick = { StockNav.ticker = ticker }) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Title(name(ticker))
                                Text(
                                    priceOf(ticker) + (change?.let { "  ${signed(it)}%" } ?: ""),
                                    fontSize = 13.sp,
                                    color = when {
                                        change == null -> TextSecondary
                                        change >= 0 -> Positive
                                        else -> Negative
                                    }
                                )
                            }
                            TextButton(onClick = {
                                alertFor = WatchStore.alerts.firstOrNull { it.ticker == ticker }
                                    ?: PriceAlert(ticker, null, null)
                            }) { Text("🔔 Alert") }
                            TextButton(onClick = {
                                WatchStore.saveWatch(context, WatchStore.watch - ticker)
                            }) { Text("✕") }
                        }
                    }
                }
            }
            Section.ALERTS -> {
                Button(onClick = { alertFor = PriceAlert("", null, null) }) { Text("+ New alert") }
                WatchStore.alerts.forEach { alert ->
                    val price = QuoteStore.quotes[alert.ticker]?.price
                    val hit = price != null &&
                            ((alert.above != null && price >= alert.above) ||
                                    (alert.below != null && price <= alert.below))
                    Item(hit) {
                        Title("${name(alert.ticker)}  ${priceOf(alert.ticker)}")
                        Note(
                            listOfNotNull(
                                alert.above?.let { "Above ₹${money(it)}" },
                                alert.below?.let { "Below ₹${money(it)}" }
                            ).joinToString("  ·  ") + if (hit) "  ·  Reached" else ""
                        )
                        Actions(
                            onEdit = { alertFor = alert },
                            onDelete = { WatchStore.saveAlerts(context, WatchStore.alerts - alert) }
                        )
                    }
                }
            }
            Section.MERGERS -> {
                Button(onClick = { mergerFor = Merger(0, "", "", 0.0, 0.0, 5.0) }) { Text("+ New merger") }
                WatchStore.mergers.forEach { merger ->
                    val a = QuoteStore.quotes[merger.target]?.price
                    val b = QuoteStore.quotes[merger.acquirer]?.price
                    val spread = if (a != null && b != null) merger.spread(a, b) else null
                    val hit = spread != null && abs(spread) >= merger.gap
                    Item(hit) {
                        Title("${name(merger.target)} → ${name(merger.acquirer)}")
                        Note("${trim(merger.give)} ${name(merger.acquirer)} for every ${trim(merger.per)} ${name(merger.target)}")
                        Note("${name(merger.target)} ${priceOf(merger.target)}  ·  ${name(merger.acquirer)} ${priceOf(merger.acquirer)}")
                        if (spread != null && b != null) {
                            Note("Swap value per ${name(merger.target)} share: ₹${money(b * merger.give / merger.per)}")
                            Text(
                                "Spread ${signed(spread)}% (alert at ${trim(merger.gap)}%)",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (hit) Warning else TextPrimary
                            )
                            if (hit) Note(
                                if (spread > 0) "${name(merger.target)} is cheap against the swap value"
                                else "${name(merger.target)} is costly against the swap value"
                            )
                        }
                        Actions(
                            onEdit = { mergerFor = merger },
                            onDelete = { WatchStore.saveMergers(context, WatchStore.mergers - merger) }
                        )
                    }
                }
                Note("A spread is not a sure profit: approval, record date and timing can change it.")
            }
        }
        Note("Alerts are checked about every 15 minutes, or at your Live mode interval when it is on.")
    }

    alertFor?.let { old -> AlertEditor(old, { alertFor = null }) }
    mergerFor?.let { old -> MergerEditor(old, { mergerFor = null }) }
}

@Composable
internal fun AlertEditor(old: PriceAlert, onClose: () -> Unit) {
    val context = LocalContext.current
    var ticker by remember { mutableStateOf(old.ticker) }
    var above by remember { mutableStateOf(old.above?.toString() ?: "") }
    var below by remember { mutableStateOf(old.below?.toString() ?: "") }
    val symbol = symbolOf(ticker)
    Editor(
        title = "Price alert",
        valid = symbol.isNotEmpty() && (positive(above) != null || positive(below) != null),
        onClose = onClose,
        onSave = {
            // One alert per stock: saving replaces it.
            WatchStore.saveAlerts(
                context,
                WatchStore.alerts.filter { it.ticker != symbol && it.ticker != old.ticker } +
                        PriceAlert(symbol, positive(above), positive(below))
            )
            context.getSharedPreferences("alerts", Context.MODE_PRIVATE).edit()
                .remove("above_$symbol").remove("belowSet_$symbol").apply()
        }
    ) {
        TickerField("Stock name or ticker", ticker) { ticker = it }
        if (symbol.isNotEmpty()) Note("Now ${priceOf(symbol)}")
        Input("Alert when price is above ₹", above) { above = it }
        Input("Alert when price is below ₹", below) { below = it }
    }
}

@Composable
private fun MergerEditor(old: Merger, onClose: () -> Unit) {
    val context = LocalContext.current
    var target by remember { mutableStateOf(old.target) }
    var acquirer by remember { mutableStateOf(old.acquirer) }
    var give by remember { mutableStateOf(if (old.give > 0) trim(old.give) else "") }
    var per by remember { mutableStateOf(if (old.per > 0) trim(old.per) else "") }
    var gap by remember { mutableStateOf(trim(old.gap)) }
    Editor(
        title = "Merger swap",
        valid = target.isNotBlank() && acquirer.isNotBlank() &&
                positive(give) != null && positive(per) != null && positive(gap) != null,
        onClose = onClose,
        onSave = {
            val saved = Merger(
                if (old.id == 0L) System.currentTimeMillis() else old.id,
                symbolOf(target), symbolOf(acquirer),
                positive(give)!!, positive(per)!!, positive(gap)!!
            )
            WatchStore.saveMergers(context, WatchStore.mergers.filter { it.id != saved.id } + saved)
        }
    ) {
        TickerField("Merging company", target) { target = it }
        TickerField("Acquiring company", acquirer) { acquirer = it }
        Input("Acquirer shares given", give) { give = it }
        Input("For every merging-company shares", per) { per = it }
        Input("Alert when spread reaches %", gap) { gap = it }
    }
}

private fun trim(value: Double): String =
    if (value % 1.0 == 0.0) value.toLong().toString() else value.toString()

@Composable
private fun Editor(
    title: String, valid: Boolean, onClose: () -> Unit, onSave: () -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(title) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                content = content
            )
        },
        confirmButton = { TextButton(enabled = valid, onClick = { onSave(); onClose() }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } }
    )
}

@Composable
private fun Input(
    label: String, value: String, keyboard: KeyboardType = KeyboardType.Decimal,
    onChange: (String) -> Unit
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label, fontSize = 12.sp) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun Item(highlight: Boolean = false, onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = Modifier.fillMaxWidth().clip(shape).background(CardColor)
            .border(1.dp, if (highlight) Warning else Outline, shape)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
        content = content
    )
}

@Composable
private fun Actions(onEdit: () -> Unit, onDelete: () -> Unit) {
    Row {
        TextButton(onClick = onEdit) { Text("Edit") }
        TextButton(onClick = onDelete) { Text("Delete") }
    }
}

@Composable
private fun Title(text: String) =
    Text(text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)

@Composable
private fun Note(text: String) = Text(text, fontSize = 12.sp, color = TextSecondary)