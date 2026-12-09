package com.example.docopen.ui.viewer

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.SaveAs
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.docopen.model.ParsedDocument

private enum class TextReaderTheme(
    val label: String,
    val bg: Color,
    val fg: Color,
    val lineNumFg: Color
) {
    LIGHT("Terang", Color(0xFFFFFFFF), Color(0xFF1E293B), Color(0xFF94A3B8)),
    SEPIA("Sepia", Color(0xFFFDF6E3), Color(0xFF433422), Color(0xFFA1887F)),
    DARK("Gelap", Color(0xFF0F172A), Color(0xFFE2E8F0), Color(0xFF64748B))
}

@Composable
fun TextViewer(
    document: ParsedDocument.Text,
    searchQuery: String,
    showControls: Boolean,
    modifier: Modifier = Modifier,
    isEditing: Boolean = false,
    onSaveText: (String) -> Unit = {},
    onSaveAsText: (String) -> Unit = {},
    onCancelEdit: () -> Unit = {}
) {
    var fontSizeSp by remember { mutableFloatStateOf(14f) }
    var showLineNumbers by remember { mutableStateOf(true) }
    var wordWrap by remember { mutableStateOf(true) }
    var readerTheme by remember { mutableStateOf(TextReaderTheme.LIGHT) }

    val initialText = remember(document) { document.lines.joinToString("\n") }
    var editedText by remember(document, isEditing) { mutableStateOf(initialText) }
    val isDirty = editedText != initialText

    val matchCount = remember(document.lines, searchQuery) {
        if (searchQuery.isBlank()) 0
        else document.lines.sumOf { line -> countOccurrences(line, searchQuery) }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(readerTheme.bg)
    ) {
        if (showControls) {
            Surface(
                tonalElevation = 2.dp,
                color = MaterialTheme.colorScheme.surface
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        FilterChip(
                            selected = showLineNumbers,
                            onClick = { showLineNumbers = !showLineNumbers },
                            label = { Text("Nomor Baris") }
                        )
                        FilterChip(
                            selected = wordWrap,
                            onClick = { wordWrap = !wordWrap },
                            label = { Text("Wrap Teks") }
                        )
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TextReaderTheme.entries.forEach { theme ->
                            FilterChip(
                                selected = readerTheme == theme,
                                onClick = { readerTheme = theme },
                                label = { Text(theme.label) }
                            )
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "Ukuran ${fontSizeSp.toInt()}sp",
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(end = 12.dp)
                        )
                        Slider(
                            value = fontSizeSp,
                            onValueChange = { fontSizeSp = it },
                            valueRange = 11f..24f,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
            HorizontalDivider()
        }

        if (isEditing) {
            Surface(tonalElevation = 2.dp, color = MaterialTheme.colorScheme.surface) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    TextButton(onClick = onCancelEdit) {
                        Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Tutup")
                    }
                    if (isDirty) {
                        Text(
                            text = "• Diubah",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    OutlinedButton(
                        onClick = { onSaveAsText(editedText) },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Icon(Icons.Default.SaveAs, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Simpan As", style = MaterialTheme.typography.labelMedium)
                    }
                    Button(
                        onClick = { onSaveText(editedText) },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Simpan", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
            HorizontalDivider()

            BasicTextField(
                value = editedText,
                onValueChange = { editedText = it },
                textStyle = TextStyle(
                    fontSize = fontSizeSp.sp,
                    lineHeight = (fontSizeSp * 1.45f).sp,
                    fontFamily = FontFamily.Monospace,
                    color = readerTheme.fg
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(14.dp)
            )
            return@Column
        }

        if (document.isTruncated || searchQuery.isNotBlank()) {
            Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = if (document.isTruncated) "Menampilkan 4 MB pertama (${document.encodingName})" else "${document.lines.size} baris • ${document.encodingName}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    if (searchQuery.isNotBlank()) {
                        Text(
                            text = "$matchCount cocok",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    }
                }
            }
        }

        val hScroll = rememberScrollState()
        val listModifier = if (wordWrap) {
            Modifier.fillMaxSize()
        } else {
            Modifier
                .fillMaxSize()
                .horizontalScroll(hScroll)
        }

        SelectionContainer(modifier = Modifier.weight(1f)) {
            LazyColumn(
                modifier = listModifier,
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                itemsIndexed(document.lines) { idx, line ->
                    Row(modifier = Modifier.fillMaxWidth()) {
                        if (showLineNumbers) {
                            Text(
                                text = "${idx + 1}",
                                fontSize = (fontSizeSp - 1f).sp,
                                fontFamily = FontFamily.Monospace,
                                color = readerTheme.lineNumFg,
                                modifier = Modifier
                                    .widthIn(min = 40.dp)
                                    .padding(end = 10.dp)
                            )
                        }
                        Text(
                            text = highlightText(line, searchQuery),
                            fontSize = fontSizeSp.sp,
                            lineHeight = (fontSizeSp * 1.45f).sp,
                            fontFamily = FontFamily.Monospace,
                            color = readerTheme.fg,
                            softWrap = wordWrap
                        )
                    }
                }
            }
        }
    }
}

internal fun highlightText(text: String, query: String): AnnotatedString {
    if (query.isBlank() || text.isEmpty()) return AnnotatedString(text)
    val lowerText = text.lowercase()
    val lowerQuery = query.lowercase()
    return buildAnnotatedString {
        append(text)
        var startIndex = 0
        while (true) {
            val found = lowerText.indexOf(lowerQuery, startIndex)
            if (found < 0) break
            addStyle(
                style = SpanStyle(
                    background = Color(0xFFFACC15),
                    color = Color(0xFF0F172A)
                ),
                start = found,
                end = found + query.length
            )
            startIndex = found + query.length
        }
    }
}

internal fun countOccurrences(text: String, query: String): Int {
    if (query.isBlank()) return 0
    val lowerText = text.lowercase()
    val lowerQuery = query.lowercase()
    var count = 0
    var idx = 0
    while (true) {
        val found = lowerText.indexOf(lowerQuery, idx)
        if (found < 0) break
        count++
        idx = found + query.length
    }
    return count
}
