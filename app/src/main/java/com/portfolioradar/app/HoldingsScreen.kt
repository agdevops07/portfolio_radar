package com.portfolioradar.app

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** index is null when adding a new lot. */
private data class Editing(val index: Int?, val lot: Lot?)

@Composable
fun HoldingsScreen() {
    val context = LocalContext.current
    val lots = HoldingsStore.lots
    var editing by remember { mutableStateOf<Editing?>(null) }
    var deleting by remember { mutableStateOf<Int?>(null) }
    var uploaded by remember { mutableStateOf<List<Lot>?>(null) }
    var message by remember { mutableStateOf("") }

    fun save(updated: List<Lot>, done: String) {
        message = try {
            HoldingsStore.save(context, updated)
            done
        } catch (e: Exception) {
            e.message ?: "Couldn't save holdings"
        }
    }

    val upload = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try {
                val text = context.contentResolver.openInputStream(uri)!!
                    .bufferedReader().use { it.readText() }
                val parsed = parseHoldings(text)
                require(parsed.isNotEmpty()) { "No holdings found in that file" }
                uploaded = parsed
                message = ""
            } catch (e: Exception) {
                message = e.message ?: "Couldn't read that file"
            }
        }
    }

    val export = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/csv")
    ) { uri ->
        if (uri != null) {
            message = try {
                context.contentResolver.openOutputStream(uri, "wt")!!
                    .bufferedWriter().use { it.write(toCsv(HoldingsStore.lots)) }
                "Exported ${HoldingsStore.lots.size} lots."
            } catch (e: Exception) {
                e.message ?: "Couldn't export"
            }
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().navigationBarsPadding(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { editing = Editing(null, null) },
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 8.dp)
                ) { Text("Add", maxLines = 1) }
                OutlinedButton(
                    onClick = { upload.launch(arrayOf("*/*")) },
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 8.dp)
                ) { Text("Upload CSV", maxLines = 1) }
                OutlinedButton(
                    onClick = { export.launch("holdings.csv") },
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 8.dp)
                ) { Text("Export", maxLines = 1) }
            }
        }

        val notice = message.ifBlank { HoldingsStore.loadError.orEmpty() }
        if (notice.isNotBlank()) {
            item { Text(notice, fontSize = 12.sp, color = Warning) }
        }

        item { Text("${lots.size} lots", fontSize = 12.sp, color = TextSecondary) }

        itemsIndexed(lots) { index, lot ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(CardColor)
                    .padding(start = 14.dp, top = 10.dp, bottom = 10.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        lot.ticker,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        "${lot.quantity} @ ₹${whole(lot.buyPrice)}",
                        fontSize = 13.sp,
                        color = TextPrimary
                    )
                    Text(
                        listOf(lot.holder, lot.user, lot.buyDate)
                            .filter { it.isNotBlank() }
                            .joinToString(" · "),
                        fontSize = 11.sp,
                        color = TextSecondary
                    )
                }
                TextButton(onClick = { editing = Editing(index, lot) }) { Text("Edit") }
                TextButton(onClick = { deleting = index }) { Text("Delete", color = Negative) }
            }
        }
    }

    editing?.let { current ->
        LotDialog(
            lot = current.lot,
            onDismiss = { editing = null },
            onSave = { lot ->
                val updated = HoldingsStore.lots.toMutableList()
                if (current.index == null) updated.add(lot) else updated[current.index] = lot
                save(updated, "Saved ${lot.ticker}.")
                editing = null
            }
        )
    }

    deleting?.let { index ->
        val lot = lots.getOrNull(index) ?: return@let
        ConfirmDialog(
            title = "Delete this lot?",
            body = "${lot.ticker}: ${lot.quantity} shares, ${lot.holder}, ${lot.user}",
            action = "Delete",
            onDismiss = { deleting = null },
            onConfirm = {
                save(lots.filterIndexed { i, _ -> i != index }, "Deleted ${lot.ticker}.")
                deleting = null
            }
        )
    }

    uploaded?.let { newLots ->
        ConfirmDialog(
            title = "Replace holdings?",
            body = "Your ${lots.size} lots will be replaced by ${newLots.size} lots from the file.",
            action = "Replace",
            onDismiss = { uploaded = null },
            onConfirm = {
                save(newLots, "Uploaded ${newLots.size} lots.")
                uploaded = null
            }
        )
    }
}

@Composable
private fun ConfirmDialog(
    title: String,
    body: String,
    action: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(body) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(action) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun LotDialog(lot: Lot?, onDismiss: () -> Unit, onSave: (Lot) -> Unit) {
    var ticker by remember { mutableStateOf(lot?.ticker ?: "") }
    var quantity by remember { mutableStateOf(lot?.quantity?.toString() ?: "") }
    var price by remember { mutableStateOf(lot?.buyPrice?.toString() ?: "") }
    var date by remember { mutableStateOf(lot?.buyDate ?: "") }
    var holder by remember { mutableStateOf(lot?.holder ?: "") }
    var user by remember { mutableStateOf(lot?.user ?: "") }
    var error by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (lot == null) "Add lot" else "Edit lot") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Field("Ticker (e.g. JASH.NS)", ticker) { ticker = it }
                Field("Quantity", quantity, KeyboardType.Number) { quantity = it }
                Field("Buy price (₹)", price, KeyboardType.Decimal) { price = it }
                Field("Buy date (DD-MM-YYYY)", date) { date = it }
                Field("Holder", holder) { holder = it }
                Field("User", user) { user = it }
                if (error.isNotBlank()) {
                    Text(error, fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                try {
                    onSave(makeLot(ticker, quantity, price, date, holder, user))
                } catch (e: IllegalArgumentException) {
                    error = e.message ?: "Check the values"
                }
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun Field(
    label: String,
    value: String,
    keyboard: KeyboardType = KeyboardType.Text,
    onChange: (String) -> Unit
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        modifier = Modifier.fillMaxWidth()
    )
}