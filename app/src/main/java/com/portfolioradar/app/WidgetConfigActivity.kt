package com.portfolioradar.app

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

/** Shown when a widget is added or reconfigured from the launcher. */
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

        // Respect the app's light/dark theme preference.
        val themePrefs = getSharedPreferences("theme", Context.MODE_PRIVATE)
        darkMode = themePrefs.getBoolean("dark", true)

        HoldingsStore.load(this)
        QuoteStore.load(this)
        val users = HoldingsStore.lots.map { it.user }.distinct()
        val holders = HoldingsStore.lots.map { it.holder }.distinct()

        setContent {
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
                    outline = Outline
                )
            ) {
                Surface(modifier = Modifier.fillMaxSize(), color = Background) {
                    var user by remember { mutableStateOf(PortfolioWidget.selectedUser(this, id)) }
                    var holder by remember { mutableStateOf(PortfolioWidget.selectedHolder(this, id)) }
                    var holdings by remember { mutableStateOf(PortfolioWidget.showsHoldings(this, id)) }
                    var sort by remember { mutableStateOf(PortfolioWidget.selectedSort(this, id)) }
                    var privacy by remember { mutableStateOf(PortfolioWidget.selectedPrivacy(this, id)) }

                    Column(
                        modifier = Modifier
                            .safeDrawingPadding()
                            .verticalScroll(rememberScrollState())
                            .padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        Text(
                            "Portfolio Widget",
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            color = TextPrimary
                        )

                        ConfigDropdown(
                            label = "User filter",
                            selectedLabel = user.ifEmpty { "All users" },
                            options = (listOf("") + users).map { it to it.ifEmpty { "All users" } },
                            onSelect = { user = it }
                        )

                        ConfigDropdown(
                            label = "Holder filter",
                            selectedLabel = holder.ifEmpty { "All holders" },
                            options = (listOf("") + holders).map { it to it.ifEmpty { "All holders" } },
                            onSelect = { holder = it }
                        )

                        ConfigSectionLabel("Default view mode")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = !holdings,
                                onClick = { holdings = false },
                                label = { Text("Day change") }
                            )
                            FilterChip(
                                selected = holdings,
                                onClick = { holdings = true },
                                label = { Text("Holdings") }
                            )
                        }

                        ConfigDropdown(
                            label = "Sort order",
                            selectedLabel = sort.label,
                            options = WidgetSort.entries.map { it to it.label },
                            onSelect = { sort = it }
                        )

                        ConfigDropdown(
                            label = "Privacy / % only",
                            selectedLabel = privacy.label,
                            options = WidgetPrivacy.entries.map { it to it.label },
                            onSelect = { privacy = it }
                        )

                        Button(
                            onClick = { done(id, user, holder, holdings, sort, privacy) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Save widget")
                        }
                    }
                }
            }
        }
    }

    private fun done(
        id: Int,
        user: String,
        holder: String,
        holdings: Boolean,
        sort: WidgetSort,
        privacy: WidgetPrivacy
    ) {
        PortfolioWidget.configure(this, id, user, holder, holdings, sort, privacy)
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

@Composable
internal fun ConfigSectionLabel(text: String) {
    Text(text, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = TextSecondary)
}

@Composable
internal fun <T> ConfigDropdown(
    label: String,
    selectedLabel: String,
    options: List<Pair<T, String>>,
    onSelect: (T) -> Unit
) {
    var open by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        ConfigSectionLabel(label)
        Box {
            OutlinedButton(
                onClick = { open = true },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("$selectedLabel  ▾")
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                options.forEach { (value, optionLabel) ->
                    DropdownMenuItem(
                        text = { Text(optionLabel) },
                        onClick = {
                            onSelect(value)
                            open = false
                        }
                    )
                }
            }
        }
    }
}
