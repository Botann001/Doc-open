package com.example.docopen.ui.viewer

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.docopen.model.DocFontFamily
import com.example.docopen.model.ParsedDocument
import com.example.docopen.model.TabAlign
import com.example.docopen.model.TabLeader
import com.example.docopen.model.TextAlignMode
import com.example.docopen.model.TextRun
import com.example.docopen.model.WordBlock
import com.example.docopen.model.splitWordBlocksIntoPages

private enum class WordLayoutMode(val label: String) {
    PAGE_A4("Halaman A4"),
    MOBILE_REFLOW("Mode HP")
}

private enum class WordPaperTheme(
    val label: String,
    val canvasBg: Color,
    val paperBg: Color,
    val defaultInk: Color,
    val tableHeaderBg: Color,
    val borderColor: Color,
    val cropMarkColor: Color
) {
    WHITE(
        label = "Kertas Putih",
        canvasBg = Color(0xFFE6E9EF),
        paperBg = Color(0xFFFFFFFF),
        defaultInk = Color(0xFF111827),
        tableHeaderBg = Color(0xFFEFF6FF),
        borderColor = Color(0xFFCBD5E1),
        cropMarkColor = Color(0xFFB8C0CC)
    ),
    SEPIA(
        label = "Sepia",
        canvasBg = Color(0xFFE7DEC8),
        paperBg = Color(0xFFFDF6E3),
        defaultInk = Color(0xFF3E2F1C),
        tableHeaderBg = Color(0xFFF3E9D2),
        borderColor = Color(0xFFD4C5A3),
        cropMarkColor = Color(0xFFC4B38D)
    ),
    DARK(
        label = "Gelap",
        canvasBg = Color(0xFF0B1120),
        paperBg = Color(0xFF1E293B),
        defaultInk = Color(0xFFF1F5F9),
        tableHeaderBg = Color(0xFF283548),
        borderColor = Color(0xFF475569),
        cropMarkColor = Color(0xFF475569)
    )
}

