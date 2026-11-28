package com.example.docopen.parser

import com.example.docopen.model.DocFontFamily
import com.example.docopen.model.DocumentType
import com.example.docopen.model.ParsedDocument
import com.example.docopen.model.TabAlign
import com.example.docopen.model.TabLeader
import com.example.docopen.model.TabStop
import com.example.docopen.model.TextAlignMode
import com.example.docopen.model.TextRun
import com.example.docopen.model.WordBlock
import com.example.docopen.model.WordPageSettings
import org.w3c.dom.Element
import org.w3c.dom.Node

object DocxParser {

    private const val EMU_PER_POINT = 12_700f

    private data class SpacingDef(
        val beforePt: Float? = null,
        val afterPt: Float? = null,
        val lineMultiplier: Float? = null
    )

    private data class StyleDef(
        val basedOn: String? = null,
        val headingLevel: Int = 0,
        val bold: Boolean? = null,
        val italic: Boolean? = null,
        val fontSizeSp: Float? = null,
        val fontFamily: DocFontFamily? = null,
        val colorHex: String? = null,
        val alignment: TextAlignMode? = null,
        val spacing: SpacingDef = SpacingDef(),
        val numId: String? = null,
        val ilvl: Int? = null,
        val indentLeftPt: Float? = null,
        val firstLineIndentPt: Float? = null,
        val tabStops: List<TabStop> = emptyList()
    )

    private data class ParsedStyles(
        val docDefaults: StyleDef = StyleDef(),
        val styles: Map<String, StyleDef> = emptyMap(),
        val defaultParagraphStyleId: String? = null
    )

    private data class NumLevelDef(
        val numFmt: String,
        val start: Int,
        val indentLeftPt: Float? = null,
        val hangingPt: Float? = null
    )

    private data class ExtractedImage(
        val relId: String,
        val widthFraction: Float?,
        val aspectRatio: Float?,
        val description: String
    )

    private data class SectProps(
        val pageSettings: WordPageSettings,
        val defaultHeaderRelId: String?,
        val defaultFooterRelId: String?
    )

    private class FieldTracker {
        var state = 0 // 0=none, 1=instr, 2=result
        val instr = StringBuilder()
        var token: String? = null
        var tokenEmitted = false
    }

    fun parse(fileName: String, bytes: ByteArray): ParsedDocument.Word {
        val entries = ZipXmlHelper.unzipAll(bytes)
        val documentXml = entries["word/document.xml"]
            ?: throw IllegalArgumentException("File DOCX tidak memiliki word/document.xml")

        val rels = ZipXmlHelper.parseRelationships(entries["word/_rels/document.xml.rels"])
        val media = LinkedHashMap<String, ByteArray>()
        for ((relId, target) in rels) {
            val resolved = ZipXmlHelper.resolveZipTarget("word", target)
            val data = entries[resolved]
            if (data != null && isImagePath(resolved)) {
                media[relId] = data
            }
        }

        val parsedStyles = parseStyles(entries["word/styles.xml"])
        val numbering = parseNumbering(entries["word/numbering.xml"])
        val listCounters = HashMap<Pair<String, Int>, Int>()

        val doc = ZipXmlHelper.parseXml(documentXml)
        val body = doc.documentElement.firstChildElement("body")
            ?: throw IllegalArgumentException("Struktur body DOCX tidak ditemukan")

        val sectProps = parseSectionProps(body, parsedStyles)
        val contentWidthEmu = ((sectProps.pageSettings.pageWidthPt -
            sectProps.pageSettings.marginLeftPt -
            sectProps.pageSettings.marginRightPt).coerceAtLeast(200f)) * EMU_PER_POINT

        val blocks = ArrayList<WordBlock>()
        parseBodyChildren(
            parent = body,
            outBlocks = blocks,
            media = media,
            parsedStyles = parsedStyles,
            numbering = numbering,
            listCounters = listCounters,
            contentWidthEmu = contentWidthEmu
        )

        val headerBlocks = parseHeaderFooter(
            relId = sectProps.defaultHeaderRelId,
            rels = rels,
            entries = entries,
            media = media,
            parsedStyles = parsedStyles,
            numbering = numbering,
            contentWidthEmu = contentWidthEmu
        )
        val footerBlocks = parseHeaderFooter(
            relId = sectProps.defaultFooterRelId,
            rels = rels,
            entries = entries,
            media = media,
            parsedStyles = parsedStyles,
            numbering = numbering,
            contentWidthEmu = contentWidthEmu
        )

        return ParsedDocument.Word(
            fileName = fileName,
            documentType = DocumentType.DOCX,
            fileSizeBytes = bytes.size.toLong(),
            blocks = blocks,
            media = media,
            pageSettings = sectProps.pageSettings,
            headerBlocks = headerBlocks,
            footerBlocks = footerBlocks
        )
    }

