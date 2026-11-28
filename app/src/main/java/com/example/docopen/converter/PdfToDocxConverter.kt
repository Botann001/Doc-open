package com.example.docopen.converter

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.example.docopen.model.DocFontFamily
import com.example.docopen.model.DocumentType
import com.example.docopen.model.ParsedDocument
import com.example.docopen.model.TextAlignMode
import com.example.docopen.model.TextRun
import com.example.docopen.model.WordBlock
import com.example.docopen.model.WordPageSettings
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import kotlin.math.abs

/**
 * Converts a PDF file into an editable [ParsedDocument.Word] and OOXML `.docx`.
 */
object PdfToDocxConverter {

    @Volatile
    private var pdfBoxInitialized = false

    internal data class ExtractedLine(
        val runs: List<TextRun>,
        val minX: Float,
        val maxX: Float,
        val baselineY: Float,
        val fontSizePt: Float,
        val plainText: String
    )

    private class LineCapturingStripper : PDFTextStripper() {
        val lines = ArrayList<ExtractedLine>()

        init {
            sortByPosition = true
        }

        override fun writeString(text: String, textPositions: MutableList<TextPosition>) {
            if (textPositions.isEmpty()) return
            val mergedRuns = ArrayList<TextRun>()
            var curText = StringBuilder()
            var curBold = false
            var curItalic = false
            var curSize = 11f
            var curFamily = DocFontFamily.DEFAULT
            var hasState = false

            var minX = Float.MAX_VALUE
            var maxX = Float.MIN_VALUE
            var baselineY = 0f

            for (pos in textPositions) {
                val u = pos.unicode ?: continue
                if (u.isEmpty()) continue
                val fontName = pos.font?.name?.lowercase() ?: ""
                val isBold = fontName.contains("bold") || fontName.contains("black") ||
                    fontName.contains("heavy") || fontName.contains("semibold") || fontName.contains("demi")
                val isItalic = fontName.contains("italic") || fontName.contains("oblique")
                val family = when {
                    fontName.contains("times") || fontName.contains("georgia") ||
                        fontName.contains("cambria") || fontName.contains("serif") -> DocFontFamily.SERIF
                    fontName.contains("courier") || fontName.contains("consolas") ||
                        fontName.contains("mono") -> DocFontFamily.MONO
                    else -> DocFontFamily.SANS
                }
                val sizePt = pos.fontSizeInPt.takeIf { it in 5f..72f }
                    ?: pos.yScale.takeIf { it in 5f..72f }
                    ?: 11f

                val x0 = pos.xDirAdj
                val x1 = x0 + pos.widthDirAdj
                if (x0 < minX) minX = x0
                if (x1 > maxX) maxX = x1
                baselineY = pos.yDirAdj

                if (!hasState) {
                    curBold = isBold
                    curItalic = isItalic
                    curSize = sizePt
                    curFamily = family
                    hasState = true
                    curText.append(u)
                } else if (curBold == isBold && curItalic == isItalic &&
                    abs(curSize - sizePt) < 0.8f && curFamily == family
                ) {
                    curText.append(u)
                } else {
                    val str = curText.toString()
                    if (str.isNotEmpty()) {
                        mergedRuns.add(
                            TextRun(
                                text = str,
                                bold = curBold,
                                italic = curItalic,
                                fontSizeSp = curSize,
                                fontFamily = curFamily
                            )
                        )
                    }
                    curText = StringBuilder(u)
                    curBold = isBold
                    curItalic = isItalic
                    curSize = sizePt
                    curFamily = family
                }
            }
            val tail = curText.toString()
            if (tail.isNotEmpty()) {
                mergedRuns.add(
                    TextRun(
                        text = tail,
                        bold = curBold,
                        italic = curItalic,
                        fontSizeSp = curSize,
                        fontFamily = curFamily
                    )
                )
            }

            val plain = mergedRuns.joinToString("") { it.text }.trim()
            if (plain.isNotEmpty() && minX < Float.MAX_VALUE) {
                val avgSize = mergedRuns.mapNotNull { it.fontSizeSp }.average().toFloat().takeIf { it > 0f } ?: 11f
                lines.add(
                    ExtractedLine(
                        runs = mergedRuns,
                        minX = minX,
                        maxX = maxX,
                        baselineY = baselineY,
                        fontSizePt = avgSize,
                        plainText = plain
                    )
                )
            }
        }
    }

