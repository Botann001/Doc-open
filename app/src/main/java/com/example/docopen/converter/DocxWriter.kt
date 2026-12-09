package com.example.docopen.converter

import android.graphics.BitmapFactory
import com.example.docopen.model.DocFontFamily
import com.example.docopen.model.ParsedDocument
import com.example.docopen.model.TabAlign
import com.example.docopen.model.TabLeader
import com.example.docopen.model.TextAlignMode
import com.example.docopen.model.TextRun
import com.example.docopen.model.WordBlock
import com.example.docopen.model.WordPageSettings
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Pure Kotlin OOXML (.docx) generator from [ParsedDocument.Word].
 */
object DocxWriter {

    private const val TWIPS_PER_PT = 20f
    private const val EMU_PER_PT = 12_700f

    fun writeToBytes(document: ParsedDocument.Word): ByteArray {
        val out = ByteArrayOutputStream()
        writeToStream(document, out)
        return out.toByteArray()
    }

    fun writeToStream(document: ParsedDocument.Word, outputStream: OutputStream) {
        val settings = document.pageSettings
        val usedMediaEntries = LinkedHashMap<String, MediaSpec>()
        val rels = ArrayList<RelEntry>()
        var nextRId = 1

        fun registerImage(mediaId: String): MediaSpec? {
            usedMediaEntries[mediaId]?.let { return it }
            val bytes = document.media[mediaId] ?: return null
            val ext = detectImageExtension(bytes)
            val fileName = "media/image_${usedMediaEntries.size + 1}.$ext"
            val rId = "rId${nextRId++}"
            val spec = MediaSpec(
                rId = rId,
                zipPath = "word/$fileName",
                relTarget = fileName,
                bytes = bytes
            )
            usedMediaEntries[mediaId] = spec
            rels.add(
                RelEntry(
                    id = rId,
                    type = "http://schemas.openxmlformats.org/officeDocument/2006/relationships/image",
                    target = fileName
                )
            )
            return spec
        }

        // Pre-scan blocks for images
        for (block in document.blocks) {
            if (block is WordBlock.Image) registerImage(block.mediaId)
        }

        val hasHeader = document.headerBlocks.isNotEmpty()
        val hasFooter = document.footerBlocks.isNotEmpty()
        val headerRelId = if (hasHeader) "rId${nextRId++}".also {
            rels.add(
                RelEntry(
                    id = it,
                    type = "http://schemas.openxmlformats.org/officeDocument/2006/relationships/header",
                    target = "header1.xml"
                )
            )
        } else null
        val footerRelId = if (hasFooter) "rId${nextRId++}".also {
            rels.add(
                RelEntry(
                    id = it,
                    type = "http://schemas.openxmlformats.org/officeDocument/2006/relationships/footer",
                    target = "footer1.xml"
                )
            )
        } else null

        rels.add(
            RelEntry(
                id = "rId${nextRId++}",
                type = "http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles",
                target = "styles.xml"
            )
        )
        rels.add(
            RelEntry(
                id = "rId${nextRId++}",
                type = "http://schemas.openxmlformats.org/officeDocument/2006/relationships/numbering",
                target = "numbering.xml"
            )
        )

        val contentWidthPt = (settings.pageWidthPt - settings.marginLeftPt - settings.marginRightPt)
            .coerceAtLeast(180f)

        val documentXml = buildDocumentXml(
            blocks = document.blocks,
            settings = settings,
            contentWidthPt = contentWidthPt,
            mediaMap = usedMediaEntries,
            mediaBytes = document.media,
            headerRelId = headerRelId,
            footerRelId = footerRelId
        )

        ZipOutputStream(outputStream).use { zos ->
            fun putText(path: String, xml: String) {
                zos.putNextEntry(ZipEntry(path))
                zos.write(xml.toByteArray(StandardCharsets.UTF_8))
                zos.closeEntry()
            }

            fun putBytes(path: String, bytes: ByteArray) {
                zos.putNextEntry(ZipEntry(path))
                zos.write(bytes)
                zos.closeEntry()
            }

            putText("[Content_Types].xml", buildContentTypesXml(hasHeader, hasFooter))
            putText("_rels/.rels", buildRootRelsXml())
            putText("word/_rels/document.xml.rels", buildDocumentRelsXml(rels))
            putText("word/styles.xml", buildStylesXml(settings))
            putText("word/numbering.xml", buildNumberingXml())
            putText("word/document.xml", documentXml)

            if (hasHeader) {
                putText(
                    "word/header1.xml",
                    buildHeaderFooterXml("hdr", document.headerBlocks, settings, contentWidthPt)
                )
            }
            if (hasFooter) {
                putText(
                    "word/footer1.xml",
                    buildHeaderFooterXml("ftr", document.footerBlocks, settings, contentWidthPt)
                )
            }
            for (spec in usedMediaEntries.values) {
                putBytes(spec.zipPath, spec.bytes)
            }
        }
    }