    private fun parseHeaderFooter(
        relId: String?,
        rels: Map<String, String>,
        entries: Map<String, ByteArray>,
        media: MutableMap<String, ByteArray>,
        parsedStyles: ParsedStyles,
        numbering: Map<String, Map<Int, NumLevelDef>>,
        contentWidthEmu: Float
    ): List<WordBlock> {
        if (relId == null) return emptyList()
        val target = rels[relId] ?: return emptyList()
        val resolvedPath = ZipXmlHelper.resolveZipTarget("word", target)
        val xmlBytes = entries[resolvedPath] ?: return emptyList()

        val hfFile = resolvedPath.substringAfterLast('/')
        val hfDir = resolvedPath.substringBeforeLast('/', "")
        val hfRelsPath = if (hfDir.isBlank()) "_rels/$hfFile.rels" else "$hfDir/_rels/$hfFile.rels"
        val hfRels = ZipXmlHelper.parseRelationships(entries[hfRelsPath])
        val scopedMedia = LinkedHashMap<String, ByteArray>()
        for ((hfRid, hfTarget) in hfRels) {
            val imgPath = ZipXmlHelper.resolveZipTarget(hfDir, hfTarget)
            val imgBytes = entries[imgPath]
            if (imgBytes != null && isImagePath(imgPath)) {
                scopedMedia[hfRid] = imgBytes
                media["${relId}_$hfRid"] = imgBytes
            }
        }

        val doc = runCatching { ZipXmlHelper.parseXml(xmlBytes) }.getOrNull() ?: return emptyList()
        val blocks = ArrayList<WordBlock>()
        parseBodyChildren(
            parent = doc.documentElement,
            outBlocks = blocks,
            media = scopedMedia,
            parsedStyles = parsedStyles,
            numbering = numbering,
            listCounters = HashMap(),
            contentWidthEmu = contentWidthEmu
        )
        return blocks.mapNotNull { block ->
            when (block) {
                is WordBlock.PageBreak -> null
                is WordBlock.Image -> block.copy(mediaId = "${relId}_${block.mediaId}")
                else -> block
            }
        }
    }

    private fun parseSectionProps(body: Element, parsedStyles: ParsedStyles): SectProps {
        val allSectPrs = ArrayList<Element>()
        for (p in body.childElements("p")) {
            p.firstChildElement("pPr")?.firstChildElement("sectPr")?.let { allSectPrs.add(it) }
        }
        body.firstChildElement("sectPr")?.let { allSectPrs.add(it) }
        val sectPr = allSectPrs.lastOrNull()

        val pgSz = sectPr?.firstChildElement("pgSz")
        val pgMar = sectPr?.firstChildElement("pgMar")

        val pageWidthPt = pgSz?.attrAnyNs("w")?.toFloatOrNull()?.div(20f)?.coerceIn(300f, 1200f) ?: 595f
        val pageHeightPt = pgSz?.attrAnyNs("h")?.toFloatOrNull()?.div(20f)?.coerceIn(400f, 1800f) ?: 842f
        val marginTopPt = pgMar?.attrAnyNs("top")?.toFloatOrNull()?.div(20f)?.coerceIn(12f, 180f) ?: 72f
        val marginBottomPt = pgMar?.attrAnyNs("bottom")?.toFloatOrNull()?.div(20f)?.coerceIn(12f, 180f) ?: 72f
        val marginLeftPt = pgMar?.attrAnyNs("left")?.toFloatOrNull()?.div(20f)?.coerceIn(12f, 180f) ?: 72f
        val marginRightPt = pgMar?.attrAnyNs("right")?.toFloatOrNull()?.div(20f)?.coerceIn(12f, 180f) ?: 72f

        val normalStyle = parsedStyles.defaultParagraphStyleId?.let { parsedStyles.styles[it] }
        val defaultFont = normalStyle?.fontFamily ?: parsedStyles.docDefaults.fontFamily ?: DocFontFamily.DEFAULT
        val defaultSize = normalStyle?.fontSizeSp ?: parsedStyles.docDefaults.fontSizeSp ?: 11f

        val headerRef = allSectPrs.firstNotNullOfOrNull { sp ->
            sp.childElements("headerReference")
                .firstOrNull { it.attrAnyNs("type").let { t -> t == null || t == "default" } }
                ?.attrAnyNs("id")
        }
        val footerRef = allSectPrs.firstNotNullOfOrNull { sp ->
            sp.childElements("footerReference")
                .firstOrNull { it.attrAnyNs("type").let { t -> t == null || t == "default" } }
                ?.attrAnyNs("id")
        }

        return SectProps(
            pageSettings = WordPageSettings(
                pageWidthPt = pageWidthPt,
                pageHeightPt = pageHeightPt,
                marginTopPt = marginTopPt,
                marginBottomPt = marginBottomPt,
                marginLeftPt = marginLeftPt,
                marginRightPt = marginRightPt,
                defaultFontFamily = defaultFont,
                defaultFontSizePt = defaultSize
            ),
            defaultHeaderRelId = headerRef,
            defaultFooterRelId = footerRef
        )
    }

