package com.portfolioradar.app

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.ui.Alignment
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

private class SaleDraft(val lots: List<Lot>, val lines: List<String>)

/** DD-MM-YYYY or YYYY-MM-DD as a sortable number; unknown dates sort last. */
private fun dateKey(date: String): Int {
    val p = date.split('-', '/').mapNotNull { it.toIntOrNull() }
    if (p.size != 3) return Int.MAX_VALUE
    val (year, day) = if (p[0] > 31) p[0] to p[2] else p[2] to p[0]
    return year * 10_000 + p[1] * 100 + day
}

private fun average(lots: List<Lot>): Double =
    lots.sumOf { it.quantity * it.buyPrice } / lots.sumOf { it.quantity }

private fun describe(lots: List<Lot>): String =
    if (lots.isEmpty()) "none" else "${lots.sumOf { it.quantity }} @ ₹${money(average(lots))}"

/**
 * Reduces the seller's oldest lots first. When the broker's new average is given, the master
 * user's lots become one lot priced so that the total matches the broker. Others are unchanged.
 */
private fun draftSale(
    all: List<Lot>, ticker: String, holder: String, seller: String, sold: Int,
    brokerAverage: Double?, master: String, salePrice: Double?
): SaleDraft {
    fun inScope(lot: Lot) = lot.ticker == ticker && lot.holder == holder
    val before = all.filter(::inScope)
    val sellerBefore = before.filter { it.user == seller }
    val held = sellerBefore.sumOf { it.quantity }
    require(sold in 1..held) { "$seller holds $held shares" }

    val result = all.toMutableList<Lot?>()
    var left = sold
    all.indices.filter { inScope(all[it]) && all[it].user == seller }
        .sortedBy { dateKey(all[it].buyDate) }
        .forEach { i ->
            val take = minOf(left, all[i].quantity)
            left -= take
            result[i] = if (take == all[i].quantity) null else all[i].copy(quantity = all[i].quantity - take)
        }

    val notes = mutableListOf<String>()
    val masterIndexes = result.indices.filter { i ->
        result[i]?.let { inScope(it) && it.user == master } == true
    }
    if (brokerAverage != null) {
        if (masterIndexes.isEmpty()) {
            notes += "$master has no shares left, so the total can't be matched to your broker."
        } else {
            val remaining = result.filterNotNull().filter(::inScope)
            val others = remaining.filter { it.user != master }.sumOf { it.quantity * it.buyPrice }
            val masterLots = masterIndexes.map { result[it]!! }
            val count = masterLots.sumOf { it.quantity }
            val price = Math.round(
                (brokerAverage * remaining.sumOf { it.quantity } - others) / count * 100
            ) / 100.0
            require(price > 0) { "That broker average gives $master a price below zero. Check it." }
            val first = masterLots.minByOrNull { dateKey(it.buyDate) }!!
            masterIndexes.forEach { result[it] = null }
            result[masterIndexes.first()] = first.copy(quantity = count, buyPrice = price)
        }
    } else {
        if (seller == master && masterIndexes.isNotEmpty()) {
            notes += "No broker average given, so $master's remaining lots keep their prices."
        }
    }

    val updated = result.filterNotNull()
    val after = updated.filter(::inScope)
    val lines = mutableListOf<String>()
    for (user in listOf(seller, master).distinct()) {
        lines += "$user: ${describe(before.filter { it.user == user })} → " +
                describe(after.filter { it.user == user })
    }
    lines += "All users: ${describe(before)} → ${describe(after)}"
    if (salePrice != null) {
        lines += "Booked P&L for $seller: ${signedRupees(sold * (salePrice - average(sellerBefore)))}"
    }
    return SaleDraft(updated, lines + notes)
}

