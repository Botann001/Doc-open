package com.example.docopen.converter

import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.text.style.UnderlineSpan
import com.example.docopen.model.DocFontFamily
import com.example.docopen.model.ParsedDocument
import com.example.docopen.model.TabLeader
import com.example.docopen.model.TextAlignMode
import com.example.docopen.model.TextRun
import com.example.docopen.model.WordBlock
import java.io.OutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Renders [ParsedDocument.Word] to a multi-page vector/bitmap PDF using Android's [PdfDocument].
 */
object WordToPdfConverter {

    fun convertToPdf(document: ParsedDocument.Word, outputStream: OutputStream) {
        val settings = document.pageSettings
        val pageW = settings.pageWidthPt.roundToInt().coerceIn(360, 1400)
        val pageH = settings.pageHeightPt.roundToInt().coerceIn(480, 2000)
        val mL = settings.marginLeftPt.coerceIn(20f, pageW * 0.35f)
        val mR = settings.marginRightPt.coerceIn(20f, pageW * 0.35f)
        val mT = settings.marginTopPt.coerceIn(24f, pageH * 0.30f)
        val mB = settings.marginBottomPt.coerceIn(24f, pageH * 0.30f)
        val contentW = (pageW - mL - mR).coerceAtLeast(100f)

        val pdf = PdfDocument()
        var pageNum = 1
        var currentPage = pdf.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, pageNum).create())
        currentPage.canvas.drawColor(Color.WHITE)
        var curY = mT

        fun finishCurrentAndDrawChrome() {
            drawHeaderFooter(
                canvas = currentPage.canvas,
                blocks = document.headerBlocks,
                pageW = pageW.toFloat(),
                contentW = contentW,
                mL = mL,
                startY = (mT * 0.35f).coerceAtLeast(12f),
                pageNum = pageNum,
                defaultFont = settings.defaultFontFamily,
                defaultSizePt = settings.defaultFontSizePt
            )
            drawHeaderFooter(
                canvas = currentPage.canvas,
                blocks = document.footerBlocks,
                pageW = pageW.toFloat(),
                contentW = contentW,
                mL = mL,
                startY = pageH - (mB * 0.55f).coerceAtLeast(18f),
                pageNum = pageNum,
                defaultFont = settings.defaultFontFamily,
                defaultSizePt = settings.defaultFontSizePt
            )
            pdf.finishPage(currentPage)
        }

        fun nextPage() {
            finishCurrentAndDrawChrome()
            pageNum++
            currentPage = pdf.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, pageNum).create())
            currentPage.canvas.drawColor(Color.WHITE)
            curY = mT
        }

        try {
            val baseFont = settings.defaultFontFamily
            val baseSize = settings.defaultFontSizePt

            for (block in document.blocks) {
                when (block) {
                    is WordBlock.PageBreak -> {
                        nextPage()
                    }

                    is WordBlock.Paragraph -> {
                        curY += block.spaceBeforePt.coerceAtLeast(0f)
                        val tocSplit = splitTabLeaderParagraph(block)
                        if (tocSplit != null) {
                            val (leftRuns, rightRuns, leader) = tocSplit
                            val rightSpannable = buildSpannable(
                                runs = rightRuns,
                                headingLevel = 0,
                                defaultFont = baseFont,
                                defaultSizePt = baseSize,
                                pageNum = pageNum
                            )
                            val basePaint = createBasePaint(baseFont, baseSize)
                            val rightW = StaticLayout.getDesiredWidth(rightSpannable, basePaint).coerceAtLeast(16f)
                            val leftAvail = (contentW - rightW - 14f).coerceAtLeast(40f)
                            val leftSpannable = buildSpannable(
                                runs = listOfRunsWithPrefix(block.listPrefix, leftRuns),
                                headingLevel = block.headingLevel,
                                defaultFont = baseFont,
                                defaultSizePt = baseSize,
                                pageNum = pageNum
                            )
                            val leftLayout = buildStaticLayout(
                                text = leftSpannable,
                                paint = basePaint,
                                widthPx = leftAvail.roundToInt(),
                                align = TextAlignMode.LEFT,
                                lineMult = block.lineSpacingMultiplier
                            )
                            val rightLayout = buildStaticLayout(
                                text = rightSpannable,
                                paint = basePaint,
                                widthPx = rightW.roundToInt().coerceAtLeast(1),
                                align = TextAlignMode.RIGHT,
                                lineMult = block.lineSpacingMultiplier
                            )
                            val blockH = leftLayout.height.toFloat()
                            if (curY + blockH > pageH - mB && curY > mT + 8f) {
                                nextPage()
                            }
                            val canvas = currentPage.canvas
                            canvas.save()
                            canvas.translate(mL, curY)
                            leftLayout.draw(canvas)
                            canvas.restore()

                            val lastLine = (leftLayout.lineCount - 1).coerceAtLeast(0)
                            val rightX = pageW - mR - rightW
                            val rightY = curY + leftLayout.getLineTop(lastLine)
                            canvas.save()
                            canvas.translate(rightX, rightY)
                            rightLayout.draw(canvas)
                            canvas.restore()

                            if (leader != TabLeader.NONE) {
                                val lineRightEnd = mL + leftLayout.getLineRight(lastLine) + 4f
                                val dotEnd = rightX - 4f
                                if (dotEnd > lineRightEnd + 4f) {
                                    val dotY = curY + leftLayout.getLineBaseline(lastLine)
                                    val dashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                        color = Color.parseColor("#64748B")
                                        strokeWidth = 0.8f
                                        if (leader == TabLeader.DOT) {
                                            pathEffect = DashPathEffect(floatArrayOf(1.2f, 2.8f), 0f)
                                        } else if (leader == TabLeader.HYPHEN) {
                                            pathEffect = DashPathEffect(floatArrayOf(4f, 3f), 0f)
                                        }
                                    }
                                    canvas.drawLine(lineRightEnd, dotY, dotEnd, dotY, dashPaint)
                                }
                            }
                            curY += blockH + block.spaceAfterPt.coerceAtLeast(0f)
                        } else {
                            val basePaint = createBasePaint(baseFont, baseSize)
                            val hasPrefix = !block.listPrefix.isNullOrEmpty()
                            var prefixLayout: StaticLayout? = null
                            var prefixX = mL
                            var textStartX = mL + block.indentLeftPt.coerceIn(0f, contentW * 0.45f)

                            if (hasPrefix) {
                                val prefixText = block.listPrefix!!
                                val firstStyle = block.runs.firstOrNull()
                                val prefixSpannable = buildSpannable(
                                    runs = listOf((firstStyle ?: TextRun(prefixText)).copy(text = prefixText)),
                                    headingLevel = block.headingLevel,
                                    defaultFont = baseFont,
                                    defaultSizePt = baseSize,
                                    pageNum = pageNum
                                )
                                val desiredPrefixW = StaticLayout.getDesiredWidth(prefixSpannable, basePaint).coerceAtLeast(14f)
                                val minHanging = block.hangingIndentPt.coerceAtLeast(desiredPrefixW + 4f)
                                prefixX = mL + (block.indentLeftPt - minHanging).coerceAtLeast(0f)
                                textStartX = max(textStartX, prefixX + desiredPrefixW + 4f).coerceAtMost(mL + contentW * 0.5f)
                                prefixLayout = buildStaticLayout(
                                    text = prefixSpannable,
                                    paint = basePaint,
                                    widthPx = (textStartX - prefixX + 16f).roundToInt(),
                                    align = TextAlignMode.LEFT,
                                    lineMult = block.lineSpacingMultiplier
                                )
                            }

                            val availW = (pageW - mR - textStartX).coerceAtLeast(60f)
                            val bodySpannable = buildSpannable(
                                runs = block.runs,
                                headingLevel = block.headingLevel,
                                defaultFont = baseFont,
                                defaultSizePt = baseSize,
                                pageNum = pageNum
                            )
                            val layout = buildStaticLayout(
                                text = bodySpannable,
                                paint = basePaint,
                                widthPx = availW.roundToInt(),
                                align = block.alignment,
                                lineMult = block.lineSpacingMultiplier
                            )
                            val blockH = layout.height.toFloat()
                            if (curY + blockH > pageH - mB && curY > mT + 8f) {
                                nextPage()
                            }
                            val canvas = currentPage.canvas
                            if (prefixLayout != null) {
                                canvas.save()
                                canvas.translate(prefixX, curY)
                                prefixLayout.draw(canvas)
                                canvas.restore()
                            }
                            canvas.save()
                            canvas.translate(textStartX, curY)
                            layout.draw(canvas)
                            canvas.restore()
                            curY += blockH + block.spaceAfterPt.coerceAtLeast(2f)
                        }
                    }

                    is WordBlock.Image -> {
                        val bytes = document.media[block.mediaId] ?: continue
                        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: continue
                        try {
                            val aspect = block.aspectRatio?.takeIf { it > 0.05f }
                                ?: (bmp.width.toFloat() / bmp.height.toFloat().coerceAtLeast(1f))
                            val targetW = ((block.widthFraction ?: 0.7f).coerceIn(0.15f, 1f) * contentW)
                            var targetH = targetW / aspect
                            val maxAvailH = (pageH - mT - mB - 12f).coerceAtLeast(80f)
                            val finalW: Float
                            if (targetH > maxAvailH) {
                                targetH = maxAvailH
                                finalW = targetH * aspect
                            } else {
                                finalW = targetW
                            }

                            if (curY + targetH > pageH - mB && curY > mT + 8f) {
                                nextPage()
                            }
                            val imgX = when (block.alignment) {
                                TextAlignMode.CENTER -> mL + (contentW - finalW) / 2f
                                TextAlignMode.RIGHT -> pageW - mR - finalW
                                else -> mL
                            }
                            currentPage.canvas.drawBitmap(
                                bmp,
                                null,
                                RectF(imgX, curY, imgX + finalW, curY + targetH),
                                null
                            )
                            curY += targetH + 8f
                        } finally {
                            bmp.recycle()
                        }
                    }

                    is WordBlock.Table -> {
                        val maxCols = block.rows.maxOfOrNull { it.size }?.coerceAtLeast(1) ?: 1
                        val weights = if (block.colWeightFractions.size == maxCols && block.colWeightFractions.sum() > 0f) {
                            val sum = block.colWeightFractions.sum()
                            block.colWeightFractions.map { it / sum }
                        } else {
                            List(maxCols) { 1f / maxCols }
                        }
                        val colWidths = weights.map { it * contentW }
                        val cellPad = 5f
                        val borderPaint = Paint().apply {
                            color = Color.parseColor("#CBD5E1")
                            style = Paint.Style.STROKE
                            strokeWidth = 0.75f
                        }
                        val headerBgPaint = Paint().apply {
                            color = Color.parseColor("#EFF6FF")
                            style = Paint.Style.FILL
                        }
                        val basePaint = createBasePaint(baseFont, (baseSize - 0.5f).coerceAtLeast(8f))

                        curY += 4f
                        block.rows.forEachIndexed { rIdx, rowCells ->
                            val cellLayouts = ArrayList<List<StaticLayout>>(maxCols)
                            var rowH = 18f
                            for (cIdx in 0 until maxCols) {
                                val cellW = (colWidths[cIdx] - cellPad * 2f).coerceAtLeast(24f)
                                val paras = rowCells.getOrNull(cIdx).orEmpty()
                                val layouts = paras.map { p ->
                                    val sp = buildSpannable(
                                        runs = listOfRunsWithPrefix(p.listPrefix, p.runs),
                                        headingLevel = p.headingLevel,
                                        defaultFont = baseFont,
                                        defaultSizePt = (baseSize - 0.5f).coerceAtLeast(8f),
                                        pageNum = pageNum
                                    )
                                    buildStaticLayout(sp, basePaint, cellW.roundToInt(), p.alignment, p.lineSpacingMultiplier)
                                }
                                val totalCellH = layouts.sumOf { it.height } + cellPad * 2f
                                rowH = max(rowH, totalCellH)
                                cellLayouts.add(layouts)
                            }

                            if (curY + rowH > pageH - mB && curY > mT + 8f) {
                                nextPage()
                            }

                            val canvas = currentPage.canvas
                            var cellX = mL
                            for (cIdx in 0 until maxCols) {
                                val cW = colWidths[cIdx]
                                val rect = RectF(cellX, curY, cellX + cW, curY + rowH)
                                if (block.hasBorders && rIdx == 0) {
                                    canvas.drawRect(rect, headerBgPaint)
                                }
                                if (block.hasBorders) {
                                    canvas.drawRect(rect, borderPaint)
                                }
                                var textY = curY + cellPad
                                for (layout in cellLayouts[cIdx]) {
                                    canvas.save()
                                    canvas.translate(cellX + cellPad, textY)
                                    layout.draw(canvas)
                                    canvas.restore()
                                    textY += layout.height
                                }
                                cellX += cW
                            }
                            curY += rowH
                        }
                        curY += 6f
                    }
                }
            }

            finishCurrentAndDrawChrome()
            pdf.writeTo(outputStream)
        } finally {
            pdf.close()
        }
    }

    private fun drawHeaderFooter(
        canvas: Canvas,
        blocks: List<WordBlock>,
        pageW: Float,
        contentW: Float,
        mL: Float,
        startY: Float,
        pageNum: Int,
        defaultFont: DocFontFamily,
        defaultSizePt: Float
    ) {
        if (blocks.isEmpty()) return
        val paint = createBasePaint(defaultFont, (defaultSizePt - 1f).coerceAtLeast(8f))
        var y = startY
        for (b in blocks) {
            if (b is WordBlock.Paragraph) {
                val sp = buildSpannable(
                    runs = b.runs,
                    headingLevel = b.headingLevel,
                    defaultFont = defaultFont,
                    defaultSizePt = (defaultSizePt - 1f).coerceAtLeast(8f),
                    pageNum = pageNum,
                    defaultColor = Color.parseColor("#64748B")
                )
                val layout = buildStaticLayout(sp, paint, contentW.roundToInt(), b.alignment, 1.1f)
                canvas.save()
                canvas.translate(mL, y)
                layout.draw(canvas)
                canvas.restore()
                y += layout.height
            }
        }
    }

    private fun createBasePaint(fontFamily: DocFontFamily, sizePt: Float): TextPaint {
        val tf = when (fontFamily) {
            DocFontFamily.SERIF -> Typeface.SERIF
            DocFontFamily.MONO -> Typeface.MONOSPACE
            DocFontFamily.SANS, DocFontFamily.DEFAULT -> Typeface.SANS_SERIF
        }
        return TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#111827")
            textSize = sizePt
            typeface = tf
        }
    }

    private fun buildSpannable(
        runs: List<TextRun>,
        headingLevel: Int,
        defaultFont: DocFontFamily,
        defaultSizePt: Float,
        pageNum: Int,
        defaultColor: Int = Color.parseColor("#111827")
    ): SpannableStringBuilder {
        val sb = SpannableStringBuilder()
        val headingSizeBoost = when (headingLevel) {
            1 -> (defaultSizePt * 1.45f).coerceAtLeast(16f)
            2 -> (defaultSizePt * 1.25f).coerceAtLeast(14f)
            3 -> (defaultSizePt * 1.10f).coerceAtLeast(12f)
            else -> defaultSizePt
        }
        for (run in runs) {
            val txt = run.text
                .replace("{{PAGE_NUMBER}}", pageNum.toString())
                .replace("{{TOTAL_PAGES}}", pageNum.toString())
                .replace("\t", "    ")
            val start = sb.length
            sb.append(txt)
            val end = sb.length
            if (end == start) continue

            val sizePt = (run.fontSizeSp ?: headingSizeBoost).roundToInt().coerceIn(6, 72)
            sb.setSpan(AbsoluteSizeSpan(sizePt, false), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)

            val isBold = run.bold || headingLevel > 0
            val style = when {
                isBold && run.italic -> Typeface.BOLD_ITALIC
                isBold -> Typeface.BOLD
                run.italic -> Typeface.ITALIC
                else -> Typeface.NORMAL
            }
            if (style != Typeface.NORMAL) {
                sb.setSpan(StyleSpan(style), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (run.underline) {
                sb.setSpan(UnderlineSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (run.strikethrough) {
                sb.setSpan(StrikethroughSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            val parsedColor = parseAndroidColor(run.colorHex) ?: defaultColor
            sb.setSpan(ForegroundColorSpan(parsedColor), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)

            val family = if (run.fontFamily != DocFontFamily.DEFAULT) run.fontFamily else defaultFont
            val tfName = when (family) {
                DocFontFamily.SERIF -> "serif"
                DocFontFamily.MONO -> "monospace"
                DocFontFamily.SANS, DocFontFamily.DEFAULT -> "sans-serif"
            }
            sb.setSpan(TypefaceSpan(tfName), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return sb
    }

    private fun buildStaticLayout(
        text: CharSequence,
        paint: TextPaint,
        widthPx: Int,
        align: TextAlignMode,
        lineMult: Float
    ): StaticLayout {
        val layoutAlign = when (align) {
            TextAlignMode.CENTER -> Layout.Alignment.ALIGN_CENTER
            TextAlignMode.RIGHT -> Layout.Alignment.ALIGN_OPPOSITE
            else -> Layout.Alignment.ALIGN_NORMAL
        }
        val builder = StaticLayout.Builder.obtain(text, 0, text.length, paint, widthPx.coerceAtLeast(1))
            .setAlignment(layoutAlign)
            .setLineSpacing(0f, lineMult.coerceIn(0.9f, 2.2f))
            .setIncludePad(false)
        if (align == TextAlignMode.JUSTIFY) {
            builder.setJustificationMode(Layout.JUSTIFICATION_MODE_INTER_WORD)
        }
        return builder.build()
    }

    private fun listOfRunsWithPrefix(prefix: String?, runs: List<TextRun>): List<TextRun> {
        if (prefix.isNullOrEmpty()) return runs
        val first = runs.firstOrNull()
        return listOf((first ?: TextRun(prefix)).copy(text = prefix)) + runs
    }

    private fun splitTabLeaderParagraph(
        p: WordBlock.Paragraph
    ): Triple<List<TextRun>, List<TextRun>, TabLeader>? {
        val tabStop = p.tabStops.lastOrNull() ?: return null
        if (!p.plainText.contains('\t')) return null
        val tabIdx = p.runs.indexOfLast { it.text.contains('\t') }
        if (tabIdx < 0) return null
        val left = ArrayList<TextRun>()
        val right = ArrayList<TextRun>()
        p.runs.forEachIndexed { idx, run ->
            when {
                idx < tabIdx -> left.add(run)
                idx > tabIdx -> right.add(run)
                else -> {
                    val pos = run.text.lastIndexOf('\t')
                    val before = run.text.substring(0, pos)
                    val after = run.text.substring(pos + 1)
                    if (before.isNotEmpty()) left.add(run.copy(text = before))
                    if (after.isNotEmpty()) right.add(run.copy(text = after))
                }
            }
        }
        return if (right.isEmpty()) null else Triple(left, right, tabStop.leader)
    }

    private fun parseAndroidColor(hex: String?): Int? {
        val clean = hex?.removePrefix("#")?.takeIf { it.length == 6 } ?: return null
        return runCatching { Color.parseColor("#$clean") }.getOrNull()
    }
}
