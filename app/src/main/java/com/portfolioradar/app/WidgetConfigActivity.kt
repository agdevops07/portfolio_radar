package com.portfolioradar.app

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import androidx.lifecycle.lifecycleScope

/** Shown when a widget is added, or when its user name is tapped. */
class WidgetConfigActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val id = intent.getIntExtra(
            AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID
        )
        // Backing out must not add the widget.
        setResult(RESULT_CANCELED)
        if (id == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }

        HoldingsStore.load(this)
        QuoteStore.load(this)
        val users = HoldingsStore.lots.map { it.user }.distinct()

        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Accent, surface = CardColor)) {
                Surface(modifier = Modifier.fillMaxSize(), color = Background) {
                    var user by remember {
                        mutableStateOf(PortfolioWidget.selectedUser(this, id))
                    }
                    var open by remember { mutableStateOf(false) }

                    Column(
                        modifier = Modifier.safeDrawingPadding().padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        Text("Show portfolio for", fontSize = 18.sp, color = TextPrimary)
                        Box {
                            OutlinedButton(
                                onClick = { open = true },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(user.ifEmpty { "All users" } + "  ▾")
                            }
                            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                                (listOf("") + users).forEach { option ->
                                    DropdownMenuItem(
                                        text = { Text(option.ifEmpty { "All users" }) },
                                        onClick = {
                                            user = option
                                            open = false
                                        }
                                    )
                                }
                            }
                        }
                        Button(
                            onClick = { done(id, user) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Save widget")
                        }
                    }
                }
            }
        }
    }

    private fun done(id: Int, user: String) {
        PortfolioWidget.selectUser(this, id, user)
        setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id))
        if (Market.needsFetch(QuoteStore.fetchedAt)) {
            lifecycleScope.launch {
                Refresher.refresh(applicationContext)
                finish()
            }
        } else {
            finish()
        }
    }
}