@Composable
fun WordViewer(
    document: ParsedDocument.Word,
    searchQuery: String,
    showControls: Boolean,
    modifier: Modifier = Modifier,
    isEditing: Boolean = false,
    onSaveWord: (ParsedDocument.Word) -> Unit = {},
    onSaveAsWord: (ParsedDocument.Word) -> Unit = {},
    onCancelEdit: () -> Unit = {}
) {
    if (isEditing) {
        WordEditorView(
            document = document,
            onSaveWord = onSaveWord,
            onSaveAsWord = onSaveAsWord,
            onCancelEdit = onCancelEdit,
            modifier = modifier
        )
        return
    }
    var layoutMode by remember { mutableStateOf(WordLayoutMode.PAGE_A4) }
    var textScale by remember { mutableFloatStateOf(1f) }
    var paperTheme by remember { mutableStateOf(WordPaperTheme.WHITE) }

    var pageZoom by remember { mutableFloatStateOf(1f) }
    var pagePan by remember { mutableStateOf(Offset.Zero) }

    val pages = remember(document.blocks) { splitWordBlocksIntoPages(document.blocks) }
    val pageSpecs = remember(document, pages) {
        document.resolvePageSpecs(pages.map { it.startBlockIndex })
    }
    val anyFooterHasPageNumber = remember(document.footerBlocks, document.sections) {
        fun List<WordBlock>.hasPageNum(): Boolean = any { block ->
            block is WordBlock.Paragraph && block.plainText.contains("{{PAGE_NUMBER}}")
        }
        document.footerBlocks.hasPageNum() || document.sections.any {
            it.footerBlocks.hasPageNum() || it.firstPageFooterBlocks.hasPageNum()
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(paperTheme.canvasBg)
    ) {
        // Unified compact mode + zoom bar (keeps paper corners unobstructed)
        Surface(tonalElevation = 1.dp, color = MaterialTheme.colorScheme.surface) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                WordLayoutMode.entries.forEach { mode ->
                    FilterChip(
                        selected = layoutMode == mode,
                        onClick = {
                            layoutMode = mode
                            pageZoom = 1f
                            pagePan = Offset.Zero
                        },
                        label = { Text(mode.label, style = MaterialTheme.typography.labelMedium) }
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                if (layoutMode == WordLayoutMode.PAGE_A4) {
                    IconButton(
                        onClick = {
                            pageZoom = (pageZoom - 0.35f).coerceAtLeast(1f)
                            if (pageZoom <= 1.02f) pagePan = Offset.Zero
                        },
                        enabled = pageZoom > 1.02f,
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(Icons.Default.Remove, contentDescription = "Perkecil", modifier = Modifier.size(18.dp))
                    }
                    Text(
                        text = "${(pageZoom * 100).toInt()}%",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (pageZoom > 1.02f) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    IconButton(
                        onClick = { pageZoom = (pageZoom + 0.35f).coerceAtMost(3.5f) },
                        enabled = pageZoom < 3.48f,
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(Icons.Default.Add, contentDescription = "Perbesar", modifier = Modifier.size(18.dp))
                    }
                    if (pageZoom > 1.05f) {
                        IconButton(
                            onClick = {
                                pageZoom = 1f
                                pagePan = Offset.Zero
                            },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(Icons.Default.RestartAlt, contentDescription = "Reset Zoom", modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }
        HorizontalDivider()

        if (showControls) {
            Surface(tonalElevation = 2.dp, color = MaterialTheme.colorScheme.surface) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        WordPaperTheme.entries.forEach { theme ->
                            FilterChip(
                                selected = paperTheme == theme,
                                onClick = { paperTheme = theme },
                                label = { Text(theme.label) }
                            )
                        }
                    }
                    if (layoutMode == WordLayoutMode.MOBILE_REFLOW) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "Skala Teks ${(textScale * 100).toInt()}%",
                                style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.padding(end = 12.dp)
                            )
                            Slider(
                                value = textScale,
                                onValueChange = { textScale = it },
                                valueRange = 0.8f..1.6f,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
            HorizontalDivider()
        }

        if (document.note != null) {
            Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
                Text(
                    text = document.note,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                )
            }
        }

        if (layoutMode == WordLayoutMode.PAGE_A4) {
            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                val outerPad = 8.dp
                val usableWidthDp = (maxWidth - outerPad * 2).value.coerceAtLeast(240f)

                val transformState = rememberTransformableState { zoomChange, panChange, _ ->
                    val newZoom = (pageZoom * zoomChange).coerceIn(1f, 3.5f)
                    pageZoom = newZoom
                    pagePan = if (newZoom <= 1.02f) {
                        Offset.Zero
                    } else {
                        Offset(
                            x = (pagePan.x + panChange.x).coerceIn(-900f, 900f),
                            y = (pagePan.y + panChange.y).coerceIn(-900f, 900f)
                        )
                    }
                }

                SelectionContainer(modifier = Modifier.fillMaxSize()) {
                    LazyColumn(
                        userScrollEnabled = pageZoom <= 1.05f,
                        contentPadding = PaddingValues(outerPad),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier
                            .fillMaxSize()
                            .transformable(state = transformState, canPan = { pageZoom > 1.02f })
                            .pointerInput(Unit) {
                                detectTapGestures(
                                    onDoubleTap = {
                                        if (pageZoom > 1.05f) {
                                            pageZoom = 1f
                                            pagePan = Offset.Zero
                                        } else {
                                            pageZoom = 1.85f
                                        }
                                    }
                                )
                            }
                            .graphicsLayer {
                                scaleX = pageZoom
                                scaleY = pageZoom
                                translationX = pagePan.x
                                translationY = pagePan.y
                            }
                    ) {
                        itemsIndexed(pages) { pageIdx, pageSlice ->
                            val pageSpec = pageSpecs[pageIdx]
                            val secSettings = pageSpec.pageSettings
                            val a4Scale = usableWidthDp / secSettings.pageWidthPt
                            val scaledMinPageHeight = (secSettings.pageHeightPt * a4Scale).dp
                            val marginStart = (secSettings.marginLeftPt * a4Scale).dp
                            val marginEnd = (secSettings.marginRightPt * a4Scale).dp
                            val marginTop = (secSettings.marginTopPt * a4Scale).dp
                            val marginBottom = (secSettings.marginBottomPt * a4Scale).dp
                            val pageBlocks = pageSlice.blocks

                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = scaledMinPageHeight),
                                shape = RoundedCornerShape(3.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = paperTheme.paperBg,
                                    contentColor = paperTheme.defaultInk
                                ),
                                elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = scaledMinPageHeight)
                                        .drawBehind {
                                            // Subtle Word/WPS style page-margin crop marks
                                            val ml = marginStart.toPx()
                                            val mr = size.width - marginEnd.toPx()
                                            val mt = marginTop.toPx()
                                            val mb = size.height - marginBottom.toPx()
                                            val arm = 8.dp.toPx()
                                            val stroke = 0.8.dp.toPx()
                                            val c = paperTheme.cropMarkColor
                                            if (mr > ml + arm * 2 && mb > mt + arm * 2) {
                                                // Top-left (outside corner: _| )
                                                drawLine(c, Offset(ml - arm, mt), Offset(ml, mt), stroke)
                                                drawLine(c, Offset(ml, mt - arm), Offset(ml, mt), stroke)
                                                // Top-right ( |_ )
                                                drawLine(c, Offset(mr, mt), Offset(mr + arm, mt), stroke)
                                                drawLine(c, Offset(mr, mt - arm), Offset(mr, mt), stroke)
                                                // Bottom-left ( ┐ )
                                                drawLine(c, Offset(ml - arm, mb), Offset(ml, mb), stroke)
                                                drawLine(c, Offset(ml, mb), Offset(ml, mb + arm), stroke)
                                                // Bottom-right ( ┌ )
                                                drawLine(c, Offset(mr, mb), Offset(mr + arm, mb), stroke)
                                                drawLine(c, Offset(mr, mb), Offset(mr, mb + arm), stroke)
                                            }
                                        }
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = scaledMinPageHeight),
                                        verticalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        // Top group: top margin/header + top-aligned main page content
                                        Column(modifier = Modifier.fillMaxWidth()) {
                                            Column(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(
                                                        start = marginStart,
                                                        end = marginEnd,
                                                        top = (marginTop * 0.45f).coerceAtLeast(8.dp),
                                                        bottom = (marginTop * 0.55f).coerceAtLeast(8.dp)
                                                    )
                                            ) {
                                                if (pageSpec.headerBlocks.isNotEmpty()) {
                                                    RenderBlocksList(
                                                        blocks = pageSpec.headerBlocks,
                                                        media = document.media,
                                                        scale = a4Scale * 0.9f,
                                                        defaultFontPt = secSettings.defaultFontSizePt,
                                                        defaultFontFamily = secSettings.defaultFontFamily,
                                                        searchQuery = searchQuery,
                                                        paperTheme = paperTheme,
                                                        a4Mode = true,
                                                        pageNumberLabel = pageSpec.formattedPageNumber,
                                                        totalPages = pages.size
                                                    )
                                                }
                                            }

                                            Column(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(start = marginStart, end = marginEnd)
                                            ) {
                                                RenderBlocksList(
                                                    blocks = pageBlocks,
                                                    media = document.media,
                                                    scale = a4Scale,
                                                    defaultFontPt = secSettings.defaultFontSizePt,
                                                    defaultFontFamily = secSettings.defaultFontFamily,
                                                    searchQuery = searchQuery,
                                                    paperTheme = paperTheme,
                                                    a4Mode = true,
                                                    pageNumberLabel = pageSpec.formattedPageNumber,
                                                    totalPages = pages.size
                                                )
                                            }
                                        }

                                        // Bottom margin + optional footer pinned to bottom of sheet
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(
                                                    start = marginStart,
                                                    end = marginEnd,
                                                    top = (marginBottom * 0.45f).coerceAtLeast(8.dp),
                                                    bottom = (marginBottom * 0.55f).coerceAtLeast(8.dp)
                                                )
                                        ) {
                                            if (pageSpec.footerBlocks.isNotEmpty()) {
                                                RenderBlocksList(
                                                    blocks = pageSpec.footerBlocks,
                                                    media = document.media,
                                                    scale = a4Scale * 0.9f,
                                                    defaultFontPt = secSettings.defaultFontSizePt,
                                                    defaultFontFamily = secSettings.defaultFontFamily,
                                                    searchQuery = searchQuery,
                                                    paperTheme = paperTheme,
                                                    a4Mode = true,
                                                    pageNumberLabel = pageSpec.formattedPageNumber,
                                                    totalPages = pages.size
                                                )
                                            }
                                            if (pages.size > 1 && !anyFooterHasPageNumber) {
                                                Text(
                                                    text = "Hal ${pageSpec.formattedPageNumber} / ${pages.size}",
                                                    fontSize = (9f * a4Scale).coerceAtLeast(7f).sp,
                                                    color = paperTheme.defaultInk.copy(alpha = 0.45f),
                                                    textAlign = TextAlign.End,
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
            }
        } else {
            SelectionContainer(modifier = Modifier.weight(1f)) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    itemsIndexed(pages) { pageIdx, pageSlice ->
                        val pageSpec = pageSpecs[pageIdx]
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = paperTheme.paperBg,
                                contentColor = paperTheme.defaultInk
                            ),
                            elevation = CardDefaults.cardElevation(defaultElevation = 3.dp)
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 18.dp, vertical = 20.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                RenderBlocksList(
                                    blocks = pageSlice.blocks,
                                    media = document.media,
                                    scale = textScale,
                                    defaultFontPt = 13.5f,
                                    defaultFontFamily = pageSpec.pageSettings.defaultFontFamily,
                                    searchQuery = searchQuery,
                                    paperTheme = paperTheme,
                                    a4Mode = false,
                                    pageNumberLabel = pageSpec.formattedPageNumber,
                                    totalPages = pages.size
                                )
                                if (pages.size > 1) {
                                    Text(
                                        text = "Halaman ${pageSpec.formattedPageNumber} / ${pages.size}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = paperTheme.defaultInk.copy(alpha = 0.45f),
                                        textAlign = TextAlign.End,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(top = 8.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RenderBlocksList(
    blocks: List<WordBlock>,
    media: Map<String, ByteArray>,
    scale: Float,
    defaultFontPt: Float,
    defaultFontFamily: DocFontFamily,
    searchQuery: String,
    paperTheme: WordPaperTheme,
    a4Mode: Boolean,
    pageNumberLabel: String,
    totalPages: Int
) {
    val adaptDark = paperTheme == WordPaperTheme.DARK
    Column(modifier = Modifier.fillMaxWidth()) {
        blocks.forEach { block ->
            when (block) {
                is WordBlock.Paragraph -> ParagraphView(
                    paragraph = block,
                    textScale = scale,
                    searchQuery = searchQuery,
                    overrideDefaultColor = paperTheme.defaultInk,
                    adaptDarkInk = adaptDark,
                    baseBodySizePt = defaultFontPt,
                    defaultFontFamily = defaultFontFamily,
                    respectWordSpacing = a4Mode,
                    pageNumberLabel = pageNumberLabel,
                    totalPages = totalPages
                )
                is WordBlock.Table -> WordTableView(
                    table = block,
                    textScale = scale,
                    searchQuery = searchQuery,
                    paperTheme = paperTheme,
                    baseBodySizePt = defaultFontPt,
                    defaultFontFamily = defaultFontFamily,
                    a4Mode = a4Mode
                )
                is WordBlock.Image -> WordImageView(
                    imageBlock = block,
                    bytes = media[block.mediaId],
                    scale = scale,
                    a4Mode = a4Mode
                )
                WordBlock.PageBreak -> Unit
            }
        }
    }
}

@Composable
internal fun ParagraphView(
    paragraph: WordBlock.Paragraph,
    textScale: Float,
    searchQuery: String,
    overrideDefaultColor: Color? = null,
    adaptDarkInk: Boolean = false,
    baseBodySizePt: Float = 13.5f,
    defaultFontFamily: DocFontFamily = DocFontFamily.DEFAULT,
    respectWordSpacing: Boolean = false,
    pageNumber: Int = 1,
    totalPages: Int = 1,
    pageNumberLabel: String = pageNumber.toString()
) {
    val baseSize = when {
        paragraph.defaultFontSizePt != null && respectWordSpacing -> paragraph.defaultFontSizePt
        paragraph.hasExplicitFontSize -> baseBodySizePt
        paragraph.headingLevel == 1 -> (baseBodySizePt * 1.55f)
        paragraph.headingLevel == 2 -> (baseBodySizePt * 1.35f)
        paragraph.headingLevel == 3 -> (baseBodySizePt * 1.2f)
        paragraph.headingLevel in 4..6 -> (baseBodySizePt * 1.1f)
        else -> baseBodySizePt
    } * textScale

    val isHeading = paragraph.headingLevel > 0
    val defaultColor = overrideDefaultColor ?: MaterialTheme.colorScheme.onSurface
    val textAlign = when (paragraph.alignment) {
        TextAlignMode.LEFT -> TextAlign.Start
        TextAlignMode.CENTER -> TextAlign.Center
        TextAlignMode.RIGHT -> TextAlign.End
        TextAlignMode.JUSTIFY -> TextAlign.Justify
    }

    val topPad = if (respectWordSpacing) (paragraph.spaceBeforePt * textScale).dp else 0.dp
    val bottomPad = if (respectWordSpacing) (paragraph.spaceAfterPt * textScale).dp else 4.dp
    val rawLeftPt = when {
        paragraph.indentLeftPt > 0f -> paragraph.indentLeftPt
        else -> paragraph.indentLevel * 18f
    }
    val effectiveLeftPt = if (respectWordSpacing && paragraph.hangingIndentPt > 0f) {
        (rawLeftPt - paragraph.hangingIndentPt).coerceAtLeast(0f)
    } else {
        rawLeftPt
    }
    val leftIndentDp = when {
        respectWordSpacing -> (effectiveLeftPt * textScale).dp
        effectiveLeftPt > 0f -> (effectiveLeftPt * 0.6f).coerceAtMost(32f).dp
        else -> 0.dp
    }

    val lineMult = if (respectWordSpacing) paragraph.lineSpacingMultiplier else 1.4f
    val maxRunPt = paragraph.runs.mapNotNull { it.fontSizeSp }.maxOrNull()
    val effectiveLineBase = maxOf(baseSize, (maxRunPt ?: 0f) * textScale)

    // Right-aligned tab stop (e.g., Table of Contents "I.   Deskripsi Topik ......... 5")
    val rightTab = paragraph.tabStops.lastOrNull { it.align == TabAlign.RIGHT }
    val leftTab = paragraph.tabStops.firstOrNull { it.align == TabAlign.LEFT }
    val plain = paragraph.plainText
    if (rightTab != null && plain.contains('\t')) {
        val splitResult = splitRunsAtLastTab(paragraph.runs)
        if (splitResult != null) {
            val (leftRuns, rightRuns) = splitResult
            val leftSplit = if (leftTab != null && leftRuns.any { it.text.contains('\t') }) {
                splitRunsAtFirstTab(leftRuns)
            } else {
                null
            }
            val rightAnnotated = buildRunsAnnotated(
                prefix = null,
                runs = rightRuns,
                isHeading = isHeading,
                textScale = textScale,
                defaultColor = defaultColor,
                searchQuery = searchQuery,
                adaptDarkInk = adaptDarkInk,
                defaultFontFamily = defaultFontFamily,
                pageNumberLabel = pageNumberLabel,
                totalPages = totalPages
            )
            val leaderChar = when (rightTab.leader) {
                TabLeader.DOT -> "."
                TabLeader.HYPHEN -> "-"
                TabLeader.UNDERSCORE -> "_"
                TabLeader.NONE -> " "
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = leftIndentDp, top = topPad, bottom = bottomPad),
                verticalAlignment = Alignment.Bottom
            ) {
                if (leftSplit != null && leftTab != null) {
                    val (markerRuns, titleRuns) = leftSplit
                    val markerWidth = ((leftTab.posPt - rawLeftPt).coerceIn(14f, 48f) * textScale).dp
                    val markerAnnotated = buildRunsAnnotated(
                        prefix = paragraph.listPrefix,
                        runs = markerRuns,
                        isHeading = isHeading,
                        textScale = textScale,
                        defaultColor = defaultColor,
                        searchQuery = searchQuery,
                        adaptDarkInk = adaptDarkInk,
                        defaultFontFamily = defaultFontFamily,
                        pageNumberLabel = pageNumberLabel,
                        totalPages = totalPages
                    )
                    val titleAnnotated = buildRunsAnnotated(
                        prefix = null,
                        runs = titleRuns,
                        isHeading = isHeading,
                        textScale = textScale,
                        defaultColor = defaultColor,
                        searchQuery = searchQuery,
                        adaptDarkInk = adaptDarkInk,
                        defaultFontFamily = defaultFontFamily,
                        pageNumberLabel = pageNumberLabel,
                        totalPages = totalPages
                    )
                    Box(modifier = Modifier.widthIn(min = markerWidth)) {
                        Text(
                            text = markerAnnotated,
                            color = defaultColor,
                            fontSize = baseSize.sp,
                            lineHeight = (effectiveLineBase * lineMult).sp,
                            fontWeight = if (isHeading) FontWeight.Bold else FontWeight.Normal,
                            fontFamily = defaultFontFamily.toComposeFont()
                        )
                    }
                    Text(
                        text = titleAnnotated,
                        color = defaultColor,
                        fontSize = baseSize.sp,
                        lineHeight = (effectiveLineBase * lineMult).sp,
                        fontWeight = if (isHeading) FontWeight.Bold else FontWeight.Normal,
                        fontFamily = defaultFontFamily.toComposeFont()
                    )
                } else {
                    val leftAnnotated = buildRunsAnnotated(
                        prefix = paragraph.listPrefix,
                        runs = leftRuns,
                        isHeading = isHeading,
                        textScale = textScale,
                        defaultColor = defaultColor,
                        searchQuery = searchQuery,
                        adaptDarkInk = adaptDarkInk,
                        defaultFontFamily = defaultFontFamily,
                        pageNumberLabel = pageNumberLabel,
                        totalPages = totalPages
                    )
                    Text(
                        text = leftAnnotated,
                        color = defaultColor,
                        fontSize = baseSize.sp,
                        lineHeight = (effectiveLineBase * lineMult).sp,
                        fontWeight = if (isHeading) FontWeight.Bold else FontWeight.Normal,
                        fontFamily = defaultFontFamily.toComposeFont()
                    )
                }
                if (leaderChar != " ") {
                    Text(
                        text = leaderChar.repeat(180),
                        fontSize = baseSize.sp,
                        lineHeight = (effectiveLineBase * lineMult).sp,
                        fontFamily = defaultFontFamily.toComposeFont(),
                        color = defaultColor.copy(alpha = 0.7f),
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Clip,
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 2.dp)
                    )
                } else {
                    Spacer(modifier = Modifier.weight(1f))
                }
                Text(
                    text = rightAnnotated,
                    color = defaultColor,
                    fontSize = baseSize.sp,
                    lineHeight = (effectiveLineBase * lineMult).sp,
                    fontWeight = if (isHeading) FontWeight.Bold else FontWeight.Normal,
                    fontFamily = defaultFontFamily.toComposeFont()
                )
            }
            return
        }
    }

    // Empty paragraph preserves exact line height in A4 mode
    if (paragraph.runs.isEmpty() && paragraph.listPrefix.isNullOrEmpty()) {
        Box(modifier = Modifier.height((baseSize * paragraph.lineSpacingMultiplier).dp + topPad + bottomPad))
        return
    }

    // Hanging numbered prefix slot (aligns "IV.   ERD", "V.   FLOWCHART", "1.   Pengguna..." cleanly)
    val prefix = paragraph.listPrefix
    if (respectWordSpacing && !prefix.isNullOrEmpty() && paragraph.hangingIndentPt > 0f && paragraph.alignment != TextAlignMode.CENTER) {
        val prefixAnnotated = remember(paragraph, textScale, defaultColor, adaptDarkInk, defaultFontFamily, pageNumberLabel, totalPages) {
            buildRunsAnnotated(
                prefix = prefix.trimEnd(),
                runs = emptyList(),
                isHeading = isHeading,
                textScale = textScale,
                defaultColor = defaultColor,
                searchQuery = "",
                adaptDarkInk = adaptDarkInk,
                defaultFontFamily = runsFontOrDefault(paragraph.runs, defaultFontFamily),
                pageNumberLabel = pageNumberLabel,
                totalPages = totalPages,
                inheritRunStyleFrom = paragraph.runs.firstOrNull()
            )
        }
        val bodyAnnotated = remember(paragraph, searchQuery, textScale, defaultColor, adaptDarkInk, defaultFontFamily, pageNumberLabel, totalPages) {
            buildRunsAnnotated(
                prefix = null,
                runs = paragraph.runs,
                isHeading = isHeading,
                textScale = textScale,
                defaultColor = defaultColor,
                searchQuery = searchQuery,
                adaptDarkInk = adaptDarkInk,
                defaultFontFamily = defaultFontFamily,
                pageNumberLabel = pageNumberLabel,
                totalPages = totalPages
            )
        }
        val slotWidth = ((rawLeftPt - effectiveLeftPt).coerceAtLeast(paragraph.hangingIndentPt).coerceAtLeast(14f) * textScale).dp
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = leftIndentDp, top = topPad, bottom = bottomPad),
            verticalAlignment = Alignment.Top
        ) {
            Box(modifier = Modifier.widthIn(min = slotWidth).padding(end = (3f * textScale).dp)) {
                Text(
                    text = prefixAnnotated,
                    color = defaultColor,
                    fontSize = baseSize.sp,
                    lineHeight = (effectiveLineBase * lineMult).sp,
                    fontWeight = if (isHeading || paragraph.runs.firstOrNull()?.bold == true) FontWeight.Bold else FontWeight.Normal,
                    fontFamily = defaultFontFamily.toComposeFont()
                )
            }
            Text(
                text = bodyAnnotated,
                color = defaultColor,
                fontSize = baseSize.sp,
                lineHeight = (effectiveLineBase * lineMult).sp,
                fontWeight = if (isHeading) FontWeight.Bold else FontWeight.Normal,
                fontFamily = defaultFontFamily.toComposeFont(),
                textAlign = textAlign,
                modifier = Modifier.weight(1f)
            )
        }
        return
    }

    val annotated = remember(paragraph, searchQuery, textScale, defaultColor, adaptDarkInk, defaultFontFamily, pageNumberLabel, totalPages) {
        buildStyledParagraph(paragraph, textScale, defaultColor, searchQuery, adaptDarkInk, defaultFontFamily, pageNumber, totalPages, pageNumberLabel)
    }

    if (annotated.isEmpty()) {
        Box(modifier = Modifier.height((baseSize * paragraph.lineSpacingMultiplier).dp + topPad + bottomPad))
        return
    }

    val textIndent = when {
        !respectWordSpacing || paragraph.alignment == TextAlignMode.CENTER -> null
        paragraph.hangingIndentPt > 0f && paragraph.listPrefix.isNullOrEmpty() ->
            TextIndent(firstLine = 0.sp, restLine = (paragraph.hangingIndentPt * textScale).sp)
        paragraph.firstLineIndentPt > 0f ->
            TextIndent(firstLine = (paragraph.firstLineIndentPt * textScale).sp)
        else -> null
    }

    Text(
        text = annotated,
        color = defaultColor,
        fontSize = baseSize.sp,
        lineHeight = (effectiveLineBase * lineMult).sp,
        fontWeight = if (isHeading) FontWeight.Bold else FontWeight.Normal,
        fontFamily = defaultFontFamily.toComposeFont(),
        textAlign = textAlign,
        style = if (textIndent != null) TextStyle(textIndent = textIndent) else TextStyle.Default,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = leftIndentDp, top = topPad, bottom = bottomPad)
    )
}

private fun runsFontOrDefault(runs: List<TextRun>, fallback: DocFontFamily): DocFontFamily =
    runs.firstOrNull()?.fontFamily?.takeIf { it != DocFontFamily.DEFAULT } ?: fallback

private fun splitRunsAtFirstTab(runs: List<TextRun>): Pair<List<TextRun>, List<TextRun>>? {
    val tabRunIndex = runs.indexOfFirst { it.text.contains('\t') }
    if (tabRunIndex < 0) return null

    val left = ArrayList<TextRun>()
    val right = ArrayList<TextRun>()
    for (i in runs.indices) {
        val run = runs[i]
        when {
            i < tabRunIndex -> left.add(run)
            i > tabRunIndex -> right.add(run)
            else -> {
                val pos = run.text.indexOf('\t')
                val before = run.text.substring(0, pos)
                val after = run.text.substring(pos + 1)
                if (before.isNotEmpty()) left.add(run.copy(text = before))
                if (after.isNotEmpty()) right.add(run.copy(text = after))
            }
        }
    }
    return left to right
}

private fun splitRunsAtLastTab(runs: List<TextRun>): Pair<List<TextRun>, List<TextRun>>? {
    val tabRunIndex = runs.indexOfLast { it.text.contains('\t') }
    if (tabRunIndex < 0) return null

    val left = ArrayList<TextRun>()
    val right = ArrayList<TextRun>()

    for (i in runs.indices) {
        val run = runs[i]
        when {
            i < tabRunIndex -> left.add(run)
            i > tabRunIndex -> right.add(run)
            else -> {
                val pos = run.text.lastIndexOf('\t')
                val before = run.text.substring(0, pos)
                val after = run.text.substring(pos + 1)
                if (before.isNotEmpty()) left.add(run.copy(text = before))
                if (after.isNotEmpty()) right.add(run.copy(text = after))
            }
        }
    }
    return left to right
}

internal fun buildStyledParagraph(
    paragraph: WordBlock.Paragraph,
    textScale: Float,
    defaultColor: Color,
    searchQuery: String,
    adaptDarkInk: Boolean = false,
    defaultFontFamily: DocFontFamily = DocFontFamily.DEFAULT,
    pageNumber: Int = 1,
    totalPages: Int = 1,
    pageNumberLabel: String = pageNumber.toString()
): AnnotatedString = buildRunsAnnotated(
    prefix = paragraph.listPrefix,
    runs = paragraph.runs,
    isHeading = paragraph.headingLevel > 0,
    textScale = textScale,
    defaultColor = defaultColor,
    searchQuery = searchQuery,
    adaptDarkInk = adaptDarkInk,
    defaultFontFamily = defaultFontFamily,
    pageNumberLabel = pageNumberLabel,
    totalPages = totalPages
)

private fun buildRunsAnnotated(
    prefix: String?,
    runs: List<TextRun>,
    isHeading: Boolean,
    textScale: Float,
    defaultColor: Color,
    searchQuery: String,
    adaptDarkInk: Boolean,
    defaultFontFamily: DocFontFamily,
    pageNumberLabel: String,
    totalPages: Int,
    inheritRunStyleFrom: TextRun? = runs.firstOrNull()
): AnnotatedString {
    return buildAnnotatedString {
        if (!prefix.isNullOrEmpty()) {
            val prefixFont = inheritRunStyleFrom?.fontFamily?.takeIf { it != DocFontFamily.DEFAULT } ?: defaultFontFamily
            val prefixColor = parseHexColor(inheritRunStyleFrom?.colorHex)?.let { raw ->
                if (adaptDarkInk && raw.luminance() < 0.15f) defaultColor else raw
            } ?: defaultColor
            val start = length
            append(prefix)
            addStyle(
                SpanStyle(
                    fontWeight = if (isHeading || inheritRunStyleFrom?.bold == true) FontWeight.Bold else FontWeight.Normal,
                    color = prefixColor,
                    fontFamily = prefixFont.toComposeFont(),
                    fontSize = inheritRunStyleFrom?.fontSizeSp?.let { (it * textScale).sp } ?: androidx.compose.ui.unit.TextUnit.Unspecified
                ),
                start = start,
                end = length
            )
        }
        for (run in runs) {
            val resolvedText = run.text
                .replace("{{PAGE_NUMBER}}", pageNumberLabel)
                .replace("{{TOTAL_PAGES}}", totalPages.toString())
                .replace("\t", "    ")
            val start = length
            append(resolvedText)
            val end = length
            val rawColor = parseHexColor(run.colorHex)
            val parsedColor = when {
                rawColor == null -> defaultColor
                adaptDarkInk && rawColor.luminance() < 0.15f -> defaultColor
                else -> rawColor
            }
            val decoration = when {
                run.underline && run.strikethrough -> TextDecoration.combine(
                    listOf(TextDecoration.Underline, TextDecoration.LineThrough)
                )
                run.underline -> TextDecoration.Underline
                run.strikethrough -> TextDecoration.LineThrough
                else -> TextDecoration.None
            }
            val resolvedFont = if (run.fontFamily != DocFontFamily.DEFAULT) run.fontFamily else defaultFontFamily
            addStyle(
                SpanStyle(
                    fontWeight = if (run.bold || isHeading) FontWeight.Bold else FontWeight.Normal,
                    fontStyle = if (run.italic) FontStyle.Italic else FontStyle.Normal,
                    textDecoration = decoration,
                    color = parsedColor,
                    fontFamily = resolvedFont.toComposeFont(),
                    fontSize = run.fontSizeSp?.let { (it * textScale).sp } ?: androidx.compose.ui.unit.TextUnit.Unspecified
                ),
                start = start,
                end = end
            )
        }

        if (searchQuery.isNotBlank()) {
            val full = toString().lowercase()
            val q = searchQuery.lowercase()
            var idx = 0
            while (true) {
                val found = full.indexOf(q, idx)
                if (found < 0) break
                addStyle(
                    SpanStyle(background = Color(0xFFFACC15), color = Color(0xFF0F172A)),
                    start = found,
                    end = found + searchQuery.length
                )
                idx = found + searchQuery.length
            }
        }
    }
}

private fun DocFontFamily.toComposeFont(): FontFamily = when (this) {
    DocFontFamily.SERIF -> FontFamily.Serif
    DocFontFamily.SANS -> FontFamily.SansSerif
    DocFontFamily.MONO -> FontFamily.Monospace
    DocFontFamily.DEFAULT -> FontFamily.Default
}

@Composable
private fun WordTableView(
    table: WordBlock.Table,
    textScale: Float,
    searchQuery: String,
    paperTheme: WordPaperTheme,
    baseBodySizePt: Float,
    defaultFontFamily: DocFontFamily,
    a4Mode: Boolean
) {
    val maxCols = maxOf(
        table.colWeightFractions.size,
        table.cellColSpans.maxOfOrNull { it.sum() } ?: 0,
        table.rows.maxOfOrNull { it.size } ?: 1
    ).coerceAtLeast(1)
    val fitToWidth = a4Mode || maxCols <= 3 || !table.hasBorders
    val adaptDark = paperTheme == WordPaperTheme.DARK
    val cellScale = when {
        a4Mode && maxCols > 16 -> textScale * 0.82f
        a4Mode -> textScale
        else -> textScale * 0.9f
    }
    val cellHorizPad = when {
        !a4Mode -> 6.dp
        maxCols > 14 -> 1.dp
        maxCols > 6 -> 2.5.dp
        else -> 4.dp
    }
    val cellVertPad = if (a4Mode && maxCols > 14) 1.5.dp else 3.dp

    if (fitToWidth) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 3.dp)
                .then(
                    if (table.hasBorders) {
                        Modifier.border(0.75.dp, paperTheme.borderColor, RoundedCornerShape(3.dp))
                    } else {
                        Modifier
                    }
                )
        ) {
            table.rows.forEachIndexed { rowIdx, rowCells ->
                val rowSpans = table.cellColSpans.getOrNull(rowIdx)
                val rowShadings = table.cellShadingHex.getOrNull(rowIdx)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(IntrinsicSize.Min)
                ) {
                    var gridColCursor = 0
                    rowCells.forEachIndexed { colIdx, paragraphs ->
                        val span = rowSpans?.getOrNull(colIdx)?.coerceAtLeast(1) ?: 1
                        var weight = 0f
                        for (g in gridColCursor until (gridColCursor + span)) {
                            weight += table.colWeightFractions.getOrNull(g)?.coerceAtLeast(0.02f)
                                ?: (1f / maxCols)
                        }
                        gridColCursor += span
                        val cellBg = parseHexColor(rowShadings?.getOrNull(colIdx))
                        val cellInk = when {
                            cellBg != null && cellBg.luminance() < 0.42f -> Color.White
                            cellBg != null -> Color(0xFF111827)
                            else -> paperTheme.defaultInk
                        }
                        val cellAdaptDark = if (cellBg != null) false else adaptDark
                        Column(
                            modifier = Modifier
                                .weight(weight.coerceAtLeast(0.02f))
                                .fillMaxHeight()
                                .background(cellBg ?: Color.Transparent)
                                .then(
                                    if (table.hasBorders) Modifier.border(0.5.dp, paperTheme.borderColor)
                                    else Modifier
                                )
                                .padding(horizontal = cellHorizPad, vertical = cellVertPad)
                        ) {
                            paragraphs.forEach { p ->
                                ParagraphView(
                                    paragraph = p,
                                    textScale = cellScale,
                                    searchQuery = searchQuery,
                                    overrideDefaultColor = cellInk,
                                    adaptDarkInk = cellAdaptDark,
                                    baseBodySizePt = baseBodySizePt,
                                    defaultFontFamily = defaultFontFamily,
                                    respectWordSpacing = a4Mode
                                )
                            }
                        }
                    }
                }
            }
        }
    } else {
        val hScroll = rememberScrollState()
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(hScroll)
                .padding(vertical = 4.dp)
        ) {
            Column(
                modifier = Modifier.border(1.dp, paperTheme.borderColor, RoundedCornerShape(6.dp))
            ) {
                table.rows.forEachIndexed { rowIdx, rowCells ->
                    val rowSpans = table.cellColSpans.getOrNull(rowIdx)
                    val rowShadings = table.cellShadingHex.getOrNull(rowIdx)
                    Row(
                        modifier = Modifier.height(IntrinsicSize.Min)
                    ) {
                        rowCells.forEachIndexed { colIdx, paragraphs ->
                            val span = rowSpans?.getOrNull(colIdx)?.coerceAtLeast(1) ?: 1
                            val cellBg = parseHexColor(rowShadings?.getOrNull(colIdx))
                            val cellInk = when {
                                cellBg != null && cellBg.luminance() < 0.42f -> Color.White
                                cellBg != null -> Color(0xFF111827)
                                else -> paperTheme.defaultInk
                            }
                            val cellAdaptDark = if (cellBg != null) false else adaptDark
                            Column(
                                modifier = Modifier
                                    .width(140.dp * span)
                                    .fillMaxHeight()
                                    .background(cellBg ?: Color.Transparent)
                                    .border(0.5.dp, paperTheme.borderColor)
                                    .padding(8.dp)
                            ) {
                                paragraphs.forEach { p ->
                                    ParagraphView(
                                        paragraph = p,
                                        textScale = cellScale,
                                        searchQuery = searchQuery,
                                        overrideDefaultColor = cellInk,
                                        adaptDarkInk = cellAdaptDark,
                                        baseBodySizePt = baseBodySizePt,
                                        defaultFontFamily = defaultFontFamily,
                                        respectWordSpacing = false
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WordImageView(
    imageBlock: WordBlock.Image,
    bytes: ByteArray?,
    scale: Float = 1f,
    a4Mode: Boolean = false
) {
    if (bytes == null) return
    val bitmap = remember(bytes) {
        runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
    } ?: return

    val widthFrac = (imageBlock.widthFraction ?: 0.65f).coerceIn(0.15f, 1f)
    val aspect = imageBlock.aspectRatio?.takeIf { it > 0.1f }
        ?: (bitmap.width.toFloat() / bitmap.height.toFloat().coerceAtLeast(1f))

    val boxAlignment = when (imageBlock.alignment) {
        TextAlignMode.CENTER -> Alignment.Center
        TextAlignMode.RIGHT -> Alignment.CenterEnd
        else -> Alignment.CenterStart
    }
    val topPad = if (a4Mode && imageBlock.spaceBeforePt > 0f) {
        (imageBlock.spaceBeforePt * scale).dp
    } else {
        4.dp
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = topPad, bottom = 4.dp),
        contentAlignment = boxAlignment
    ) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = imageBlock.description.ifBlank { "Gambar dokumen" },
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxWidth(widthFrac)
                .aspectRatio(aspect)
        )
    }
}

internal fun parseHexColor(hex: String?): Color? {
    if (hex.isNullOrBlank()) return null
    val clean = hex.removePrefix("#")
    if (clean.length != 6) return null
    return runCatching {
        Color(("FF$clean").toLong(16))
    }.getOrNull()
}