    private fun parseStyles(bytes: ByteArray?): ParsedStyles {
        if (bytes == null) return ParsedStyles()
        val doc = runCatching { ZipXmlHelper.parseXml(bytes) }.getOrNull() ?: return ParsedStyles()

        val docDefaultsEl = doc.documentElement.firstChildElement("docDefaults")
        val defRPr = docDefaultsEl?.firstChildElement("rPrDefault")?.firstChildElement("rPr")
        val defPPr = docDefaultsEl?.firstChildElement("pPrDefault")?.firstChildElement("pPr")
        val docDefaults = StyleDef(
            bold = parseTriStateBool(defRPr, "b"),
            italic = parseTriStateBool(defRPr, "i"),
            fontSizeSp = defRPr?.firstChildElement("sz")?.attrAnyNs("val")?.toFloatOrNull()?.let { (it / 2f).coerceIn(8f, 48f) },
            fontFamily = parseFontFamily(defRPr?.firstChildElement("rFonts")),
            colorHex = parseColorHex(defRPr?.firstChildElement("color")?.attrAnyNs("val")),
            spacing = parseSpacing(defPPr?.firstChildElement("spacing"))
        )

        val rawStyles = HashMap<String, StyleDef>()
        var defaultParaStyleId: String? = null
        for (styleEl in doc.documentElement.childElements("style")) {
            val styleId = styleEl.attrAnyNs("styleId") ?: continue
            val styleType = styleEl.attrAnyNs("type")
            val isDefault = styleEl.attrAnyNs("default") == "1"
            if (isDefault && styleType == "paragraph") {
                defaultParaStyleId = styleId
            }

            val basedOn = styleEl.firstChildElement("basedOn")?.attrAnyNs("val")
            val nameVal = styleEl.firstChildElement("name")?.attrAnyNs("val")
            val pPr = styleEl.firstChildElement("pPr")
            val rPr = styleEl.firstChildElement("rPr")

            val headingLevel = parseHeadingLevel(styleId).takeIf { it > 0 }
                ?: parseHeadingLevel(nameVal)
            val alignment = pPr?.firstChildElement("jc")?.attrAnyNs("val")?.let { parseAlignment(it) }
            val bold = parseTriStateBool(rPr, "b")
            val italic = parseTriStateBool(rPr, "i")
            val sz = rPr?.firstChildElement("sz")?.attrAnyNs("val")?.toFloatOrNull()?.let { (it / 2f).coerceIn(8f, 48f) }
            val fontFamily = parseFontFamily(rPr?.firstChildElement("rFonts"))
            val color = parseColorHex(rPr?.firstChildElement("color")?.attrAnyNs("val"))
            val spacing = parseSpacing(pPr?.firstChildElement("spacing"))
            val numPr = pPr?.firstChildElement("numPr")
            val numId = numPr?.firstChildElement("numId")?.attrAnyNs("val")
            val ilvl = numPr?.firstChildElement("ilvl")?.attrAnyNs("val")?.toIntOrNull()
            val indEl = pPr?.firstChildElement("ind")
            val indLeft = indEl?.attrAnyNs("left")?.toFloatOrNull()?.div(20f)?.coerceIn(0f, 180f)
            val firstLine = indEl?.attrAnyNs("firstLine")?.toFloatOrNull()?.div(20f)?.coerceIn(0f, 140f)
            val tabs = parseTabStops(pPr?.firstChildElement("tabs"))

            rawStyles[styleId] = StyleDef(
                basedOn = basedOn,
                headingLevel = headingLevel,
                bold = bold,
                italic = italic,
                fontSizeSp = sz,
                fontFamily = fontFamily,
                colorHex = color,
                alignment = alignment,
                spacing = spacing,
                numId = numId,
                ilvl = ilvl,
                indentLeftPt = indLeft,
                firstLineIndentPt = firstLine,
                tabStops = tabs
            )
        }
        if (defaultParaStyleId == null && rawStyles.containsKey("Normal")) {
            defaultParaStyleId = "Normal"
        }

        val resolvedCache = HashMap<String, StyleDef>()
        fun resolve(id: String, visiting: MutableSet<String>): StyleDef? {
            resolvedCache[id]?.let { return it }
            val raw = rawStyles[id] ?: return null
            if (!visiting.add(id)) return raw
            val parent = raw.basedOn?.let { resolve(it, visiting) }
            visiting.remove(id)
            val merged = if (parent == null) {
                raw
            } else {
                StyleDef(
                    basedOn = raw.basedOn,
                    headingLevel = if (raw.headingLevel > 0) raw.headingLevel else parent.headingLevel,
                    bold = raw.bold ?: parent.bold,
                    italic = raw.italic ?: parent.italic,
                    fontSizeSp = raw.fontSizeSp ?: parent.fontSizeSp,
                    fontFamily = raw.fontFamily ?: parent.fontFamily,
                    colorHex = raw.colorHex ?: parent.colorHex,
                    alignment = raw.alignment ?: parent.alignment,
                    spacing = SpacingDef(
                        beforePt = raw.spacing.beforePt ?: parent.spacing.beforePt,
                        afterPt = raw.spacing.afterPt ?: parent.spacing.afterPt,
                        lineMultiplier = raw.spacing.lineMultiplier ?: parent.spacing.lineMultiplier
                    ),
                    numId = raw.numId ?: parent.numId,
                    ilvl = raw.ilvl ?: parent.ilvl,
                    indentLeftPt = raw.indentLeftPt ?: parent.indentLeftPt,
                    firstLineIndentPt = raw.firstLineIndentPt ?: parent.firstLineIndentPt,
                    tabStops = raw.tabStops.ifEmpty { parent.tabStops }
                )
            }
            resolvedCache[id] = merged
            return merged
        }
        rawStyles.keys.forEach { resolve(it, HashSet()) }

        return ParsedStyles(docDefaults, resolvedCache, defaultParaStyleId)
    }