    fun ensureInitialized(context: Context?) {
        if (!pdfBoxInitialized && context != null) {
            synchronized(this) {
                if (!pdfBoxInitialized) {
                    runCatching { PDFBoxResourceLoader.init(context.applicationContext) }
                    pdfBoxInitialized = true
                }
            }
        }
    }

    fun convertToWordDocument(
        context: Context?,
        pdfFile: File,
        outputFileName: String
    ): ParsedDocument.Word {
        ensureInitialized(context)
        val blocks = ArrayList<WordBlock>()
        val media = LinkedHashMap<String, ByteArray>()
        var pageWidthPt = 595f
        var pageHeightPt = 842f
        val allBodySizes = ArrayList<Float>()

        PDDocument.load(pdfFile).use { pdDoc ->
            val pageCount = pdDoc.numberOfPages
            if (pageCount <= 0) {
                throw IllegalArgumentException("File PDF tidak memiliki halaman")
            }

            val firstBox = pdDoc.getPage(0).mediaBox
            if (firstBox != null) {
                pageWidthPt = firstBox.width.coerceIn(300f, 1400f)
                pageHeightPt = firstBox.height.coerceIn(400f, 2000f)
            }

            // First pass: capture lines and images per page
            val pageLines = ArrayList<List<ExtractedLine>>(pageCount)
            val pageImages = ArrayList<List<Pair<String, Float>>>(pageCount) // (mediaId, widthFraction)

            for (pIdx in 0 until pageCount) {
                val stripper = LineCapturingStripper().apply {
                    startPage = pIdx + 1
                    endPage = pIdx + 1
                }
                stripper.getText(pdDoc)
                val lines = stripper.lines.sortedWith(compareBy({ it.baselineY }, { it.minX }))
                lines.forEach { allBodySizes.add(it.fontSizePt) }
                pageLines.add(lines)

                val page = pdDoc.getPage(pIdx)
                val extractedImgs = extractPageImages(page, pIdx, media)
                pageImages.add(extractedImgs)
            }

            val medianFontSize = computeMedianFontSize(allBodySizes)

            var renderer: PdfRenderer? = null
            var pfd: ParcelFileDescriptor? = null
            try {
                for (pIdx in 0 until pageCount) {
                    if (pIdx > 0) {
                        blocks.add(WordBlock.PageBreak)
                    }
                    val page = pdDoc.getPage(pIdx)
                    val box = page.mediaBox
                    val curPageW = box?.width ?: pageWidthPt
                    val lines = pageLines[pIdx]
                    val imgs = pageImages[pIdx]

                    if (lines.isNotEmpty()) {
                        blocks.addAll(buildParagraphBlocks(lines, curPageW, medianFontSize))
                    }
                    for ((mediaId, widthFrac) in imgs) {
                        blocks.add(
                            WordBlock.Image(
                                mediaId = mediaId,
                                description = "Gambar Halaman ${pIdx + 1}",
                                widthFraction = widthFrac,
                                alignment = TextAlignMode.CENTER
                            )
                        )
                    }

                    // Scanned / image-only fallback: render page bitmap into DOCX when no text & no embedded images were extracted
                    if (lines.isEmpty() && imgs.isEmpty() && context != null) {
                        if (renderer == null) {
                            runCatching {
                                pfd = ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY)
                                renderer = pfd?.let { PdfRenderer(it) }
                            }
                        }
                        val renderedBytes = renderer?.let { renderPagePng(it, pIdx) }
                        if (renderedBytes != null) {
                            val mediaId = "pdf_scan_p${pIdx + 1}"
                            media[mediaId] = renderedBytes
                            blocks.add(
                                WordBlock.Image(
                                    mediaId = mediaId,
                                    description = "Halaman ${pIdx + 1}",
                                    widthFraction = 0.98f,
                                    alignment = TextAlignMode.CENTER
                                )
                            )
                        }
                    }
                }
            } finally {
                runCatching { renderer?.close() }
                runCatching { pfd?.close() }
            }
        }

        if (blocks.isEmpty()) {
            blocks.add(
                WordBlock.Paragraph(
                    runs = listOf(TextRun("(PDF tidak berisi teks yang dapat diekstrak)"))
                )
            )
        }

        val settings = WordPageSettings(
            pageWidthPt = pageWidthPt,
            pageHeightPt = pageHeightPt,
            marginTopPt = 54f,
            marginBottomPt = 54f,
            marginLeftPt = 54f,
            marginRightPt = 54f,
            defaultFontFamily = DocFontFamily.SANS,
            defaultFontSizePt = 11f
        )