/** Scales every lot of one stock, keeping the amount invested the same. */
private fun draftSplit(all: List<Lot>, ticker: String, factor: Double): SaleDraft {
    val updated = all.mapNotNull { lot ->
        if (lot.ticker != ticker) return@mapNotNull lot
        val count = Math.floor(lot.quantity * factor + 1e-9).toInt()
        if (count == 0) null else lot.copy(
            quantity = count,
            buyPrice = Math.round(lot.quantity * lot.buyPrice / count * 100) / 100.0
        )
    }
    val lines = all.filter { it.ticker == ticker }.map { it.holder to it.user }.distinct()
        .map { (holder, user) ->
            fun mine(lots: List<Lot>) =
                lots.filter { it.ticker == ticker && it.holder == holder && it.user == user }
            "$holder · $user: ${describe(mine(all))} → ${describe(mine(updated))}"
        }
    return SaleDraft(updated, lines + "Fractions of a share are dropped; brokers usually pay them in cash.")
}

/** Keeps widgets that filter on a renamed portfolio or user pointing at it. */
private fun renameInWidgets(context: Context, prefix: String, old: String, new: String) {
    val prefs = PortfolioWidget.prefs(context)
    val edit = prefs.edit()
    prefs.all.filter { it.key.startsWith(prefix) && it.value == old }
        .forEach { edit.putString(it.key, new) }
    edit.apply()
}

private enum class Tool(val icon: String, val label: String, val about: String) {
    SALE("₹", "Sell", "Record a sale, rebalance, track the cash"),
    BUY("+", "Buy", "Record a purchase, from cash or new money"),
    SWITCH("⇄", "Switch calculator", "Sell one stock, how many of another?"),
    AVERAGE("≈", "Average", "New average or shares needed for a target"),
    CASH("◎", "Cash balances", "Cash by portfolio and user"),
    SPLIT("÷", "Split / Bonus", "Adjust quantities and prices"),
    RENAME("✎", "Rename", "Rename a portfolio or user")
}

// Rough estimates for delivery trades; type the contract note figure to override.
private fun sellCharges(value: Double) = if (value > 0) value * 0.0011 + 16 else 0.0
private fun buyCharges(value: Double) = value * 0.0012

private fun number(text: String): Double? =
    text.replace(",", "").trim().toDoubleOrNull()?.takeIf { it > 0 }

/** Typed charges, or the estimate when the box is empty. */
private fun charges(typed: String, estimate: Double): Double =
    typed.replace(",", "").trim().toDoubleOrNull()?.takeIf { it >= 0 } ?: estimate

private fun symbol(text: String): String {
    val t = text.trim().uppercase()
    return if (t.isEmpty() || '.' in t) t else "$t.NS"
}

private fun cashPrefs(context: Context) = context.getSharedPreferences("cash", Context.MODE_PRIVATE)

private fun cash(context: Context, holder: String, user: String): Double =
    cashPrefs(context).getString("$holder|$user", null)?.toDoubleOrNull() ?: 0.0

private fun setCash(context: Context, holder: String, user: String, value: Double) {
    cashPrefs(context).edit().putString("$holder|$user", maxOf(value, 0.0).toString()).apply()
}

private fun renameCash(context: Context, user: Boolean, old: String, new: String) {
    val prefs = cashPrefs(context)
    val edit = prefs.edit()
    prefs.all.keys.forEach { key ->
        val parts = key.split('|').toMutableList()
        val i = if (user) 1 else 0
        if (parts.size == 2 && parts[i] == old) {
            parts[i] = new
            val target = parts.joinToString("|")
            val total = (prefs.getString(key, null)?.toDoubleOrNull() ?: 0.0) +
                    (prefs.getString(target, null)?.toDoubleOrNull() ?: 0.0)
            edit.putString(target, total.toString()).remove(key)
        }
    }
    edit.apply()
}

private fun today(): String =
    java.text.SimpleDateFormat("dd-MM-yyyy", java.util.Locale.US).format(java.util.Date())

private fun save(context: Context, lots: List<Lot>): String = try {
    HoldingsStore.save(context, lots)
    "Holdings updated on this phone."
} catch (e: Exception) {
    e.message ?: "Couldn't save"
}