    private fun parseNumbering(bytes: ByteArray?): Map<String, Map<Int, NumLevelDef>> {
        if (bytes == null) return emptyMap()
        val doc = runCatching { ZipXmlHelper.parseXml(bytes) }.getOrNull() ?: return emptyMap()
        val abstractDefs = HashMap<String, Map<Int, NumLevelDef>>()
        for (absEl in doc.documentElement.childElements("abstractNum")) {
            val absId = absEl.attrAnyNs("abstractNumId") ?: continue
            val lvls = HashMap<Int, NumLevelDef>()
            for (lvlEl in absEl.childElements("lvl")) {
                val ilvl = lvlEl.attrAnyNs("ilvl")?.toIntOrNull() ?: 0
                val fmt = lvlEl.firstChildElement("numFmt")?.attrAnyNs("val") ?: "bullet"
                val start = lvlEl.firstChildElement("start")?.attrAnyNs("val")?.toIntOrNull() ?: 1
                val lvlInd = lvlEl.firstChildElement("pPr")?.firstChildElement("ind")
                val lvlLeft = lvlInd?.attrAnyNs("left")?.toFloatOrNull()?.div(20f)?.coerceIn(0f, 180f)
                val lvlHanging = lvlInd?.attrAnyNs("hanging")?.toFloatOrNull()?.div(20f)?.coerceIn(0f, 90f)
                lvls[ilvl] = NumLevelDef(fmt, start, lvlLeft, lvlHanging)
            }
            abstractDefs[absId] = lvls
        }

        val numMap = HashMap<String, Map<Int, NumLevelDef>>()
        for (numEl in doc.documentElement.childElements("num")) {
            val numId = numEl.attrAnyNs("numId") ?: continue
            val absId = numEl.firstChildElement("abstractNumId")?.attrAnyNs("val") ?: continue
            val baseLevels = abstractDefs[absId] ?: continue
            val overrides = numEl.childElements("lvlOverride")
            if (overrides.isEmpty()) {
                numMap[numId] = baseLevels
            } else {
                val merged = HashMap(baseLevels)
                for (ov in overrides) {
                    val ilvl = ov.attrAnyNs("ilvl")?.toIntOrNull() ?: continue
                    val startOv = ov.firstChildElement("startOverride")?.attrAnyNs("val")?.toIntOrNull()
                    val existing = merged[ilvl]
                    if (existing != null && startOv != null) {
                        merged[ilvl] = existing.copy(start = startOv)
                    }
                }
                numMap[numId] = merged
            }
        }
        return numMap
    }

    private fun parseBodyChildren(
        parent: Element,
        outBlocks: MutableList<WordBlock>,
        media: Map<String, ByteArray>,
        parsedStyles: ParsedStyles,
        numbering: Map<String, Map<Int, NumLevelDef>>,
        listCounters: MutableMap<Pair<String, Int>, Int>,
        contentWidthEmu: Float
    ) {
        var node: Node? = parent.firstChild
        while (node != null) {
            if (node is Element) {
                when (node.localTagName()) {
                    "p" -> parseParagraph(node, outBlocks, media, parsedStyles, numbering, listCounters, contentWidthEmu)
                    "tbl" -> parseTable(node, outBlocks, media, parsedStyles, numbering, listCounters, contentWidthEmu)
                    "sdt" -> {
                        val content = node.firstChildElement("sdtContent")
                        if (content != null) {
                            parseBodyChildren(content, outBlocks, media, parsedStyles, numbering, listCounters, contentWidthEmu)
                        }
                    }
                    "AlternateContent" -> {
                        val choice = node.firstChildElement("Choice")
                        if (choice != null) {
                            parseBodyChildren(choice, outBlocks, media, parsedStyles, numbering, listCounters, contentWidthEmu)
                        }
                    }
                }
            }
            node = node.nextSibling
        }
    }