    private data class MediaSpec(
        val rId: String,
        val zipPath: String,
        val relTarget: String,
        val bytes: ByteArray
    )

    private data class RelEntry(val id: String, val type: String, val target: String)

    private fun buildContentTypesXml(hasHeader: Boolean, hasFooter: Boolean): String = buildString {
        appendLine("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        appendLine("""<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">""")
        appendLine("""  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>""")
        appendLine("""  <Default Extension="xml" ContentType="application/xml"/>""")
        appendLine("""  <Default Extension="png" ContentType="image/png"/>""")
        appendLine("""  <Default Extension="jpg" ContentType="image/jpeg"/>""")
        appendLine("""  <Default Extension="jpeg" ContentType="image/jpeg"/>""")
        appendLine("""  <Default Extension="gif" ContentType="image/gif"/>""")
        appendLine("""  <Default Extension="webp" ContentType="image/webp"/>""")
        appendLine("""  <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>""")
        appendLine("""  <Override PartName="/word/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"/>""")
        appendLine("""  <Override PartName="/word/numbering.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.numbering+xml"/>""")
        if (hasHeader) {
            appendLine("""  <Override PartName="/word/header1.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.header+xml"/>""")
        }
        if (hasFooter) {
            appendLine("""  <Override PartName="/word/footer1.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.footer+xml"/>""")
        }
        appendLine("""</Types>""")
    }

    private fun buildRootRelsXml(): String = """
        <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
        <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
          <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
        </Relationships>
    """.trimIndent()