@Composable
fun ToolsPage(onBack: (() -> Unit)? = null) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var tool by rememberSaveable { mutableStateOf<Tool?>(null) }
    var message by remember { mutableStateOf("") }
    var confirmPush by remember { mutableStateOf(false) }
    BackHandler(enabled = tool != null) { tool = null }

    val current = tool
    Column(Modifier.fillMaxSize()) {
        TopBar(
            current?.label ?: "Tools",
            if (current != null) ({ tool = null }) else onBack
        )

        if (HoldingsStore.lots.isEmpty()) {
            Text("Add holdings first.", Modifier.padding(16.dp), color = TextSecondary)
            return@Column
        }

        // The tool list keeps its roomy spacing; open tools are condensed.
        Column(
            modifier = Modifier.weight(1f).fillMaxWidth()
                .verticalScroll(rememberScrollState()).imePadding()
                .padding(
                    horizontal = 16.dp,
                    vertical = if (current == null) 16.dp else 8.dp
                ),
            verticalArrangement = Arrangement.spacedBy(if (current == null) 10.dp else 6.dp)
        ) {
            if (current == null) {
                Tool.values().toList().chunked(2).forEach { pair ->
                    Row(
                        modifier = Modifier.height(IntrinsicSize.Max),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        pair.forEach { item ->
                            val shape = RoundedCornerShape(16.dp)
                            Column(
                                modifier = Modifier.weight(1f).fillMaxHeight().clip(shape)
                                    .background(CardColor).border(1.dp, Outline, shape)
                                    .clickable { tool = item; message = "" }.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Box(
                                    modifier = Modifier.size(38.dp).clip(RoundedCornerShape(12.dp))
                                        .background(Accent.copy(alpha = 0.15f)),
                                    contentAlignment = Alignment.Center
                                ) { Text(item.icon, fontSize = 18.sp, color = Accent) }
                                Heading(item.label)
                                Text(item.about, fontSize = 11.sp, color = TextSecondary)
                            }
                        }
                    }
                }
            } else {
                when (current) {
                    Tool.SALE -> SaleTool { message = it }
                    Tool.BUY -> BuyTool { message = it }
                    Tool.SWITCH -> SwitchTool()
                    Tool.AVERAGE -> AverageTool()
                    Tool.CASH -> CashTool()
                    Tool.SPLIT -> SplitTool { message = it }
                    Tool.RENAME -> RenameTool { message = it }
                }
            }

            if (message.isNotEmpty()) Text(message, fontSize = 12.sp, color = Accent)
            if (HoldingsStore.pending) {
                OutlinedButton(
                    enabled = !HoldingsStore.busy,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        if (HoldingsStore.hasToken(context)) confirmPush = true
                        else message = "Add your GitHub token in Settings → Holdings first."
                    }
                ) { Text(if (HoldingsStore.busy) "Updating…" else "Push to GitHub") }
            }
        }
    }

    if (confirmPush) {
        AlertDialog(
            onDismissRequest = { confirmPush = false },
            title = { Text("Update GitHub?") },
            text = {
                Text(
                    HoldingsStore.changes(context).joinToString("\n"),
                    Modifier.verticalScroll(rememberScrollState())
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmPush = false
                    scope.launch {
                        message = try {
                            HoldingsStore.push(context.applicationContext)
                        } catch (e: Exception) {
                            e.message ?: "Couldn't update GitHub"
                        }
                    }
                }) { Text("Commit") }
            },
            dismissButton = { TextButton(onClick = { confirmPush = false }) { Text("Cancel") } }
        )
    }
}

private class Pick(val holder: String, val user: String, val ticker: String, val mine: List<Lot>)

/** Portfolio, then stock (if wanted), then user. */
@Composable
private fun picker(withStock: Boolean): Pick {
    val lots = HoldingsStore.lots
    var h by remember { mutableStateOf("") }
    var t by remember { mutableStateOf("") }
    var u by remember { mutableStateOf("") }
    val holders = lots.map { it.holder }.distinct()
    val holder = h.takeIf { it in holders } ?: holders.first()
    val inHolder = lots.filter { it.holder == holder }
    val tickers = inHolder.map { it.ticker }.distinct().sorted()
    val ticker = t.takeIf { it in tickers } ?: tickers.first()
    val pool = if (withStock) inHolder.filter { it.ticker == ticker } else inHolder
    val users = pool.map { it.user }.distinct()
    val user = u.takeIf { it in users } ?: users.first()
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Select("Portfolio", holder, holders, Modifier.weight(1f)) { h = it }
        if (withStock) Select("Stock", ticker, tickers, Modifier.weight(1.3f)) { t = it }
        Select("User", user, users, Modifier.weight(1f)) { u = it }
    }
    val mine = pool.filter { it.user == user }
    if (withStock) Text("$user holds ${describe(mine)}", fontSize = 12.sp, color = TextSecondary)
    return Pick(holder, user, ticker, mine)
}