    private fun parseParagraph(
        pEl: Element,
        outBlocks: MutableList<WordBlock>,
        media: Map<String, ByteArray>,
        parsedStyles: ParsedStyles,
        numbering: Map<String, Map<Int, NumLevelDef>>,
        listCounters: MutableMap<Pair<String, Int>, Int>,
        contentWidthEmu: Float
    ) {
        val pPr = pEl.firstChildElement("pPr")
        val styleVal = pPr?.firstChildElement("pStyle")?.attrAnyNs("val")
        val normalStyle = parsedStyles.defaultParagraphStyleId?.let { parsedStyles.styles[it] }
        val styleDef = styleVal?.let { parsedStyles.styles[it] }
        val docDef = parsedStyles.docDefaults

        val headingLevel = parseHeadingLevel(styleVal).takeIf { it > 0 } ?: (styleDef?.headingLevel ?: 0)
        val jcVal = pPr?.firstChildElement("jc")?.attrAnyNs("val")
        val alignment = if (jcVal != null) parseAlignment(jcVal) else (styleDef?.alignment ?: normalStyle?.alignment ?: TextAlignMode.LEFT)

        val pRPr = pPr?.firstChildElement("rPr")
        val defaultBold = parseTriStateBool(pRPr, "b")
            ?: styleDef?.bold ?: normalStyle?.bold ?: docDef.bold ?: false
        val defaultItalic = parseTriStateBool(pRPr, "i")
            ?: styleDef?.italic ?: normalStyle?.italic ?: docDef.italic ?: false
        val styleExplicitSize = pRPr?.firstChildElement("sz")?.attrAnyNs("val")?.toFloatOrNull()?.let { (it / 2f).coerceIn(8f, 48f) }
            ?: styleDef?.fontSizeSp ?: normalStyle?.fontSizeSp ?: docDef.fontSizeSp
        val defaultFontFamily = parseFontFamily(pRPr?.firstChildElement("rFonts"))
            ?: styleDef?.fontFamily ?: normalStyle?.fontFamily ?: docDef.fontFamily ?: DocFontFamily.DEFAULT
        val defaultColor = parseColorHex(pRPr?.firstChildElement("color")?.attrAnyNs("val"))
            ?: styleDef?.colorHex ?: normalStyle?.colorHex ?: docDef.colorHex

        val pSpacing = parseSpacing(pPr?.firstChildElement("spacing"))
        val spaceBeforePt = pSpacing.beforePt ?: styleDef?.spacing?.beforePt ?: normalStyle?.spacing?.beforePt ?: docDef.spacing.beforePt ?: 0f
        val spaceAfterPt = pSpacing.afterPt ?: styleDef?.spacing?.afterPt ?: normalStyle?.spacing?.afterPt ?: docDef.spacing.afterPt ?: 4f
        val lineSpacing = pSpacing.lineMultiplier ?: styleDef?.spacing?.lineMultiplier ?: normalStyle?.spacing?.lineMultiplier ?: docDef.spacing.lineMultiplier ?: 1.15f

        val numPr = pPr?.firstChildElement("numPr")
        val ilvl = numPr?.firstChildElement("ilvl")?.attrAnyNs("val")?.toIntOrNull() ?: styleDef?.ilvl ?: 0
        val numId = numPr?.firstChildElement("numId")?.attrAnyNs("val") ?: styleDef?.numId
        val hasNumPr = numPr != null || styleDef?.numId != null
        val listPrefix = resolveListPrefix(hasNumPr, numId, ilvl, numbering, listCounters)

        val numDef = numId?.let { numbering[it]?.get(ilvl) }
        val indEl = pPr?.firstChildElement("ind")
        val indLeftPt = indEl?.attrAnyNs("left")?.toFloatOrNull()?.div(20f)?.coerceIn(0f, 180f)
            ?: styleDef?.indentLeftPt ?: numDef?.indentLeftPt ?: 0f
        val firstLinePt = indEl?.attrAnyNs("firstLine")?.toFloatOrNull()?.div(20f)?.coerceIn(0f, 140f)
            ?: styleDef?.firstLineIndentPt ?: 0f
        val hangingPt = indEl?.attrAnyNs("hanging")?.toFloatOrNull()?.div(20f)?.coerceIn(0f, 90f)
            ?: (if (listPrefix != null) numDef?.hangingPt ?: 14f else 0f)
        val indentLevel = if (indLeftPt > 0f) 0 else ilvl

        val tabStops = parseTabStops(pPr?.firstChildElement("tabs")).ifEmpty { styleDef?.tabStops.orEmpty() }

        val pageBreakBeforeEl = pPr?.firstChildElement("pageBreakBefore")
        val hasPageBreakBefore = pageBreakBeforeEl != null &&
            pageBreakBeforeEl.attrAnyNs("val") != "0" &&
            pageBreakBeforeEl.attrAnyNs("val") != "false"
        if (hasPageBreakBefore && outBlocks.isNotEmpty() && outBlocks.last() !is WordBlock.PageBreak) {
            outBlocks.add(WordBlock.PageBreak)
        }
        val hasSectionBreak = pPr?.firstChildElement("sectPr") != null

        val runs = ArrayList<TextRun>()
        val embeddedImages = ArrayList<ExtractedImage>()
        var hasPageBreakAfter = false
        var sawPageBreakBeforeContent = false
        var imageBeforeText = false
        val fieldTracker = FieldTracker()

        collectRunsAndImages(
            container = pEl,
            runs = runs,
            embeddedImages = embeddedImages,
            media = media,
            defaultBold = defaultBold,
            defaultItalic = defaultItalic,
            defaultFontSize = styleExplicitSize,
            defaultFontFamily = defaultFontFamily,
            defaultColor = defaultColor,
            contentWidthEmu = contentWidthEmu,
            fieldTracker = fieldTracker,
            onExplicitPageBreak = { hasPageBreakAfter = true },
            onRenderedPageBreak = {
                if (runs.isEmpty() && embeddedImages.isEmpty()) {
                    sawPageBreakBeforeContent = true
                } else {
                    hasPageBreakAfter = true
                }
            },
            onImageEncountered = {
                if (runs.isEmpty()) imageBeforeText = true
            }
        )

        if (sawPageBreakBeforeContent && !hasPageBreakBefore && outBlocks.isNotEmpty() && outBlocks.last() !is WordBlock.PageBreak) {
            outBlocks.add(WordBlock.PageBreak)
        }

        val hasExplicitSize = styleExplicitSize != null || runs.any { it.fontSizeSp != null }
        val paragraphBlock = if (runs.isNotEmpty() || (embeddedImages.isEmpty() && !hasPageBreakAfter)) {
            WordBlock.Paragraph(
                runs = runs,
                headingLevel = headingLevel,
                alignment = alignment,
                listPrefix = listPrefix,
                indentLevel = indentLevel,
                indentLeftPt = indLeftPt,
                firstLineIndentPt = firstLinePt,
                hangingIndentPt = hangingPt,
                spaceBeforePt = spaceBeforePt,
                spaceAfterPt = spaceAfterPt,
                lineSpacingMultiplier = lineSpacing,
                tabStops = tabStops,
                hasExplicitFontSize = hasExplicitSize,
                defaultFontSizePt = styleExplicitSize
            )
        } else {
            null
        }

        val imageBlocks = embeddedImages.map { img ->
            WordBlock.Image(
                mediaId = img.relId,
                description = img.description,
                widthFraction = img.widthFraction,
                aspectRatio = img.aspectRatio,
                alignment = alignment
            )
        }

        if (imageBeforeText) {
            outBlocks.addAll(imageBlocks)
            if (paragraphBlock != null) outBlocks.add(paragraphBlock)
        } else {
            if (paragraphBlock != null) outBlocks.add(paragraphBlock)
            outBlocks.addAll(imageBlocks)
        }

        if ((hasPageBreakAfter || hasSectionBreak) && outBlocks.isNotEmpty() && outBlocks.last() !is WordBlock.PageBreak) {
            outBlocks.add(WordBlock.PageBreak)
        }
    }