    private fun buildDocumentRelsXml(rels: List<RelEntry>): String = buildString {
        appendLine("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        appendLine("""<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""")
        for (rel in rels) {
            appendLine("""  <Relationship Id="${escapeXml(rel.id)}" Type="${escapeXml(rel.type)}" Target="${escapeXml(rel.target)}"/>""")
        }
        appendLine("""</Relationships>""")
    }

    private fun buildStylesXml(settings: WordPageSettings): String {
        val defaultFont = fontFamilyName(settings.defaultFontFamily)
        val defaultSz = (settings.defaultFontSizePt * 2f).roundToInt().coerceIn(16, 48)
        return """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:docDefaults>
                <w:rPrDefault>
                  <w:rPr>
                    <w:rFonts w:ascii="$defaultFont" w:hAnsi="$defaultFont" w:cs="$defaultFont"/>
                    <w:sz w:val="$defaultSz"/>
                    <w:szCs w:val="$defaultSz"/>
                  </w:rPr>
                </w:rPrDefault>
                <w:pPrDefault>
                  <w:pPr>
                    <w:spacing w:after="80" w:line="276" w:lineRule="auto"/>
                  </w:pPr>
                </w:pPrDefault>
              </w:docDefaults>
              <w:style w:type="paragraph" w:default="1" w:styleId="Normal">
                <w:name w:val="Normal"/>
              </w:style>
              <w:style w:type="paragraph" w:styleId="Heading1">
                <w:name w:val="heading 1"/>
                <w:basedOn w:val="Normal"/>
                <w:pPr><w:spacing w:before="200" w:after="100"/></w:pPr>
                <w:rPr><w:b/><w:sz w:val="36"/><w:szCs w:val="36"/></w:rPr>
              </w:style>
              <w:style w:type="paragraph" w:styleId="Heading2">
                <w:name w:val="heading 2"/>
                <w:basedOn w:val="Normal"/>
                <w:pPr><w:spacing w:before="160" w:after="80"/></w:pPr>
                <w:rPr><w:b/><w:sz w:val="28"/><w:szCs w:val="28"/></w:rPr>
              </w:style>
              <w:style w:type="paragraph" w:styleId="Heading3">
                <w:name w:val="heading 3"/>
                <w:basedOn w:val="Normal"/>
                <w:pPr><w:spacing w:before="120" w:after="60"/></w:pPr>
                <w:rPr><w:b/><w:sz w:val="24"/><w:szCs w:val="24"/></w:rPr>
              </w:style>
              <w:style w:type="paragraph" w:styleId="ListParagraph">
                <w:name w:val="List Paragraph"/>
                <w:basedOn w:val="Normal"/>
                <w:pPr><w:ind w:left="720"/></w:pPr>
              </w:style>
            </w:styles>
        """.trimIndent()
    }

    private fun buildNumberingXml(): String = """
        <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
        <w:numbering xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
          <w:abstractNum w:abstractNumId="1">
            <w:lvl w:ilvl="0">
              <w:start w:val="1"/>
              <w:numFmt w:val="bullet"/>
              <w:lvlText w:val="•"/>
              <w:lvlJc w:val="left"/>
              <w:pPr><w:ind w:left="720" w:hanging="360"/></w:pPr>
            </w:lvl>
            <w:lvl w:ilvl="1">
              <w:start w:val="1"/>
              <w:numFmt w:val="bullet"/>
              <w:lvlText w:val="◦"/>
              <w:lvlJc w:val="left"/>
              <w:pPr><w:ind w:left="1440" w:hanging="360"/></w:pPr>
            </w:lvl>
          </w:abstractNum>
          <w:num w:numId="1"><w:abstractNumId w:val="1"/></w:num>
        </w:numbering>
    """.trimIndent()

    private fun buildDocumentXml(
        blocks: List<WordBlock>,
        settings: WordPageSettings,
        contentWidthPt: Float,
        mediaMap: Map<String, MediaSpec>,
        mediaBytes: Map<String, ByteArray>,
        headerRelId: String?,
        footerRelId: String?
    ): String = buildString {
        appendLine("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        appendLine(
            """<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main" """ +
                """xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" """ +
                """xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing" """ +
                """xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" """ +
                """xmlns:pic="http://schemas.openxmlformats.org/drawingml/2006/picture">"""
        )
        appendLine("  <w:body>")

        var docPrId = 1
        for (block in blocks) {
            when (block) {
                is WordBlock.Paragraph -> appendParagraphXml(this, block, settings)
                is WordBlock.Table -> appendTableXml(this, block, settings, contentWidthPt)
                is WordBlock.Image -> {
                    val spec = mediaMap[block.mediaId]
                    if (spec != null) {
                        appendImageXml(
                            sb = this,
                            image = block,
                            spec = spec,
                            bytes = mediaBytes[block.mediaId],
                            contentWidthPt = contentWidthPt,
                            docPrId = docPrId++
                        )
                    }
                }
                is WordBlock.PageBreak -> {
                    appendLine("""    <w:p><w:r><w:br w:type="page"/></w:r></w:p>""")
                }
            }
        }

        val pgW = (settings.pageWidthPt * TWIPS_PER_PT).roundToInt()
        val pgH = (settings.pageHeightPt * TWIPS_PER_PT).roundToInt()
        val mT = (settings.marginTopPt * TWIPS_PER_PT).roundToInt()
        val mB = (settings.marginBottomPt * TWIPS_PER_PT).roundToInt()
        val mL = (settings.marginLeftPt * TWIPS_PER_PT).roundToInt()
        val mR = (settings.marginRightPt * TWIPS_PER_PT).roundToInt()

        appendLine("    <w:sectPr>")
        if (headerRelId != null) {
            appendLine("""      <w:headerReference w:type="default" r:id="$headerRelId"/>""")
        }
        if (footerRelId != null) {
            appendLine("""      <w:footerReference w:type="default" r:id="$footerRelId"/>""")
        }
        appendLine("""      <w:pgSz w:w="$pgW" w:h="$pgH"/>""")
        appendLine("""      <w:pgMar w:top="$mT" w:right="$mR" w:bottom="$mB" w:left="$mL" w:header="720" w:footer="720" w:gutter="0"/>""")
        appendLine("    </w:sectPr>")
        appendLine("  </w:body>")
        appendLine("</w:document>")
    }