/** A compact labelled dropdown. */
@Composable
private fun Select(
    label: String,
    value: String,
    options: List<String>,
    modifier: Modifier = Modifier.fillMaxWidth(),
    onSelect: (String) -> Unit
) {
    var open by remember { mutableStateOf(false) }
    Column(modifier) {
        Text(label, fontSize = 10.sp, color = TextSecondary)
        Box {
            OutlinedButton(
                onClick = { open = true },
                modifier = Modifier.fillMaxWidth().height(36.dp),
                contentPadding = PaddingValues(horizontal = 8.dp)
            ) { Text("$value ▾", fontSize = 12.sp, maxLines = 1) }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                options.forEach {
                    DropdownMenuItem(text = { Text(it) }, onClick = { onSelect(it); open = false })
                }
            }
        }
    }
}

/** A Yahoo ticker with an editable price that can be fetched. */
@Composable
private fun TickerPrice(ticker: String, onTicker: (String) -> Unit, price: String, onPrice: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var note by remember { mutableStateOf("") }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        NumberField("Ticker (Yahoo)", ticker, KeyboardType.Text, Modifier.weight(1f)) {
            onTicker(it); onPrice(""); note = ""
        }
        NumberField("Buy price ₹", price, modifier = Modifier.weight(1f), onChange = onPrice)
    }
    TextButton(
        enabled = ticker.isNotBlank(),
        modifier = Modifier.height(32.dp),
        contentPadding = PaddingValues(horizontal = 4.dp),
        onClick = {
            val wanted = symbol(ticker)
            note = "Fetching…"
            scope.launch {
                val quote = YahooFinance.fetchAll(listOf(wanted)).quotes[wanted]
                note = if (quote == null) "No price for $wanted" else "$wanted price filled in"
                if (quote != null) onPrice(quote.price.toString())
            }
        }
    ) { Text(if (note.isEmpty()) "Get current price" else note, fontSize = 12.sp) }
}

@Composable
private fun Info(lines: List<String>) {
    Column(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
            .background(InsetColor).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) { lines.forEach { Text(it, fontSize = 13.sp, color = TextPrimary) } }
}

@Composable
private fun SaleTool(onMessage: (String) -> Unit) {
    val context = LocalContext.current
    val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    val lots = HoldingsStore.lots
    val pick = picker(withStock = true)
    val allUsers = lots.map { it.user }.distinct()
    var picked by remember { mutableStateOf(prefs.getString("master", "User1").orEmpty()) }
    val master = picked.takeIf { it in allUsers } ?: allUsers.first()

    // Keyed so figures never carry over to another stock or user.
    val key = "${pick.holder}|${pick.user}|${pick.ticker}"
    var sold by remember(key) { mutableStateOf("") }
    var price by remember(key) { mutableStateOf("") }
    var average by remember(key) { mutableStateOf("") }
    var fee by remember(key) { mutableStateOf("") }

    val count = sold.trim().toIntOrNull() ?: 0
    val value = count * (number(price) ?: 0.0)
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        NumberField("Qty sold", sold, modifier = Modifier.weight(1f)) { sold = it; onMessage("") }
        NumberField("Sell price ₹ (opt.)", price, modifier = Modifier.weight(1f)) { price = it }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        NumberField(
            "Broker avg (opt.)",
            average, modifier = Modifier.weight(1f)
        ) { average = it }
        NumberField("Charges (≈${money(sellCharges(value))})", fee, modifier = Modifier.weight(1f)) { fee = it }
    }
    Select("Balancing user (takes the average difference)", master, allUsers) {
        picked = it
        prefs.edit().putString("master", it).apply()
    }
    if (count <= 0) return

    val draft = runCatching {
        require(average.isBlank() || number(average) != null) { "Check the broker average" }
        draftSale(lots, pick.ticker, pick.holder, pick.user, count, number(average), master, number(price))
    }
    val sale = draft.getOrElse {
        Text(it.message.orEmpty(), fontSize = 12.sp, color = Warning)
        return
    }
    val sellFee = if (value > 0) charges(fee, sellCharges(value)) else 0.0
    val before = cash(context, pick.holder, pick.user)
    val after = maxOf(before + value - sellFee, 0.0)
    val cashLines = if (value > 0) {
        listOf(
            "Sale value: ₹${money(value)}",
            "Charges: ₹${money(sellFee)}",
            "Cash from sale: ₹${money(value - sellFee)}",
            "Cash balance: ₹${money(before)} → ₹${money(after)}"
        )
    } else {
        listOf("No sell price, so cash stays at ₹${money(before)}")
    }
    DraftCard(sale.lines + cashLines) {
        val result = save(context, sale.lots)
        if (result.startsWith("Holdings updated")) {
            if (value > 0) setCash(context, pick.holder, pick.user, after)
            sold = ""; price = ""; average = ""; fee = ""
        }
        onMessage(result)
    }
}