    private fun resolveListPrefix(
        hasNumPr: Boolean,
        numId: String?,
        ilvl: Int,
        numbering: Map<String, Map<Int, NumLevelDef>>,
        listCounters: MutableMap<Pair<String, Int>, Int>
    ): String? {
        if (!hasNumPr || numId == "0") return null
        val def = numId?.let { numbering[it]?.get(ilvl) }
        if (def == null || def.numFmt == "bullet" || def.numFmt == "none") {
            return if (def?.numFmt == "none") null else "• "
        }
        val key = numId to ilvl
        val nextNum = (listCounters[key] ?: (def.start - 1)) + 1
        listCounters[key] = nextNum
        // In multilevel lists, advancing a higher level (e.g. ilvl=0) resets deeper levels (ilvl=1,2,...)
        listCounters.keys.removeAll { it.first == numId && it.second > ilvl }
        return when (def.numFmt) {
            "lowerLetter" -> "${('a'.code + ((nextNum - 1) % 26)).toChar()}. "
            "upperLetter" -> "${('A'.code + ((nextNum - 1) % 26)).toChar()}. "
            "lowerRoman" -> "${toRoman(nextNum).lowercase()}. "
            "upperRoman" -> "${toRoman(nextNum)}. "
            else -> "$nextNum. "
        }
    }

    private fun toRoman(num: Int): String {
        val values = intArrayOf(100, 90, 50, 40, 10, 9, 5, 4, 1)
        val symbols = arrayOf("C", "XC", "L", "XL", "X", "IX", "V", "IV", "I")
        var n = num.coerceIn(1, 399)
        val sb = StringBuilder()
        for (i in values.indices) {
            while (n >= values[i]) {
                sb.append(symbols[i])
                n -= values[i]
            }
        }
        return sb.toString()
    }

    private fun collectRunsAndImages(
        container: Element,
        runs: MutableList<TextRun>,
        embeddedImages: MutableList<ExtractedImage>,
        media: Map<String, ByteArray>,
        defaultBold: Boolean,
        defaultItalic: Boolean,
        defaultFontSize: Float?,
        defaultFontFamily: DocFontFamily,
        defaultColor: String?,
        contentWidthEmu: Float,
        fieldTracker: FieldTracker,
        onExplicitPageBreak: () -> Unit,
        onRenderedPageBreak: () -> Unit,
        onImageEncountered: () -> Unit
    ) {
        var node: Node? = container.firstChild
        while (node != null) {
            if (node is Element) {
                when (node.localTagName()) {
                    "r" -> parseRun(
                        rEl = node,
                        runs = runs,
                        embeddedImages = embeddedImages,
                        media = media,
                        defaultBold = defaultBold,
                        defaultItalic = defaultItalic,
                        defaultFontSize = defaultFontSize,
                        defaultFontFamily = defaultFontFamily,
                        defaultColor = defaultColor,
                        contentWidthEmu = contentWidthEmu,
                        fieldTracker = fieldTracker,
                        onExplicitPageBreak = onExplicitPageBreak,
                        onRenderedPageBreak = onRenderedPageBreak,
                        onImageEncountered = onImageEncountered
                    )
                    "hyperlink", "ins", "smartTag", "fldSimple" -> collectRunsAndImages(
                        node, runs, embeddedImages, media, defaultBold, defaultItalic, defaultFontSize,
                        defaultFontFamily, defaultColor, contentWidthEmu, fieldTracker,
                        onExplicitPageBreak, onRenderedPageBreak, onImageEncountered
                    )
                    "sdt" -> {
                        val content = node.firstChildElement("sdtContent")
                        if (content != null) {
                            collectRunsAndImages(
                                content, runs, embeddedImages, media, defaultBold, defaultItalic, defaultFontSize,
                                defaultFontFamily, defaultColor, contentWidthEmu, fieldTracker,
                                onExplicitPageBreak, onRenderedPageBreak, onImageEncountered
                            )
                        }
                    }
                    "AlternateContent" -> {
                        val choice = node.firstChildElement("Choice")
                        if (choice != null) {
                            collectRunsAndImages(
                                choice, runs, embeddedImages, media, defaultBold, defaultItalic, defaultFontSize,
                                defaultFontFamily, defaultColor, contentWidthEmu, fieldTracker,
                                onExplicitPageBreak, onRenderedPageBreak, onImageEncountered
                            )
                        }
                    }
                }
            }
            node = node.nextSibling
        }
    }

