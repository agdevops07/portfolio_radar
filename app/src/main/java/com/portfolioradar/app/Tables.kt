package com.portfolioradar.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** One table cell: a main value with an optional smaller line under it. */
class GridCell(
    val text: String,
    val sub: String = "",
    val color: Color? = null,
    val subColor: Color? = null
)

private val weights = listOf(1.7f, 1.1f, 1.1f, 0.9f)

/** Four columns; tapping a title sorts by it, tapping again reverses. */
@Composable
fun TableHeader(titles: List<String>, sort: Int, descending: Boolean, onSort: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().background(InsetColor).padding(horizontal = 10.dp)) {
        titles.forEachIndexed { index, title ->
            val arrow = if (index != sort) "" else if (descending) " ↓" else " ↑"
            Box(
                Modifier.weight(weights[index]).clickable { onSort(index) }.padding(vertical = 9.dp),
                contentAlignment = if (index == 0) Alignment.CenterStart else Alignment.CenterEnd
            ) {
                Text(
                    title + arrow, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1,
                    color = if (index == sort) Accent else TextSecondary
                )
            }
        }
    }
}

@Composable
fun TableRow(cells: List<GridCell>, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().background(CardColor).clickable(onClick = onClick)) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            cells.forEachIndexed { index, cell ->
                Column(
                    Modifier.weight(weights[index]),
                    horizontalAlignment = if (index == 0) Alignment.Start else Alignment.End
                ) {
                    Text(
                        cell.text, fontSize = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        fontWeight = if (index == 0) FontWeight.Bold else FontWeight.Medium,
                        color = cell.color ?: TextPrimary
                    )
                    if (cell.sub.isNotEmpty()) {
                        Text(
                            cell.sub, fontSize = 10.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            color = cell.subColor ?: TextSecondary
                        )
                    }
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(Outline))
    }
}

/** Market value in crores, e.g. "12,345 Cr" or "3.20L Cr". */
fun capText(value: Double): String {
    if (value.isNaN() || value <= 0) return "—"
    val crores = value / 1e7
    return if (crores >= 1e5) "${money(crores / 1e5)}L Cr" else "${whole(crores)} Cr"
}