@Composable
private fun BuyTool(onMessage: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lots = HoldingsStore.lots
    var holder by remember { mutableStateOf(lots.first().holder) }
    var user by remember { mutableStateOf(lots.first().user) }
    var ticker by remember { mutableStateOf("") }
    var price by remember { mutableStateOf("") }
    var quantity by remember { mutableStateOf("") }
    var fee by remember { mutableStateOf("") }
    var useCash by remember { mutableStateOf(true) }
    var date by remember { mutableStateOf(today()) }
    var note by remember { mutableStateOf("") }

    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        PickField("Portfolio", holder, lots.map { it.holder }.distinct(), Modifier.weight(1f)) { holder = it }
        PickField("User", user, lots.map { it.user }.distinct(), Modifier.weight(1f)) { user = it }
    }
    PickField("Stock", ticker, lots.map { it.ticker }.distinct().sorted()) {
        ticker = it; price = ""; note = ""
    }
    val wanted = symbol(ticker)
    val live = QuoteStore.quotes[wanted]?.price
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        NumberField("Qty bought", quantity, modifier = Modifier.weight(1f)) { quantity = it; onMessage("") }
        NumberField("Price (${live?.let { money(it) } ?: "₹"})", price, modifier = Modifier.weight(1f)) { price = it }
    }
    val count = quantity.trim().toIntOrNull() ?: 0
    val each = if (price.isBlank()) live else number(price)
    val cost = count * (each ?: 0.0)
    NumberField("Charges (opt., ≈${money(buyCharges(cost))})", fee) { fee = it }
    DateField("Buy date", date) { date = it }
    TextButton(
        enabled = wanted.isNotEmpty(),
        onClick = {
            note = "Fetching…"
            scope.launch {
                val quote = YahooFinance.fetchAll(listOf(wanted)).quotes[wanted]
                note = if (quote == null) "No price for $wanted" else "$wanted price filled in"
                if (quote != null) price = quote.price.toString()
            }
        }
    ) { Text(if (note.isEmpty()) "Get current price" else note, fontSize = 12.sp) }

    val balance = cash(context, holder, user)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Pay from cash (₹${money(balance)})", Modifier.weight(1f), fontSize = 13.sp, color = TextPrimary)
        Switch(checked = useCash, onCheckedChange = { useCash = it })
    }
    if (wanted.isEmpty() || count <= 0 || each == null) return

    val lot = runCatching { makeLot(wanted, quantity, each.toString(), date, holder, user) }.getOrElse {
        Text(it.message.orEmpty(), fontSize = 12.sp, color = Warning)
        return
    }
    val fees = charges(fee, buyCharges(cost))
    val left = if (useCash) maxOf(balance - cost - fees, 0.0) else balance
    val mine = lots.filter { it.ticker == lot.ticker && it.holder == lot.holder && it.user == lot.user }
    val extra = if (useCash) maxOf(cost + fees - balance, 0.0) else cost + fees
    DraftCard(
        listOf(
            "Buy: $count ${lot.ticker} @ ₹${money(each)}",
            "${lot.holder} · ${lot.user}: ${describe(mine)} → ${describe(mine + lot)}",
            "Cost with charges: ₹${money(cost + fees)}",
            "New money needed: ₹${money(extra)}",
            "Cash after: ₹${money(left)}"
        )
    ) {
        val result = save(context, HoldingsStore.lots + lot)
        if (result.startsWith("Holdings updated")) {
            if (useCash) setCash(context, lot.holder, lot.user, left)
            quantity = ""; price = ""; fee = ""
        }
        onMessage(result)
    }
}

