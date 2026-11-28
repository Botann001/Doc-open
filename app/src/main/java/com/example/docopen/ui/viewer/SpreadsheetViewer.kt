package com.example.docopen.ui.viewer

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.docopen.model.CellCoord
import com.example.docopen.model.ParsedDocument

@Composable
fun SpreadsheetViewer(
    document: ParsedDocument.Spreadsheet,
    searchQuery: String,
    modifier: Modifier = Modifier
) {
    val sheets = document.sheets
    if (sheets.isEmpty()) {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Spreadsheet tidak memiliki sheet")
        }
        return
    }

    var selectedSheetIndex by remember(document) { mutableIntStateOf(0) }
    val safeIndex = selectedSheetIndex.coerceIn(0, sheets.lastIndex)
    val sheet = sheets[safeIndex]
    var selectedCoord by remember(safeIndex, document) { mutableStateOf(CellCoord(0, 0)) }

    Column(modifier = modifier.fillMaxSize()) {
        if (sheets.size > 1) {
            PrimaryScrollableTabRow(
                selectedTabIndex = safeIndex,
                edgePadding = 12.dp
            ) {
                sheets.forEachIndexed { idx, s ->
                    Tab(
                        selected = idx == safeIndex,
                        onClick = { selectedSheetIndex = idx },
                        text = { Text(s.name, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    )
                }
            }
        }

        // Formula & cell inspector bar
        val selectedVal = sheet.getCell(selectedCoord.row, selectedCoord.col)
        val cellLabel = "${columnName(selectedCoord.col)}${selectedCoord.row + 1}"
        Surface(
            tonalElevation = 2.dp,
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.primaryContainer
                ) {
                    Text(
                        text = cellLabel,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
                val inspectorText = when {
                    selectedVal == null -> "(kosong)"
                    selectedVal.rawFormula != null -> "${selectedVal.rawFormula}  →  ${selectedVal.displayText}"
                    else -> selectedVal.displayText
                }
                Text(
                    text = inspectorText,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        HorizontalDivider()

        val hScroll = rememberScrollState()
        val displayRows = sheet.rowCount.coerceAtLeast(1)
        val displayCols = sheet.colCount.coerceAtLeast(1)
        val colWidth = 116.dp
        val rowNumWidth = 52.dp
        val rowHeight = 38.dp
        val gridLineColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.6f)

        // Sticky Column Header Row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceVariant)
        ) {
            Box(
                modifier = Modifier
                    .width(rowNumWidth)
                    .height(34.dp)
                    .border(0.5.dp, gridLineColor),
                contentAlignment = Alignment.Center
            ) {
                Text("#", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
            }
            Row(modifier = Modifier.horizontalScroll(hScroll)) {
                for (c in 0 until displayCols) {
                    Box(
                        modifier = Modifier
                            .width(colWidth)
                            .height(34.dp)
                            .border(0.5.dp, gridLineColor),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = columnName(c),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }

        LazyColumn(modifier = Modifier.fillMaxSize()) {
            items(count = displayRows, key = { it }) { r ->
                Row(modifier = Modifier.fillMaxWidth()) {
                    // Sticky Row Number
                    Box(
                        modifier = Modifier
                            .width(rowNumWidth)
                            .height(rowHeight)
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f))
                            .border(0.5.dp, gridLineColor),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "${r + 1}",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    Row(modifier = Modifier.horizontalScroll(hScroll)) {
                        for (c in 0 until displayCols) {
                            val coord = CellCoord(r, c)
                            val cell = sheet.getCell(r, c)
                            val isSelected = coord == selectedCoord
                            val matchesSearch = searchQuery.isNotBlank() &&
                                (cell?.displayText?.contains(searchQuery, ignoreCase = true) == true)

                            val bgColor = when {
                                isSelected -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)
                                matchesSearch -> Color(0xFFFEF08A)
                                r == 0 -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.35f)
                                else -> MaterialTheme.colorScheme.surface
                            }

                            Box(
                                modifier = Modifier
                                    .width(colWidth)
                                    .height(rowHeight)
                                    .background(bgColor)
                                    .border(
                                        width = if (isSelected) 1.5.dp else 0.5.dp,
                                        color = if (isSelected) MaterialTheme.colorScheme.primary else gridLineColor
                                    )
                                    .clickable { selectedCoord = coord }
                                    .padding(horizontal = 8.dp),
                                contentAlignment = if (cell?.isNumeric == true) Alignment.CenterEnd else Alignment.CenterStart
                            ) {
                                Text(
                                    text = cell?.displayText ?: "",
                                    fontSize = 13.sp,
                                    fontWeight = if (r == 0) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (matchesSearch) Color(0xFF0F172A) else MaterialTheme.colorScheme.onSurface,
                                    textAlign = if (cell?.isNumeric == true) TextAlign.End else TextAlign.Start,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

internal fun columnName(colIndex: Int): String {
    var n = colIndex + 1
    val sb = StringBuilder()
    while (n > 0) {
        val rem = (n - 1) % 26
        sb.append(('A'.code + rem).toChar())
        n = (n - 1) / 26
    }
    return sb.reverse().toString()
}