    private fun parseRun(
        rEl: Element,
        runs: MutableList<TextRun>,
        embeddedImages: MutableList<ExtractedImage>,
        media: Map<String, ByteArray>,
        defaultBold: Boolean,
        defaultItalic: Boolean,
        defaultFontSize: Float?,
        defaultFontFamily: DocFontFamily,
        defaultColor: String?,
        contentWidthEmu: Float,
        fieldTracker: FieldTracker,
        onExplicitPageBreak: () -> Unit,
        onRenderedPageBreak: () -> Unit,
        onImageEncountered: () -> Unit
    ) {
        val rPr = rEl.firstChildElement("rPr")
        val vanishEl = rPr?.firstChildElement("vanish")
        if (vanishEl != null && vanishEl.attrAnyNs("val") != "0" && vanishEl.attrAnyNs("val") != "false") {
            return
        }

        val bold = parseTriStateBool(rPr, "b") ?: defaultBold
        val italic = parseTriStateBool(rPr, "i") ?: defaultItalic
        val underlineVal = rPr?.firstChildElement("u")?.attrAnyNs("val")
        val underline = rPr?.firstChildElement("u") != null && underlineVal != "none"
        val strike = parseTriStateBool(rPr, "strike") ?: false
        val colorHex = parseColorHex(rPr?.firstChildElement("color")?.attrAnyNs("val")) ?: defaultColor
        val szHalfPt = rPr?.firstChildElement("sz")?.attrAnyNs("val")?.toFloatOrNull()
        val fontSizeSp = szHalfPt?.let { (it / 2f).coerceIn(8f, 48f) } ?: defaultFontSize
        val fontFamily = parseFontFamily(rPr?.firstChildElement("rFonts")) ?: defaultFontFamily

        val textSb = StringBuilder()
        var node: Node? = rEl.firstChild
        while (node != null) {
            if (node is Element) {
                when (node.localTagName()) {
                    "fldChar" -> {
                        when (node.attrAnyNs("fldCharType")) {
                            "begin" -> {
                                fieldTracker.state = 1
                                fieldTracker.instr.clear()
                                fieldTracker.token = null
                                fieldTracker.tokenEmitted = false
                            }
                            "separate" -> {
                                fieldTracker.state = 2
                                val instr = fieldTracker.instr.toString().trim().uppercase()
                                fieldTracker.token = when {
                                    instr == "PAGE" || instr.startsWith("PAGE ") -> "{{PAGE_NUMBER}}"
                                    instr == "NUMPAGES" || instr.startsWith("NUMPAGES ") -> "{{TOTAL_PAGES}}"
                                    else -> null
                                }
                            }
                            "end" -> {
                                val tok = fieldTracker.token
                                if (tok != null && !fieldTracker.tokenEmitted) {
                                    textSb.append(tok)
                                }
                                fieldTracker.state = 0
                                fieldTracker.instr.clear()
                                fieldTracker.token = null
                                fieldTracker.tokenEmitted = false
                            }
                        }
                    }
                    "instrText" -> {
                        if (fieldTracker.state == 1) {
                            fieldTracker.instr.append(node.textContent ?: "")
                        }
                    }
                    "t" -> {
                        if (fieldTracker.state == 2 && fieldTracker.token != null) {
                            if (!fieldTracker.tokenEmitted) {
                                textSb.append(fieldTracker.token)
                                fieldTracker.tokenEmitted = true
                            }
                        } else if (fieldTracker.state != 1) {
                            textSb.append(node.textContent ?: "")
                        }
                    }
                    "tab" -> textSb.append('\t')
                    "br" -> {
                        val brType = node.attrAnyNs("type")
                        if (brType == "page") onExplicitPageBreak() else textSb.append('\n')
                    }
                    "lastRenderedPageBreak" -> {
                        if (textSb.isEmpty()) onRenderedPageBreak() else onExplicitPageBreak()
                    }
                    "cr" -> textSb.append('\n')
                    "drawing", "pict" -> {
                        val beforeCount = embeddedImages.size
                        extractImagesFromDrawing(node, embeddedImages, media, contentWidthEmu)
                        if (embeddedImages.size > beforeCount) onImageEncountered()
                    }
                    "AlternateContent" -> {
                        val choice = node.firstChildElement("Choice")
                        if (choice != null) {
                            val beforeCount = embeddedImages.size
                            extractImagesFromDrawing(choice, embeddedImages, media, contentWidthEmu)
                            if (embeddedImages.size > beforeCount) onImageEncountered()
                        }
                    }
                }
            }
            node = node.nextSibling
        }

        if (textSb.isNotEmpty()) {
            runs.add(
                TextRun(
                    text = textSb.toString(),
                    bold = bold,
                    italic = italic,
                    underline = underline,
                    strikethrough = strike,
                    colorHex = colorHex,
                    fontSizeSp = fontSizeSp,
                    fontFamily = fontFamily
                )
            )
        }
    }

    private fun extractImagesFromDrawing(
        rootEl: Element,
        embeddedImages: MutableList<ExtractedImage>,
        media: Map<String, ByteArray>,
        contentWidthEmu: Float
    ) {
        var cxEmu: Float? = null
        var cyEmu: Float? = null
        var descr = ""

        fun findExtentAndBlip(el: Element) {
            when (el.localTagName()) {
                "extent" -> {
                    val cx = el.getAttribute("cx").toFloatOrNull()
                    val cy = el.getAttribute("cy").toFloatOrNull()
                    if (cx != null && cx > 0f && cxEmu == null) cxEmu = cx
                    if (cy != null && cy > 0f && cyEmu == null) cyEmu = cy
                }
                "docPr" -> {
                    val d = el.getAttribute("descr").ifBlank { el.getAttribute("name") }
                    if (d.isNotBlank() && descr.isBlank()) descr = d
                }
                "blip" -> {
                    val embed = el.attrAnyNs("embed") ?: el.attrAnyNs("link")
                    if (embed != null && media.containsKey(embed)) {
                        val widthFraction = cxEmu?.let { (it / contentWidthEmu).coerceIn(0.12f, 1f) }
                        val aspect = if (cxEmu != null && cyEmu != null && cyEmu!! > 0f) cxEmu!! / cyEmu!! else null
                        embeddedImages.add(ExtractedImage(embed, widthFraction, aspect, descr))
                    }
                }
                "imagedata" -> {
                    val rid = el.attrAnyNs("id")
                    if (rid != null && media.containsKey(rid)) {
                        embeddedImages.add(ExtractedImage(rid, null, null, descr))
                    }
                }
            }
            var child: Node? = el.firstChild
            while (child != null) {
                if (child is Element) findExtentAndBlip(child)
                child = child.nextSibling
            }
        }
        findExtentAndBlip(rootEl)
    }