@Composable
private fun SwitchTool() {
    val context = LocalContext.current
    val pick = picker(withStock = true)
    val key = "${pick.holder}|${pick.user}|${pick.ticker}"
    val live = QuoteStore.quotes[pick.ticker]?.price
    var sold by remember(key) { mutableStateOf("") }
    var price by remember(key) { mutableStateOf("") }
    var ticker by remember { mutableStateOf("") }
    var buyPrice by remember { mutableStateOf("") }
    var useCash by remember { mutableStateOf(false) }

    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        NumberField("Qty to sell", sold, modifier = Modifier.weight(1f)) { sold = it }
        NumberField("Price (${live?.let { money(it) } ?: "—"})", price, modifier = Modifier.weight(1f)) { price = it }
    }
    Heading("Buy")
    TickerPrice(ticker, { ticker = it }, buyPrice, { buyPrice = it })
    val balance = cash(context, pick.holder, pick.user)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Add cash balance (₹${money(balance)})", Modifier.weight(1f), fontSize = 13.sp, color = TextPrimary)
        Switch(checked = useCash, onCheckedChange = { useCash = it })
    }

    val count = sold.trim().toIntOrNull() ?: 0
    val sell = if (price.isBlank()) live else number(price)
    val each = number(buyPrice)
    if (count <= 0 || sell == null || each == null) return
    if (count > pick.mine.sumOf { it.quantity }) {
        Text("That is more than ${pick.user} holds.", fontSize = 12.sp, color = Warning)
        return
    }
    val value = count * sell
    val available = value - sellCharges(value) + if (useCash) balance else 0.0
    val most = maxOf(Math.floor(available / (each * 1.0012)), 0.0)
    val spent = most * each
    Info(
        listOf(
            "Cash to invest: ₹${money(available)} (after about ₹${money(sellCharges(value))} charges)",
            "You can buy ${most.toLong()} × ${symbol(ticker)}",
            "Left over: ₹${money(available - spent - buyCharges(spent))}"
        )
    )
}

@Composable
private fun AverageTool() {
    val pick = picker(withStock = true)
    var first by remember { mutableStateOf("") }
    var second by remember { mutableStateOf("") }
    var third by remember { mutableStateOf("") }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        NumberField("Buy price ₹", first, modifier = Modifier.weight(1f)) { first = it }
        NumberField("Qty to buy", second, modifier = Modifier.weight(1f)) { second = it }
    }
    NumberField("Or: target average (₹)", third) { third = it }
    val price = number(first) ?: return
    val old = pick.mine.sumOf { it.quantity }
    val cost = pick.mine.sumOf { it.quantity * it.buyPrice }
    number(second)?.let {
        Info(listOf("New average: ₹${money((cost + it * price) / (old + it))} (invests ₹${whole(it * price)} more)"))
    }
    number(third)?.let { target ->
        val now = cost / old
        val text = if (price < target && target < now) {
            val needed = Math.ceil(old * (now - target) / (target - price))
            "Buy ${needed.toLong()} shares (₹${whole(needed * price)}) to reach ₹${money(target)}"
        } else {
            "The target must be between the buy price and ₹${money(now)}."
        }
        Info(listOf(text))
    }
}

