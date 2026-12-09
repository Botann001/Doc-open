package com.example.docopen.ui.viewer

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FormatAlignLeft
import androidx.compose.material.icons.automirrored.filled.FormatAlignRight
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.FormatAlignCenter
import androidx.compose.material.icons.filled.FormatAlignJustify
import androidx.compose.material.icons.filled.FormatBold
import androidx.compose.material.icons.filled.FormatItalic
import androidx.compose.material.icons.filled.FormatUnderlined
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.SaveAs
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.docopen.model.ParsedDocument
import com.example.docopen.model.TextAlignMode
import com.example.docopen.model.TextRun
import com.example.docopen.model.WordBlock

@Composable
fun WordEditorView(
    document: ParsedDocument.Word,
    onSaveWord: (ParsedDocument.Word) -> Unit,
    onSaveAsWord: (ParsedDocument.Word) -> Unit,
    onCancelEdit: () -> Unit,
    modifier: Modifier = Modifier
) {
    val editableBlocks = remember(document) {
        mutableStateListOf<WordBlock>().apply {
            if (document.blocks.isEmpty()) {
                add(WordBlock.Paragraph(listOf(TextRun(""))))
            } else {
                addAll(document.blocks)
            }
        }
    }
    var activeBlockIdx by remember(document) { mutableIntStateOf(0) }
    var hasChanges by remember(document) { mutableStateOf(false) }

    val activeParagraph = editableBlocks.getOrNull(activeBlockIdx) as? WordBlock.Paragraph

    fun buildUpdatedDocument(): ParsedDocument.Word = document.copy(
        blocks = editableBlocks.toList()
    )

    fun updateActiveParagraph(transform: (WordBlock.Paragraph) -> WordBlock.Paragraph) {
        val current = editableBlocks.getOrNull(activeBlockIdx) as? WordBlock.Paragraph ?: return
        editableBlocks[activeBlockIdx] = transform(current)
        hasChanges = true
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
    ) {
        // Save & cancel header strip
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
                if (hasChanges) {
                    Text(
                        text = "• Diubah",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Spacer(Modifier.weight(1f))
                OutlinedButton(
                    onClick = { onSaveAsWord(buildUpdatedDocument()) },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Icon(Icons.Default.SaveAs, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Simpan As", style = MaterialTheme.typography.labelMedium)
                }
                Button(
                    onClick = {
                        onSaveWord(buildUpdatedDocument())
                        hasChanges = false
                    },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Simpan", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
        HorizontalDivider()

        // Formatting toolbar for focused paragraph
        Surface(tonalElevation = 1.dp, color = MaterialTheme.colorScheme.surface) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val curLevel = activeParagraph?.headingLevel ?: 0
                val curBold = activeParagraph?.runs?.firstOrNull()?.bold == true
                val curItalic = activeParagraph?.runs?.firstOrNull()?.italic == true
                val curUnderline = activeParagraph?.runs?.firstOrNull()?.underline == true
                val curAlign = activeParagraph?.alignment ?: TextAlignMode.LEFT
                val curBullet = activeParagraph?.listPrefix != null

                FilterChip(
                    selected = curLevel == 0,
                    onClick = { updateActiveParagraph { it.copy(headingLevel = 0) } },
                    label = { Text("Normal") }
                )
                FilterChip(
                    selected = curLevel == 1,
                    onClick = { updateActiveParagraph { it.copy(headingLevel = 1) } },
                    label = { Text("H1") }
                )
                FilterChip(
                    selected = curLevel == 2,
                    onClick = { updateActiveParagraph { it.copy(headingLevel = 2) } },
                    label = { Text("H2") }
                )
                FilterChip(
                    selected = curBold,
                    onClick = {
                        updateActiveParagraph { p ->
                            val next = !curBold
                            p.copy(runs = p.runs.map { r -> r.copy(bold = next) })
                        }
                    },
                    label = { Icon(Icons.Default.FormatBold, contentDescription = "Tebal", modifier = Modifier.size(18.dp)) }
                )
                FilterChip(
                    selected = curItalic,
                    onClick = {
                        updateActiveParagraph { p ->
                            val next = !curItalic
                            p.copy(runs = p.runs.map { r -> r.copy(italic = next) })
                        }
                    },
                    label = { Icon(Icons.Default.FormatItalic, contentDescription = "Miring", modifier = Modifier.size(18.dp)) }
                )
                FilterChip(
                    selected = curUnderline,
                    onClick = {
                        updateActiveParagraph { p ->
                            val next = !curUnderline
                            p.copy(runs = p.runs.map { r -> r.copy(underline = next) })
                        }
                    },
                    label = { Icon(Icons.Default.FormatUnderlined, contentDescription = "Garis bawah", modifier = Modifier.size(18.dp)) }
                )
                FilterChip(
                    selected = curBullet,
                    onClick = {
                        updateActiveParagraph { p ->
                            if (curBullet) p.copy(listPrefix = null, indentLeftPt = 0f, hangingIndentPt = 0f)
                            else p.copy(listPrefix = "• ", indentLeftPt = 24f, hangingIndentPt = 14f)
                        }
                    },
                    label = { Icon(Icons.AutoMirrored.Filled.FormatListBulleted, contentDescription = "Daftar poin", modifier = Modifier.size(18.dp)) }
                )
                FilterChip(
                    selected = curAlign == TextAlignMode.LEFT,
                    onClick = { updateActiveParagraph { it.copy(alignment = TextAlignMode.LEFT) } },
                    label = { Icon(Icons.AutoMirrored.Filled.FormatAlignLeft, contentDescription = "Rata kiri", modifier = Modifier.size(18.dp)) }
                )
                FilterChip(
                    selected = curAlign == TextAlignMode.CENTER,
                    onClick = { updateActiveParagraph { it.copy(alignment = TextAlignMode.CENTER) } },
                    label = { Icon(Icons.Default.FormatAlignCenter, contentDescription = "Rata tengah", modifier = Modifier.size(18.dp)) }
                )
                FilterChip(
                    selected = curAlign == TextAlignMode.RIGHT,
                    onClick = { updateActiveParagraph { it.copy(alignment = TextAlignMode.RIGHT) } },
                    label = { Icon(Icons.AutoMirrored.Filled.FormatAlignRight, contentDescription = "Rata kanan", modifier = Modifier.size(18.dp)) }
                )
                FilterChip(
                    selected = curAlign == TextAlignMode.JUSTIFY,
                    onClick = { updateActiveParagraph { it.copy(alignment = TextAlignMode.JUSTIFY) } },
                    label = { Icon(Icons.Default.FormatAlignJustify, contentDescription = "Rata kiri-kanan", modifier = Modifier.size(18.dp)) }
                )
                FilterChip(
                    selected = false,
                    onClick = {
                        val insertAt = (activeBlockIdx + 1).coerceIn(0, editableBlocks.size)
                        editableBlocks.add(insertAt, WordBlock.Paragraph(listOf(TextRun(""))))
                        activeBlockIdx = insertAt
                        hasChanges = true
                    },
                    label = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(3.dp))
                            Text("Paragraf")
                        }
                    }
                )
            }
        }
        HorizontalDivider()

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            itemsIndexed(editableBlocks) { idx, block ->
                val isSelected = idx == activeBlockIdx
                when (block) {
                    is WordBlock.Paragraph -> {
                        val baseRun = block.runs.firstOrNull()
                        val textColor = parseHexColor(baseRun?.colorHex) ?: MaterialTheme.colorScheme.onSurface
                        val fontSize = when (block.headingLevel) {
                            1 -> 19.sp
                            2 -> 16.sp
                            3 -> 15.sp
                            else -> (baseRun?.fontSizeSp ?: 14f).coerceIn(12f, 22f).sp
                        }
                        val align = when (block.alignment) {
                            TextAlignMode.CENTER -> TextAlign.Center
                            TextAlignMode.RIGHT -> TextAlign.End
                            TextAlignMode.JUSTIFY -> TextAlign.Justify
                            TextAlignMode.LEFT -> TextAlign.Start
                        }

                        Card(
                            shape = RoundedCornerShape(12.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(
                                    if (isSelected) Modifier.border(
                                        1.5.dp,
                                        MaterialTheme.colorScheme.primary,
                                        RoundedCornerShape(12.dp)
                                    ) else Modifier
                                )
                                .clickable { activeBlockIdx = idx }
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = when {
                                            block.headingLevel > 0 -> "Heading ${block.headingLevel}"
                                            block.listPrefix != null -> "Poin (${block.listPrefix.trim()})"
                                            else -> "Paragraf ${idx + 1}"
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Row {
                                        if (idx > 0) {
                                            IconButton(
                                                onClick = {
                                                    val item = editableBlocks.removeAt(idx)
                                                    editableBlocks.add(idx - 1, item)
                                                    activeBlockIdx = idx - 1
                                                    hasChanges = true
                                                },
                                                modifier = Modifier.size(28.dp)
                                            ) {
                                                Icon(Icons.Default.ArrowUpward, contentDescription = "Naik", modifier = Modifier.size(16.dp))
                                            }
                                        }
                                        if (idx < editableBlocks.lastIndex) {
                                            IconButton(
                                                onClick = {
                                                    val item = editableBlocks.removeAt(idx)
                                                    editableBlocks.add(idx + 1, item)
                                                    activeBlockIdx = idx + 1
                                                    hasChanges = true
                                                },
                                                modifier = Modifier.size(28.dp)
                                            ) {
                                                Icon(Icons.Default.ArrowDownward, contentDescription = "Turun", modifier = Modifier.size(16.dp))
                                            }
                                        }
                                        if (editableBlocks.size > 1) {
                                            IconButton(
                                                onClick = {
                                                    editableBlocks.removeAt(idx)
                                                    activeBlockIdx = activeBlockIdx.coerceIn(0, (editableBlocks.size - 1).coerceAtLeast(0))
                                                    hasChanges = true
                                                },
                                                modifier = Modifier.size(28.dp)
                                            ) {
                                                Icon(Icons.Default.DeleteOutline, contentDescription = "Hapus", modifier = Modifier.size(16.dp))
                                            }
                                        }
                                    }
                                }

                                OutlinedTextField(
                                    value = block.plainText,
                                    onValueChange = { newText ->
                                        editableBlocks[idx] = block.copy(
                                            runs = updateRunsPreservingSpans(block.runs, newText)
                                        )
                                        hasChanges = true
                                    },
                                    textStyle = TextStyle(
                                        fontSize = fontSize,
                                        fontWeight = if (block.headingLevel > 0 || baseRun?.bold == true) FontWeight.Bold else FontWeight.Normal,
                                        fontStyle = if (baseRun?.italic == true) FontStyle.Italic else FontStyle.Normal,
                                        textDecoration = if (baseRun?.underline == true) TextDecoration.Underline else TextDecoration.None,
                                        textAlign = align,
                                        color = if (textColor.alpha > 0.1f) textColor else MaterialTheme.colorScheme.onSurface
                                    ),
                                    placeholder = { Text("Ketik teks paragraf...") },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .onFocusChanged { if (it.isFocused) activeBlockIdx = idx }
                                )
                            }
                        }
                    }

                    is WordBlock.Table -> {
                        Card(
                            shape = RoundedCornerShape(12.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = "Tabel (${block.rows.size} baris)",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                block.rows.forEachIndexed { rIdx, rowCells ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        rowCells.forEachIndexed { cIdx, cellParas ->
                                            val cellText = cellParas.joinToString("\n") { it.plainText }
                                            OutlinedTextField(
                                                value = cellText,
                                                onValueChange = { updated ->
                                                    val newRows = block.rows.mapIndexed { rr, cells ->
                                                        if (rr != rIdx) cells
                                                        else cells.mapIndexed { cc, paras ->
                                                            if (cc != cIdx) paras
                                                            else {
                                                                val tpl = paras.firstOrNull()?.runs?.firstOrNull()
                                                                    ?: TextRun(updated, bold = rIdx == 0)
                                                                listOf(
                                                                    WordBlock.Paragraph(
                                                                        runs = listOf(tpl.copy(text = updated))
                                                                    )
                                                                )
                                                            }
                                                        }
                                                    }
                                                    editableBlocks[idx] = block.copy(rows = newRows)
                                                    hasChanges = true
                                                },
                                                textStyle = TextStyle(
                                                    fontSize = 13.sp,
                                                    fontWeight = if (rIdx == 0) FontWeight.SemiBold else FontWeight.Normal
                                                ),
                                                modifier = Modifier.weight(1f)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    is WordBlock.Image -> {
                        val bytes = document.media[block.mediaId]
                        val bmp = remember(bytes) {
                            bytes?.let { runCatching { BitmapFactory.decodeByteArray(it, 0, it.size) }.getOrNull() }
                        }
                        Card(
                            shape = RoundedCornerShape(12.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                if (bmp != null) {
                                    Image(
                                        bitmap = bmp.asImageBitmap(),
                                        contentDescription = block.description,
                                        contentScale = ContentScale.Fit,
                                        modifier = Modifier.size(64.dp)
                                    )
                                }
                                Text(
                                    text = block.description.ifBlank { "Gambar Dokumen" },
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.weight(1f)
                                )
                                IconButton(
                                    onClick = {
                                        editableBlocks.removeAt(idx)
                                        hasChanges = true
                                    }
                                ) {
                                    Icon(Icons.Default.DeleteOutline, contentDescription = "Hapus gambar")
                                }
                            }
                        }
                    }

                    is WordBlock.PageBreak -> {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            HorizontalDivider(modifier = Modifier.weight(1f))
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                modifier = Modifier.padding(horizontal = 8.dp)
                            ) {
                                Text(
                                    text = "Pemisah Halaman",
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                )
                            }
                            HorizontalDivider(modifier = Modifier.weight(1f))
                            IconButton(
                                onClick = {
                                    editableBlocks.removeAt(idx)
                                    hasChanges = true
                                },
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(Icons.Default.DeleteOutline, contentDescription = "Hapus pemisah", modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Memperbarui teks paragraf tanpa menghapus format inline (bold/italic/warna) pada bagian
 * awalan dan akhiran yang tidak ikut diedit.
 */
internal fun updateRunsPreservingSpans(oldRuns: List<TextRun>, newText: String): List<TextRun> {
    if (oldRuns.isEmpty()) return listOf(TextRun(newText))
    if (oldRuns.size == 1) return listOf(oldRuns[0].copy(text = newText))
    val oldText = oldRuns.joinToString("") { it.text }
    if (oldText == newText) return oldRuns
    if (newText.isEmpty()) return listOf(oldRuns[0].copy(text = ""))

    var prefixLen = 0
    val maxPrefix = minOf(oldText.length, newText.length)
    while (prefixLen < maxPrefix && oldText[prefixLen] == newText[prefixLen]) {
        prefixLen++
    }

    var suffixLen = 0
    val maxSuffix = minOf(oldText.length - prefixLen, newText.length - prefixLen)
    while (suffixLen < maxSuffix &&
        oldText[oldText.length - 1 - suffixLen] == newText[newText.length - 1 - suffixLen]
    ) {
        suffixLen++
    }

    val oldSuffixStart = oldText.length - suffixLen
    val insertedMid = newText.substring(prefixLen, newText.length - suffixLen)

    val prefixRuns = ArrayList<TextRun>()
    val suffixRuns = ArrayList<TextRun>()
    var styleAtEdit: TextRun? = null

    var cursor = 0
    for (run in oldRuns) {
        val runStart = cursor
        val runEnd = cursor + run.text.length
        cursor = runEnd

        if (styleAtEdit == null && prefixLen in runStart..runEnd && run.text.isNotEmpty()) {
            styleAtEdit = run
        }
        if (runEnd <= prefixLen) {
            prefixRuns.add(run)
        } else if (runStart < prefixLen) {
            prefixRuns.add(run.copy(text = run.text.substring(0, prefixLen - runStart)))
        }

        if (runStart >= oldSuffixStart) {
            suffixRuns.add(run)
        } else if (runEnd > oldSuffixStart) {
            suffixRuns.add(run.copy(text = run.text.substring(oldSuffixStart - runStart)))
        }
    }

    val result = ArrayList<TextRun>(prefixRuns.size + suffixRuns.size + 1)
    result.addAll(prefixRuns)
    if (insertedMid.isNotEmpty()) {
        val tpl = styleAtEdit ?: prefixRuns.lastOrNull() ?: suffixRuns.firstOrNull() ?: oldRuns.first()
        result.add(tpl.copy(text = insertedMid))
    }
    result.addAll(suffixRuns)
    return mergeAdjacentIdenticalRuns(result)
}

private fun mergeAdjacentIdenticalRuns(runs: List<TextRun>): List<TextRun> {
    if (runs.size <= 1) return runs
    val merged = ArrayList<TextRun>(runs.size)
    for (run in runs) {
        if (run.text.isEmpty()) continue
        val prev = merged.lastOrNull()
        if (prev != null && prev.copy(text = "") == run.copy(text = "")) {
            merged[merged.lastIndex] = prev.copy(text = prev.text + run.text)
        } else {
            merged.add(run)
        }
    }
    return merged.ifEmpty { listOf(runs.first().copy(text = "")) }
}