    private fun parseTable(
        tblEl: Element,
        outBlocks: MutableList<WordBlock>,
        media: Map<String, ByteArray>,
        parsedStyles: ParsedStyles,
        numbering: Map<String, Map<Int, NumLevelDef>>,
        listCounters: MutableMap<Pair<String, Int>, Int>,
        contentWidthEmu: Float
    ) {
        val tblPr = tblEl.firstChildElement("tblPr")
        val bordersEl = tblPr?.firstChildElement("tblBorders")
        val hasBorders = if (bordersEl == null) {
            true
        } else {
            val borderValues = listOf("top", "bottom", "left", "right", "insideH", "insideV")
                .mapNotNull { bordersEl.firstChildElement(it)?.attrAnyNs("val") }
            if (borderValues.isEmpty()) true else borderValues.any { it != "none" && it != "nil" }
        }

        val gridCols = tblEl.firstChildElement("tblGrid")
            ?.childElements("gridCol")
            ?.mapNotNull { it.attrAnyNs("w")?.toFloatOrNull()?.takeIf { w -> w > 0f } }
            .orEmpty()
        val totalGridW = gridCols.sum()
        val colFractions = if (totalGridW > 0f) gridCols.map { it / totalGridW } else emptyList()

        val rows = ArrayList<List<List<WordBlock.Paragraph>>>()
        for (tr in tblEl.childElements("tr")) {
            val cells = ArrayList<List<WordBlock.Paragraph>>()
            for (tc in tr.childElements("tc")) {
                val cellBlocks = ArrayList<WordBlock>()
                parseBodyChildren(tc, cellBlocks, media, parsedStyles, numbering, listCounters, contentWidthEmu)
                val cellParagraphs = cellBlocks.filterIsInstance<WordBlock.Paragraph>()
                cells.add(cellParagraphs.ifEmpty { listOf(WordBlock.Paragraph(emptyList())) })
            }
            if (cells.isNotEmpty()) rows.add(cells)
        }
        if (rows.isNotEmpty()) {
            outBlocks.add(WordBlock.Table(rows = rows, hasBorders = hasBorders, colWeightFractions = colFractions))
        }
    }

    private fun parseTabStops(tabsEl: Element?): List<TabStop> {
        if (tabsEl == null) return emptyList()
        return tabsEl.childElements("tab").mapNotNull { tabEl ->
            val valAttr = tabEl.attrAnyNs("val")
            if (valAttr == "clear") return@mapNotNull null
            val align = when (valAttr) {
                "right" -> TabAlign.RIGHT
                "center" -> TabAlign.CENTER
                else -> TabAlign.LEFT
            }
            val leader = when (tabEl.attrAnyNs("leader")) {
                "dot" -> TabLeader.DOT
                "hyphen" -> TabLeader.HYPHEN
                "underscore" -> TabLeader.UNDERSCORE
                else -> TabLeader.NONE
            }
            val posPt = tabEl.attrAnyNs("pos")?.toFloatOrNull()?.div(20f) ?: 450f
            TabStop(posPt = posPt, align = align, leader = leader)
        }
    }

    private fun parseTriStateBool(rPr: Element?, tag: String): Boolean? {
        val el = rPr?.firstChildElement(tag) ?: return null
        val v = el.attrAnyNs("val")
        return v != "0" && !v.equals("false", ignoreCase = true)
    }

    private fun parseSpacing(spacingEl: Element?): SpacingDef {
        if (spacingEl == null) return SpacingDef()
        val beforePt = spacingEl.attrAnyNs("before")?.toFloatOrNull()?.div(20f)?.coerceIn(0f, 60f)
        val afterPt = spacingEl.attrAnyNs("after")?.toFloatOrNull()?.div(20f)?.coerceIn(0f, 60f)
        val lineVal = spacingEl.attrAnyNs("line")?.toFloatOrNull()
        val lineRule = spacingEl.attrAnyNs("lineRule") ?: "auto"
        val mult = if (lineVal != null && lineRule == "auto") {
            (lineVal / 240f).coerceIn(1.0f, 2.5f)
        } else {
            null
        }
        return SpacingDef(beforePt, afterPt, mult)
    }

    private fun parseFontFamily(rFonts: Element?): DocFontFamily? {
        if (rFonts == null) return null
        val name = (rFonts.attrAnyNs("ascii") ?: rFonts.attrAnyNs("hAnsi") ?: rFonts.attrAnyNs("cs"))
            ?.lowercase() ?: return null
        return when {
            name.contains("times") || name.contains("serif") || name.contains("georgia") ||
                name.contains("cambria") || name.contains("garamond") || name.contains("palatino") ||
                name.contains("book antiqua") -> DocFontFamily.SERIF
            name.contains("courier") || name.contains("consolas") || name.contains("mono") -> DocFontFamily.MONO
            name.contains("calibri") || name.contains("arial") || name.contains("segoe") ||
                name.contains("helvetica") || name.contains("sans") || name.contains("roboto") ||
                name.contains("tahoma") || name.contains("verdana") -> DocFontFamily.SANS
            else -> null
        }
    }

    private fun parseColorHex(raw: String?): String? {
        if (raw == null || raw.equals("auto", ignoreCase = true)) return null
        val clean = raw.removePrefix("#")
        return if (clean.length == 6 && clean.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
            "#$clean"
        } else {
            null
        }
    }

    private fun parseHeadingLevel(styleVal: String?): Int {
        if (styleVal == null) return 0
        if (styleVal.equals("Title", ignoreCase = true)) return 1
        if (styleVal.equals("Subtitle", ignoreCase = true)) return 2
        val match = Regex("(?:Heading|heading)\\s*(\\d+)", RegexOption.IGNORE_CASE).find(styleVal)
        return match?.groupValues?.getOrNull(1)?.toIntOrNull()?.coerceIn(1, 6) ?: 0
    }

    private fun parseAlignment(jc: String?): TextAlignMode = when (jc?.lowercase()) {
        "center" -> TextAlignMode.CENTER
        "right", "end" -> TextAlignMode.RIGHT
        "both", "distribute" -> TextAlignMode.JUSTIFY
        else -> TextAlignMode.LEFT
    }

    private fun isImagePath(path: String): Boolean {
        val lower = path.lowercase()
        return lower.endsWith(".png") || lower.endsWith(".jpg") ||
            lower.endsWith(".jpeg") || lower.endsWith(".webp") || lower.endsWith(".gif")
    }
}