@Composable
private fun CashTool() {
    val context = LocalContext.current
    var version by remember { mutableStateOf(0) }
    val pick = picker(withStock = false)
    val key = "${pick.holder}|${pick.user}"
    val balance = remember(key, version) { cash(context, pick.holder, pick.user) }
    var typed by remember(key) { mutableStateOf("") }

    val all = HoldingsStore.lots.map { it.holder to it.user }.distinct()
    Info(all.map { (h, u) -> "$h · $u: ₹${money(remember(h, u, version) { cash(context, h, u) })}" })
    NumberField("Set cash balance (₹)", typed) { typed = it }
    Button(
        enabled = typed.trim().toDoubleOrNull() != null,
        onClick = {
            setCash(context, pick.holder, pick.user, typed.trim().toDouble())
            typed = ""; version++
        }
    ) { Text("Save balance") }

}

@Composable
private fun SplitTool(onMessage: (String) -> Unit) {
    val context = LocalContext.current
    val lots = HoldingsStore.lots
    val tickers = lots.map { it.ticker }.distinct().sorted()
    var picked by remember { mutableStateOf("") }
    val ticker = picked.takeIf { it in tickers } ?: tickers.first()
    var bonus by remember { mutableStateOf(true) }
    var first by remember(ticker, bonus) { mutableStateOf("") }
    var second by remember(ticker, bonus) { mutableStateOf("") }
    Select("Stock", ticker, tickers) { picked = it }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Pill("Bonus", bonus) { bonus = true }
        Pill("Split", !bonus) { bonus = false }
    }
    NumberField(if (bonus) "Bonus shares given" else "Each share becomes", first) { first = it }
    if (bonus) NumberField("For every (shares held)", second) { second = it }
    val a = number(first) ?: return
    val factor = if (bonus) (number(second)?.let { (a + it) / it } ?: return) else a
    val split = draftSplit(lots, ticker, factor)
    DraftCard(split.lines) {
        onMessage(save(context, split.lots))
        first = ""; second = ""
    }
    Text("Update only once your broker shows the new shares.", fontSize = 11.sp, color = TextSecondary)
}

@Composable
private fun RenameTool(onMessage: (String) -> Unit) {
    val context = LocalContext.current
    val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    val lots = HoldingsStore.lots
    var user by remember { mutableStateOf(false) }
    var picked by remember { mutableStateOf("") }
    var typed by remember { mutableStateOf("") }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Pill("Portfolio", !user) { user = false; typed = "" }
        Pill("User", user) { user = true; typed = "" }
    }
    val names = lots.map { if (user) it.user else it.holder }.distinct()
    val old = picked.takeIf { it in names } ?: names.first()
    Select("Current name", old, names) { picked = it; typed = "" }
    NumberField("New name", typed, KeyboardType.Text) { typed = it }
    val new = typed.trim()
    if (new.isEmpty() || new == old || '|' in new) return
    val count = lots.count { (if (user) it.user else it.holder) == old }
    val merge = if (new in names) "$new already exists, so the two will be merged." else null
    DraftCard(listOfNotNull("$old → $new in $count lots", merge)) {
        val result = save(context, lots.map {
            when {
                user && it.user == old -> it.copy(user = new)
                !user && it.holder == old -> it.copy(holder = new)
                else -> it
            }
        })
        if (result.startsWith("Holdings updated")) {
            renameInWidgets(context, if (user) "user_" else "holder_", old, new)
            renameCash(context, user, old, new)
            if (user && prefs.getString("master", "User1") == old) prefs.edit().putString("master", new).apply()
            PortfolioWidget.updateAll(context)
            typed = ""
        }
        onMessage(result)
    }
}

@Composable
private fun Heading(text: String) =
    Text(text, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = TextPrimary)

@Composable
private fun DraftCard(lines: List<String>, onApply: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
            .background(CardColor).border(1.dp, Outline, RoundedCornerShape(16.dp)).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text("Draft", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
        lines.forEach { Text(it, fontSize = 13.sp, color = TextPrimary) }
    }
    Button(enabled = !HoldingsStore.busy, modifier = Modifier.fillMaxWidth(), onClick = onApply) {
        Text("Update holdings")
    }
}

@Composable
private fun NumberField(
    label: String,
    value: String,
    keyboard: KeyboardType = KeyboardType.Decimal,
    modifier: Modifier = Modifier.fillMaxWidth(),
    onChange: (String) -> Unit
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label, fontSize = 12.sp, maxLines = 1) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        modifier = modifier
    )
}