    private fun buildHeaderFooterXml(
        rootTag: String,
        blocks: List<WordBlock>,
        settings: WordPageSettings,
        contentWidthPt: Float
    ): String = buildString {
        appendLine("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        appendLine("""<w:$rootTag xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">""")
        for (block in blocks) {
            when (block) {
                is WordBlock.Paragraph -> appendParagraphXml(this, block, settings, inHeaderFooter = true)
                is WordBlock.Table -> appendTableXml(this, block, settings, contentWidthPt)
                else -> Unit
            }
        }
        appendLine("</w:$rootTag>")
    }

    private fun appendParagraphXml(
        sb: StringBuilder,
        p: WordBlock.Paragraph,
        settings: WordPageSettings,
        inHeaderFooter: Boolean = false
    ) {
        sb.appendLine("    <w:p>")
        sb.appendLine("      <w:pPr>")
        if (p.headingLevel in 1..3) {
            sb.appendLine("""        <w:pStyle w:val="Heading${p.headingLevel}"/>""")
        }
        val usesBulletNumPr = p.listPrefix == "• "
        if (usesBulletNumPr) {
            val lvl = p.indentLevel.coerceIn(0, 1)
            sb.appendLine("        <w:numPr><w:ilvl w:val=\"$lvl\"/><w:numId w:val=\"1\"/></w:numPr>")
        }

        val jc = when (p.alignment) {
            TextAlignMode.CENTER -> "center"
            TextAlignMode.RIGHT -> "right"
            TextAlignMode.JUSTIFY -> "both"
            TextAlignMode.LEFT -> "left"
        }
        sb.appendLine("""        <w:jc w:val="$jc"/>""")

        if (p.tabStops.isNotEmpty()) {
            sb.appendLine("        <w:tabs>")
            for (tab in p.tabStops) {
                val tVal = when (tab.align) {
                    TabAlign.RIGHT -> "right"
                    TabAlign.CENTER -> "center"
                    TabAlign.LEFT -> "left"
                }
                val tLeader = when (tab.leader) {
                    TabLeader.DOT -> "dot"
                    TabLeader.HYPHEN -> "hyphen"
                    TabLeader.UNDERSCORE -> "underscore"
                    TabLeader.NONE -> "none"
                }
                val posTwips = (tab.posPt * TWIPS_PER_PT).roundToInt()
                sb.appendLine("""          <w:tab w:val="$tVal" w:leader="$tLeader" w:pos="$posTwips"/>""")
            }
            sb.appendLine("        </w:tabs>")
        }

        val beforeTwips = (p.spaceBeforePt * TWIPS_PER_PT).roundToInt().coerceAtLeast(0)
        val afterTwips = (p.spaceAfterPt * TWIPS_PER_PT).roundToInt().coerceAtLeast(0)
        val lineVal = (p.lineSpacingMultiplier * 240f).roundToInt().coerceIn(200, 720)
        sb.appendLine("""        <w:spacing w:before="$beforeTwips" w:after="$afterTwips" w:line="$lineVal" w:lineRule="auto"/>""")

        if (p.indentLeftPt > 0f || p.firstLineIndentPt > 0f || p.hangingIndentPt > 0f) {
            val left = (p.indentLeftPt * TWIPS_PER_PT).roundToInt()
            val attrs = StringBuilder("""w:left="$left"""")
            if (p.hangingIndentPt > 0f) {
                attrs.append(""" w:hanging="${(p.hangingIndentPt * TWIPS_PER_PT).roundToInt()}"""")
            } else if (p.firstLineIndentPt > 0f) {
                attrs.append(""" w:firstLine="${(p.firstLineIndentPt * TWIPS_PER_PT).roundToInt()}"""")
            }
            sb.appendLine("        <w:ind $attrs/>")
        }
        sb.appendLine("      </w:pPr>")

        // Preserve non-bullet explicit list prefixes (e.g. "I. ", "a. ", "1. ") as leading text
        if (!usesBulletNumPr && !p.listPrefix.isNullOrEmpty()) {
            val firstStyle = p.runs.firstOrNull()
            appendRunXml(
                sb = sb,
                run = (firstStyle ?: TextRun(p.listPrefix)).copy(text = p.listPrefix),
                settings = settings,
                inHeaderFooter = inHeaderFooter
            )
        }

        for (run in p.runs) {
            appendRunXml(sb, run, settings, inHeaderFooter)
        }
        sb.appendLine("    </w:p>")
    }

    private fun appendRunXml(
        sb: StringBuilder,
        run: TextRun,
        settings: WordPageSettings,
        inHeaderFooter: Boolean
    ) {
        if (inHeaderFooter && run.text.contains("{{PAGE_NUMBER}}")) {
            val parts = run.text.split("{{PAGE_NUMBER}}")
            parts.forEachIndexed { idx, part ->
                if (part.isNotEmpty()) {
                    appendRunXml(sb, run.copy(text = part), settings, inHeaderFooter = false)
                }
                if (idx < parts.lastIndex) {
                    sb.appendLine("""      <w:r><w:fldChar w:fldCharType="begin"/></w:r>""")
                    sb.appendLine("""      <w:r><w:instrText xml:space="preserve"> PAGE </w:instrText></w:r>""")
                    sb.appendLine("""      <w:r><w:fldChar w:fldCharType="separate"/></w:r>""")
                    sb.appendLine("""      <w:r><w:t>1</w:t></w:r>""")
                    sb.appendLine("""      <w:r><w:fldChar w:fldCharType="end"/></w:r>""")
                }
            }
            return
        }

        val rPrXml = buildRunPrXml(run, settings)
        val segments = splitRunTokens(run.text)
        if (segments.isEmpty()) return

        sb.append("      <w:r>")
        if (rPrXml.isNotEmpty()) sb.append(rPrXml)
        for (seg in segments) {
            when (seg) {
                is RunToken.Text -> {
                    val escaped = escapeXml(seg.value)
                    sb.append("""<w:t xml:space="preserve">$escaped</w:t>""")
                }
                RunToken.Tab -> sb.append("<w:tab/>")
                RunToken.LineBreak -> sb.append("<w:br/>")
            }
        }
        sb.appendLine("</w:r>")
    }

    private fun buildRunPrXml(run: TextRun, settings: WordPageSettings): String {
        val parts = StringBuilder()
        if (run.fontFamily != DocFontFamily.DEFAULT && run.fontFamily != settings.defaultFontFamily) {
            val fName = fontFamilyName(run.fontFamily)
            parts.append("""<w:rFonts w:ascii="$fName" w:hAnsi="$fName" w:cs="$fName"/>""")
        }
        if (run.bold) parts.append("<w:b/>")
        if (run.italic) parts.append("<w:i/>")
        if (run.underline) parts.append("""<w:u w:val="single"/>""")
        if (run.strikethrough) parts.append("<w:strike/>")
        val cleanColor = run.colorHex?.removePrefix("#")?.takeIf { it.length == 6 }
        if (cleanColor != null) parts.append("""<w:color w:val="$cleanColor"/>""")
        val szHalfPt = run.fontSizeSp?.let { (it * 2f).roundToInt().coerceIn(12, 144) }
        if (szHalfPt != null) parts.append("""<w:sz w:val="$szHalfPt"/><w:szCs w:val="$szHalfPt"/>""")
        return if (parts.isEmpty()) "" else "<w:rPr>$parts</w:rPr>"
    }

    private fun appendTableXml(
        sb: StringBuilder,
        table: WordBlock.Table,
        settings: WordPageSettings,
        contentWidthPt: Float
    ) {
        val maxCols = table.rows.maxOfOrNull { it.size }?.coerceAtLeast(1) ?: 1
        val weights = if (table.colWeightFractions.size == maxCols && table.colWeightFractions.sum() > 0f) {
            val sum = table.colWeightFractions.sum()
            table.colWeightFractions.map { it / sum }
        } else {
            List(maxCols) { 1f / maxCols }
        }

        sb.appendLine("    <w:tbl>")
        sb.appendLine("      <w:tblPr>")
        sb.appendLine("""        <w:tblW w:w="${(contentWidthPt * TWIPS_PER_PT).roundToInt()}" w:type="dxa"/>""")
        val borderVal = if (table.hasBorders) "single" else "none"
        val borderSz = if (table.hasBorders) """ w:sz="4" w:space="0" w:color="CBD5E1"""" else ""
        sb.appendLine("        <w:tblBorders>")
        for (edge in listOf("top", "left", "bottom", "right", "insideH", "insideV")) {
            sb.appendLine("""          <w:$edge w:val="$borderVal"$borderSz/>""")
        }
        sb.appendLine("        </w:tblBorders>")
        sb.appendLine("      </w:tblPr>")

        sb.appendLine("      <w:tblGrid>")
        for (w in weights) {
            val colTwips = (contentWidthPt * w * TWIPS_PER_PT).roundToInt()
            sb.appendLine("""        <w:gridCol w:w="$colTwips"/>""")
        }
        sb.appendLine("      </w:tblGrid>")

        table.rows.forEachIndexed { rIdx, rowCells ->
            sb.appendLine("      <w:tr>")
            for (cIdx in 0 until maxCols) {
                val cellParas = rowCells.getOrNull(cIdx).orEmpty()
                val cellTwips = (contentWidthPt * weights[cIdx] * TWIPS_PER_PT).roundToInt()
                sb.appendLine("        <w:tc>")
                sb.appendLine("          <w:tcPr>")
                sb.appendLine("""            <w:tcW w:w="$cellTwips" w:type="dxa"/>""")
                val cellFill = table.cellShadingHex.getOrNull(rIdx)?.getOrNull(cIdx)
                    ?.removePrefix("#")?.takeIf { it.length == 6 }
                    ?: if (table.hasBorders && rIdx == 0 && table.cellShadingHex.isEmpty()) "EFF6FF" else null
                if (cellFill != null) {
                    sb.appendLine("""            <w:shd w:val="clear" w:color="auto" w:fill="$cellFill"/>""")
                }
                sb.appendLine("          </w:tcPr>")
                if (cellParas.isEmpty()) {
                    sb.appendLine("          <w:p/>")
                } else {
                    for (p in cellParas) {
                        appendParagraphXml(sb, p, settings)
                    }
                }
                sb.appendLine("        </w:tc>")
            }
            sb.appendLine("      </w:tr>")
        }
        sb.appendLine("    </w:tbl>")
    }

    private fun appendImageXml(
        sb: StringBuilder,
        image: WordBlock.Image,
        spec: MediaSpec,
        bytes: ByteArray?,
        contentWidthPt: Float,
        docPrId: Int
    ) {
        val aspect = image.aspectRatio?.takeIf { it > 0.05f }
            ?: bytes?.let { decodeAspectRatio(it) }
            ?: 1.5f
        val widthPt = ((image.widthFraction ?: 0.7f).coerceIn(0.1f, 1f) * contentWidthPt)
        val heightPt = (widthPt / aspect).coerceIn(18f, 650f)
        val cx = (widthPt * EMU_PER_PT).roundToLong()
        val cy = (heightPt * EMU_PER_PT).roundToLong()

        val jc = when (image.alignment) {
            TextAlignMode.CENTER -> "center"
            TextAlignMode.RIGHT -> "right"
            else -> "left"
        }
        val desc = escapeXml(image.description.ifBlank { "Image $docPrId" })

        sb.appendLine("    <w:p>")
        sb.appendLine("""      <w:pPr><w:jc w:val="$jc"/></w:pPr>""")
        sb.appendLine("      <w:r>")
        sb.appendLine("        <w:drawing>")
        sb.appendLine("""          <wp:inline distT="0" distB="0" distL="0" distR="0">""")
        sb.appendLine("""            <wp:extent cx="$cx" cy="$cy"/>""")
        sb.appendLine("""            <wp:docPr id="$docPrId" name="$desc"/>""")
        sb.appendLine("""            <a:graphic><a:graphicData uri="http://schemas.openxmlformats.org/drawingml/2006/picture">""")
        sb.appendLine("""              <pic:pic>""")
        sb.appendLine("""                <pic:nvPicPr><pic:cNvPr id="$docPrId" name="$desc"/><pic:cNvPicPr/></pic:nvPicPr>""")
        sb.appendLine("""                <pic:blipFill><a:blip r:embed="${spec.rId}"/><a:stretch><a:fillRect/></a:stretch></pic:blipFill>""")
        sb.appendLine("""                <pic:spPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="$cx" cy="$cy"/></a:xfrm><a:prstGeom prst="rect"><a:avLst/></a:prstGeom></pic:spPr>""")
        sb.appendLine("""              </pic:pic>""")
        sb.appendLine("""            </a:graphicData></a:graphic>""")
        sb.appendLine("""          </wp:inline>""")
        sb.appendLine("        </w:drawing>")
        sb.appendLine("      </w:r>")
        sb.appendLine("    </w:p>")
    }

    private sealed interface RunToken {
        data class Text(val value: String) : RunToken
        data object Tab : RunToken
        data object LineBreak : RunToken
    }

    private fun splitRunTokens(text: String): List<RunToken> {
        val result = ArrayList<RunToken>()
        val buf = StringBuilder()
        fun flushText() {
            if (buf.isNotEmpty()) {
                result.add(RunToken.Text(buf.toString()))
                buf.clear()
            }
        }
        for (ch in text) {
            when (ch) {
                '\t' -> {
                    flushText()
                    result.add(RunToken.Tab)
                }
                '\n' -> {
                    flushText()
                    result.add(RunToken.LineBreak)
                }
                '\r' -> Unit
                else -> if (ch.code >= 0x20) buf.append(ch)
            }
        }
        flushText()
        return result
    }

    private fun fontFamilyName(family: DocFontFamily): String = when (family) {
        DocFontFamily.SERIF -> "Times New Roman"
        DocFontFamily.MONO -> "Courier New"
        DocFontFamily.SANS, DocFontFamily.DEFAULT -> "Calibri"
    }

    private fun detectImageExtension(bytes: ByteArray): String {
        if (bytes.size >= 4) {
            if (bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte()) return "png"
            if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()) return "jpg"
            if (bytes[0] == 0x47.toByte() && bytes[1] == 0x49.toByte()) return "gif"
            if (bytes[0] == 0x52.toByte() && bytes[1] == 0x49.toByte()) return "webp"
        }
        return "png"
    }

    private fun decodeAspectRatio(bytes: ByteArray): Float? = runCatching {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        if (opts.outWidth > 0 && opts.outHeight > 0) opts.outWidth.toFloat() / opts.outHeight.toFloat() else null
    }.getOrNull()

    private fun escapeXml(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            when (ch) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '"' -> sb.append("&quot;")
                '\'' -> sb.append("&apos;")
                else -> if (ch == '\t' || ch == '\n' || ch == '\r' || ch.code >= 0x20) sb.append(ch)
            }
        }
        return sb.toString()
    }
}