        val rawDoc = ParsedDocument.Word(
            fileName = outputFileName,
            documentType = DocumentType.DOCX,
            fileSizeBytes = 0L,
            blocks = blocks,
            media = media,
            pageSettings = settings
        )
        val docxBytes = DocxWriter.writeToBytes(rawDoc)
        return rawDoc.copy(fileSizeBytes = docxBytes.size.toLong())
    }

    fun convertToDocx(context: Context?, pdfFile: File, outputStream: OutputStream): ParsedDocument.Word {
        val doc = convertToWordDocument(context, pdfFile, pdfFile.nameWithoutExtension + ".docx")
        val bytes = DocxWriter.writeToBytes(doc)
        outputStream.write(bytes)
        return doc.copy(fileSizeBytes = bytes.size.toLong())
    }

    private fun extractPageImages(
        page: PDPage,
        pageIndex: Int,
        outMedia: MutableMap<String, ByteArray>
    ): List<Pair<String, Float>> {
        val result = ArrayList<Pair<String, Float>>()
        val resources = page.resources ?: return result
        val names = runCatching { resources.xObjectNames }.getOrNull() ?: return result
        var imgCounter = 0
        for (name in names) {
            val xObj = runCatching { resources.getXObject(name) }.getOrNull()
            if (xObj is PDImageXObject) {
                val pngBytes = runCatching {
                    val bmp = xObj.image ?: return@runCatching null
                    val baos = ByteArrayOutputStream()
                    bmp.compress(Bitmap.CompressFormat.PNG, 92, baos)
                    bmp.recycle()
                    baos.toByteArray().takeIf { it.isNotEmpty() }
                }.getOrNull()
                if (pngBytes != null) {
                    imgCounter++
                    val id = "pdf_p${pageIndex + 1}_img$imgCounter"
                    outMedia[id] = pngBytes
                    result.add(id to 0.78f)
                }
            }
        }
        return result
    }

    private fun renderPagePng(renderer: PdfRenderer, pageIndex: Int): ByteArray? = runCatching {
        renderer.openPage(pageIndex).use { page ->
            val targetW = 1100
            val targetH = ((targetW.toFloat() / page.width.coerceAtLeast(1)) * page.height).toInt().coerceAtLeast(1)
            val bmp = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(AndroidColor.WHITE)
            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            val baos = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.PNG, 90, baos)
            bmp.recycle()
            baos.toByteArray().takeIf { it.isNotEmpty() }
        }
    }.getOrNull()

    internal fun buildWordFromExtractedPages(
        outputFileName: String,
        pagesLines: List<List<ExtractedLine>>,
        pageWidthPt: Float = 595f,
        pageHeightPt: Float = 842f
    ): ParsedDocument.Word {
        val allSizes = pagesLines.flatten().map { it.fontSizePt }
        val medianSize = computeMedianFontSize(allSizes)
        val blocks = ArrayList<WordBlock>()
        pagesLines.forEachIndexed { idx, lines ->
            if (idx > 0) blocks.add(WordBlock.PageBreak)
            if (lines.isNotEmpty()) {
                blocks.addAll(buildParagraphBlocks(lines, pageWidthPt, medianSize))
            }
        }
        val settings = WordPageSettings(
            pageWidthPt = pageWidthPt,
            pageHeightPt = pageHeightPt,
            marginTopPt = 54f,
            marginBottomPt = 54f,
            marginLeftPt = 54f,
            marginRightPt = 54f,
            defaultFontFamily = DocFontFamily.SANS,
            defaultFontSizePt = 11f
        )
        val doc = ParsedDocument.Word(
            fileName = outputFileName,
            documentType = DocumentType.DOCX,
            fileSizeBytes = 0L,
            blocks = blocks,
            pageSettings = settings
        )
        val bytes = DocxWriter.writeToBytes(doc)
        return doc.copy(fileSizeBytes = bytes.size.toLong())
    }

    private fun computeMedianFontSize(sizes: List<Float>): Float {
        if (sizes.isEmpty()) return 11f
        val sorted = sizes.sorted()
        return sorted[sorted.size / 2].coerceIn(8.5f, 15f)
    }

    private fun buildParagraphBlocks(
        lines: List<ExtractedLine>,
        pageWidthPt: Float,
        bodyFontSize: Float
    ): List<WordBlock.Paragraph> {
        val blocks = ArrayList<WordBlock.Paragraph>()
        val bulletRegex = Regex("^([•●▪◦\\-*]|\\d+[.)]|[A-Za-z][.)])\\s+(.+)$")

        var accLines = ArrayList<ExtractedLine>()
        fun flushAcc() {
            if (accLines.isEmpty()) return
            val first = accLines.first()
            val fullText = accLines.joinToString(" ") { it.plainText }
            val avgSize = accLines.map { it.fontSizePt }.average().toFloat()
            val allBold = accLines.all { l -> l.runs.all { it.bold } }
            val align = detectLineAlignment(first, pageWidthPt)

            val headingLevel = when {
                avgSize >= bodyFontSize * 1.42f && fullText.length <= 140 -> 1
                (avgSize >= bodyFontSize * 1.18f || (allBold && fullText.length <= 80 && accLines.size <= 2)) -> 2
                else -> 0
            }

            val combinedRuns = ArrayList<TextRun>()
            var listPrefix: String? = null

            val firstTrimmed = first.plainText
            val bulletMatch = if (headingLevel == 0) bulletRegex.find(firstTrimmed) else null
            if (bulletMatch != null) {
                val rawMarker = bulletMatch.groupValues[1]
                listPrefix = if (rawMarker in listOf("•", "●", "▪", "◦", "-", "*")) "• " else "$rawMarker "
            }

            accLines.forEachIndexed { idx, line ->
                val lineRuns = if (idx == 0 && listPrefix != null) {
                    stripLeadingPrefixFromRuns(line.runs, bulletMatch!!.groupValues[1].length)
                } else {
                    line.runs
                }
                if (idx > 0 && combinedRuns.isNotEmpty()) {
                    combinedRuns.add(TextRun(" ", fontSizeSp = avgSize))
                }
                combinedRuns.addAll(lineRuns)
            }

            if (combinedRuns.isNotEmpty()) {
                blocks.add(
                    WordBlock.Paragraph(
                        runs = combinedRuns,
                        headingLevel = headingLevel,
                        alignment = align,
                        listPrefix = listPrefix,
                        indentLeftPt = if (listPrefix != null) 24f else 0f,
                        hangingIndentPt = if (listPrefix != null) 14f else 0f,
                        spaceBeforePt = if (headingLevel > 0) 6f else 0f,
                        spaceAfterPt = if (headingLevel > 0) 4f else 5f
                    )
                )
            }
            accLines = ArrayList()
        }

        for (line in lines) {
            if (accLines.isEmpty()) {
                accLines.add(line)
                continue
            }
            val prev = accLines.last()
            val dy = line.baselineY - prev.baselineY
            val isHeadingLine = line.fontSizePt >= bodyFontSize * 1.18f || prev.fontSizePt >= bodyFontSize * 1.18f
            val startsWithList = bulletRegex.containsMatchIn(line.plainText)
            val alignChanged = detectLineAlignment(line, pageWidthPt) != detectLineAlignment(prev, pageWidthPt)
            val gapTooLarge = dy < -4f || dy > prev.fontSizePt * 1.75f

            if (isHeadingLine || startsWithList || alignChanged || gapTooLarge) {
                flushAcc()
            }
            accLines.add(line)
        }
        flushAcc()
        return blocks
    }

    private fun detectLineAlignment(line: ExtractedLine, pageWidthPt: Float): TextAlignMode {
        val lineW = (line.maxX - line.minX).coerceAtLeast(1f)
        val center = (line.minX + line.maxX) / 2f
        return when {
            lineW < pageWidthPt * 0.70f && abs(center - pageWidthPt / 2f) < 16f -> TextAlignMode.CENTER
            lineW < pageWidthPt * 0.45f && line.minX > pageWidthPt * 0.58f -> TextAlignMode.RIGHT
            else -> TextAlignMode.LEFT
        }
    }

    private fun stripLeadingPrefixFromRuns(runs: List<TextRun>, markerLen: Int): List<TextRun> {
        val out = ArrayList<TextRun>()
        var toSkip = markerLen
        var skippingWhitespace = false
        for (run in runs) {
            var s = run.text
            if (toSkip > 0) {
                val trimmedStart = s.dropWhile { it.isWhitespace() }
                if (trimmedStart.length >= toSkip) {
                    s = trimmedStart.substring(toSkip)
                    toSkip = 0
                    skippingWhitespace = true
                } else {
                    toSkip -= trimmedStart.length
                    s = ""
                }
            }
            if (skippingWhitespace && s.isNotEmpty()) {
                s = s.dropWhile { it.isWhitespace() }
                if (s.isNotEmpty()) skippingWhitespace = false
            }
            if (s.isNotEmpty()) {
                out.add(run.copy(text = s))
            }
        }
        return out
    }
}
