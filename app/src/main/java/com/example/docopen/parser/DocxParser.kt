package com.example.docopen.parser

import com.example.docopen.model.DocFontFamily
import com.example.docopen.model.DocumentType
import com.example.docopen.model.PageNumberFormat
import com.example.docopen.model.ParsedDocument
import com.example.docopen.model.TabAlign
import com.example.docopen.model.TabLeader
import com.example.docopen.model.TabStop
import com.example.docopen.model.TextAlignMode
import com.example.docopen.model.TextRun
import com.example.docopen.model.WordBlock
import com.example.docopen.model.WordPageSettings
import com.example.docopen.model.WordSection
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
        val underline: Boolean? = null,
        val allCaps: Boolean? = null,
        val fontSizeSp: Float? = null,
        val fontFamily: DocFontFamily? = null,
        val colorHex: String? = null,
        val alignment: TextAlignMode? = null,
        val spacing: SpacingDef = SpacingDef(),
        val numId: String? = null,
        val ilvl: Int? = null,
        val indentLeftPt: Float? = null,
        val firstLineIndentPt: Float? = null,
        val hangingIndentPt: Float? = null,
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
        val lvlText: String? = null,
        val indentLeftPt: Float? = null,
        val hangingPt: Float? = null
    )

    private data class ExtractedImage(
        val relId: String,
        val widthFraction: Float?,
        val aspectRatio: Float?,
        val description: String,
        /** Perataan dari posisi gambar anchored (wp:positionH), menimpa perataan paragraf. */
        val alignmentOverride: TextAlignMode? = null,
        val spaceBeforePt: Float = 0f
    )

    private data class SectProps(
        val pageSettings: WordPageSettings,
        val defaultHeaderRelId: String?,
        val defaultFooterRelId: String?
    )

    private data class SectInfo(
        val pageSettings: WordPageSettings,
        val headerDefault: String?,
        val footerDefault: String?,
        val headerFirst: String?,
        val footerFirst: String?,
        val titlePg: Boolean,
        val pageNumberFormat: PageNumberFormat,
        val pageNumberStart: Int?
    )

    private class FieldTracker {
        var state = 0 // 0=none, 1=instr, 2=result
        val instr = StringBuilder()
        var token: String? = null
        var tokenEmitted = false
        /** Paragraf TOC / Daftar Gambar: style karakter Hyperlink tidak ditampilkan biru bergaris. */
        var suppressHyperlinkStyle = false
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

        // Parse body anak per anak agar batas section (w:pPr/w:sectPr) tercatat sebagai indeks blok.
        val blocks = ArrayList<WordBlock>()
        val sectionStarts = arrayListOf(0)
        val sectPrsInOrder = ArrayList<Element>()
        var pendingAnchorClearancePt = 0f
        var bodyNode: Node? = body.firstChild
        while (bodyNode != null) {
            if (bodyNode is Element && bodyNode.localTagName() != "sectPr") {
                val beforeSize = blocks.size
                parseBodyNode(bodyNode, blocks, media, parsedStyles, numbering, listCounters, contentWidthEmu)
                val paraSect = if (bodyNode.localTagName() == "p") {
                    bodyNode.firstChildElement("pPr")?.firstChildElement("sectPr")
                } else {
                    null
                }
                val added = blocks.subList(beforeSize, blocks.size)
                if (pendingAnchorClearancePt >= 10f &&
                    paraSect == null &&
                    added.size == 1 &&
                    added[0] is WordBlock.Paragraph
                ) {
                    val emptyP = added[0] as WordBlock.Paragraph
                    if (emptyP.runs.isEmpty() && emptyP.listPrefix.isNullOrEmpty()) {
                        val lineH = ((emptyP.defaultFontSizePt ?: sectProps.pageSettings.defaultFontSizePt) *
                            emptyP.lineSpacingMultiplier + emptyP.spaceBeforePt + emptyP.spaceAfterPt).coerceAtLeast(12f)
                        blocks.removeAt(beforeSize)
                        pendingAnchorClearancePt = (pendingAnchorClearancePt - lineH).coerceAtLeast(0f)
                    } else {
                        pendingAnchorClearancePt = 0f
                    }
                } else {
                    val anchorImg = added.filterIsInstance<WordBlock.Image>()
                        .maxByOrNull { it.spaceBeforePt }
                    pendingAnchorClearancePt = if (anchorImg != null && anchorImg.spaceBeforePt >= 14f &&
                        added.none { it is WordBlock.Paragraph && it.runs.isNotEmpty() }
                    ) {
                        (anchorImg.spaceBeforePt - 16f).coerceAtLeast(0f)
                    } else {
                        0f
                    }
                }
                if (paraSect != null) {
                    sectPrsInOrder.add(paraSect)
                    sectionStarts.add(blocks.size)
                }
            }
            bodyNode = bodyNode.nextSibling
        }
        body.firstChildElement("sectPr")?.let { sectPrsInOrder.add(it) }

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

        val sections = buildSections(
            sectPrsInOrder = sectPrsInOrder,
            sectionStarts = sectionStarts,
            parsedStyles = parsedStyles,
            rels = rels,
            entries = entries,
            media = media,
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
            footerBlocks = footerBlocks,
            sections = sections
        )
    }

    /**
     * Membangun daftar section: format/awal nomor halaman (w:pgNumType), w:titlePg, ukuran halaman,
     * serta header/footer per section. Referensi header/footer yang tidak ditulis diwarisi dari
     * section sebelumnya (sesuai perilaku Word).
     */
    private fun buildSections(
        sectPrsInOrder: List<Element>,
        sectionStarts: List<Int>,
        parsedStyles: ParsedStyles,
        rels: Map<String, String>,
        entries: Map<String, ByteArray>,
        media: MutableMap<String, ByteArray>,
        numbering: Map<String, Map<Int, NumLevelDef>>,
        contentWidthEmu: Float
    ): List<WordSection> {
        if (sectPrsInOrder.isEmpty()) return emptyList()
        val normalStyle = parsedStyles.defaultParagraphStyleId?.let { parsedStyles.styles[it] }
        val defaultFont = normalStyle?.fontFamily ?: parsedStyles.docDefaults.fontFamily ?: DocFontFamily.DEFAULT
        val defaultSize = normalStyle?.fontSizeSp ?: parsedStyles.docDefaults.fontSizeSp ?: 11f

        val hfCache = HashMap<String, List<WordBlock>>()
        fun hf(relId: String?): List<WordBlock> {
            if (relId == null) return emptyList()
            return hfCache.getOrPut(relId) {
                parseHeaderFooter(relId, rels, entries, media, parsedStyles, numbering, contentWidthEmu)
            }
        }

        var hDef: String? = null
        var fDef: String? = null
        var hFirst: String? = null
        var fFirst: String? = null
        val result = ArrayList<WordSection>()
        for (i in sectionStarts.indices) {
            val sectEl = sectPrsInOrder.getOrNull(i) ?: sectPrsInOrder.last()
            val info = parseSectInfo(sectEl, defaultFont, defaultSize)
            hDef = info.headerDefault ?: hDef
            fDef = info.footerDefault ?: fDef
            hFirst = info.headerFirst ?: hFirst
            fFirst = info.footerFirst ?: fFirst
            result.add(
                WordSection(
                    startBlockIndex = sectionStarts[i],
                    pageSettings = info.pageSettings,
                    pageNumberFormat = info.pageNumberFormat,
                    startPageNumber = info.pageNumberStart,
                    suppressFirstPageHeaderFooter = info.titlePg,
                    headerBlocks = hf(hDef),
                    footerBlocks = hf(fDef),
                    firstPageHeaderBlocks = hf(hFirst),
                    firstPageFooterBlocks = hf(fFirst)
                )
            )
        }
        return result
    }

    private fun parseSectInfo(sectPr: Element?, defaultFont: DocFontFamily, defaultSize: Float): SectInfo {
        val pgSz = sectPr?.firstChildElement("pgSz")
        val pgMar = sectPr?.firstChildElement("pgMar")
        val pageSettings = WordPageSettings(
            pageWidthPt = pgSz?.attrAnyNs("w")?.toFloatOrNull()?.div(20f)?.coerceIn(300f, 1200f) ?: 595f,
            pageHeightPt = pgSz?.attrAnyNs("h")?.toFloatOrNull()?.div(20f)?.coerceIn(300f, 1800f) ?: 842f,
            marginTopPt = pgMar?.attrAnyNs("top")?.toFloatOrNull()?.div(20f)?.coerceIn(12f, 180f) ?: 72f,
            marginBottomPt = pgMar?.attrAnyNs("bottom")?.toFloatOrNull()?.div(20f)?.coerceIn(12f, 180f) ?: 72f,
            marginLeftPt = pgMar?.attrAnyNs("left")?.toFloatOrNull()?.div(20f)?.coerceIn(12f, 180f) ?: 72f,
            marginRightPt = pgMar?.attrAnyNs("right")?.toFloatOrNull()?.div(20f)?.coerceIn(12f, 180f) ?: 72f,
            defaultFontFamily = defaultFont,
            defaultFontSizePt = defaultSize
        )
        fun ref(tag: String, type: String): String? = sectPr?.childElements(tag)
            ?.firstOrNull { (it.attrAnyNs("type") ?: "default") == type }
            ?.attrAnyNs("id")
        val titlePgEl = sectPr?.firstChildElement("titlePg")
        val titlePg = titlePgEl != null && titlePgEl.attrAnyNs("val").let { it != "0" && it != "false" }
        val pgNumType = sectPr?.firstChildElement("pgNumType")
        val fmt = when (pgNumType?.attrAnyNs("fmt")) {
            "lowerRoman" -> PageNumberFormat.LOWER_ROMAN
            "upperRoman" -> PageNumberFormat.UPPER_ROMAN
            "lowerLetter" -> PageNumberFormat.LOWER_LETTER
            "upperLetter" -> PageNumberFormat.UPPER_LETTER
            else -> PageNumberFormat.DECIMAL
        }
        return SectInfo(
            pageSettings = pageSettings,
            headerDefault = ref("headerReference", "default"),
            footerDefault = ref("footerReference", "default"),
            headerFirst = ref("headerReference", "first"),
            footerFirst = ref("footerReference", "first"),
            titlePg = titlePg,
            pageNumberFormat = fmt,
            pageNumberStart = pgNumType?.attrAnyNs("start")?.toIntOrNull()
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
            underline = defRPr?.firstChildElement("u")?.let { it.attrAnyNs("val") != "none" },
            allCaps = parseTriStateBool(defRPr, "caps"),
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
            val underline = rPr?.firstChildElement("u")?.let { it.attrAnyNs("val") != "none" }
            val allCaps = parseTriStateBool(rPr, "caps")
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
            val hanging = indEl?.attrAnyNs("hanging")?.toFloatOrNull()?.div(20f)?.coerceIn(0f, 90f)
            val tabs = parseTabStops(pPr?.firstChildElement("tabs"))

            rawStyles[styleId] = StyleDef(
                basedOn = basedOn,
                headingLevel = headingLevel,
                bold = bold,
                italic = italic,
                underline = underline,
                allCaps = allCaps,
                fontSizeSp = sz,
                fontFamily = fontFamily,
                colorHex = color,
                alignment = alignment,
                spacing = spacing,
                numId = numId,
                ilvl = ilvl,
                indentLeftPt = indLeft,
                firstLineIndentPt = firstLine,
                hangingIndentPt = hanging,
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
                    underline = raw.underline ?: parent.underline,
                    allCaps = raw.allCaps ?: parent.allCaps,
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
                    firstLineIndentPt = raw.firstLineIndentPt ?: if (raw.hangingIndentPt != null) null else parent.firstLineIndentPt,
                    hangingIndentPt = raw.hangingIndentPt ?: if (raw.firstLineIndentPt != null) null else parent.hangingIndentPt,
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
                val lvlText = lvlEl.firstChildElement("lvlText")?.attrAnyNs("val")
                val lvlInd = lvlEl.firstChildElement("pPr")?.firstChildElement("ind")
                val lvlLeft = lvlInd?.attrAnyNs("left")?.toFloatOrNull()?.div(20f)?.coerceIn(0f, 180f)
                val lvlHanging = lvlInd?.attrAnyNs("hanging")?.toFloatOrNull()?.div(20f)?.coerceIn(0f, 90f)
                lvls[ilvl] = NumLevelDef(fmt, start, lvlText, lvlLeft, lvlHanging)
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
                parseBodyNode(node, outBlocks, media, parsedStyles, numbering, listCounters, contentWidthEmu)
            }
            node = node.nextSibling
        }
    }

    private fun parseBodyNode(
        node: Element,
        outBlocks: MutableList<WordBlock>,
        media: Map<String, ByteArray>,
        parsedStyles: ParsedStyles,
        numbering: Map<String, Map<Int, NumLevelDef>>,
        listCounters: MutableMap<Pair<String, Int>, Int>,
        contentWidthEmu: Float
    ) {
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
        val defaultCaps = parseTriStateBool(pRPr, "caps")
            ?: styleDef?.allCaps ?: normalStyle?.allCaps ?: docDef.allCaps ?: false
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
        val explicitHanging = indEl?.attrAnyNs("hanging")?.toFloatOrNull()?.div(20f)?.coerceIn(0f, 90f)
        val explicitFirstLine = indEl?.attrAnyNs("firstLine")?.toFloatOrNull()?.div(20f)?.coerceIn(0f, 140f)
        val firstLinePt = explicitFirstLine
            ?: (if (explicitHanging != null) 0f else styleDef?.firstLineIndentPt ?: 0f)
        // Prioritas Word: paragraf langsung > numbering > style. firstLine eksplisit membatalkan hanging style.
        val hangingPt = explicitHanging ?: when {
            listPrefix != null -> numDef?.hangingPt ?: styleDef?.hangingIndentPt ?: 14f
            explicitFirstLine != null -> 0f
            else -> styleDef?.hangingIndentPt ?: 0f
        }
        val indentLevel = if (indLeftPt > 0f) 0 else ilvl

        val tabStops = parseTabStops(pPr?.firstChildElement("tabs")).ifEmpty { styleDef?.tabStops.orEmpty() }

        val pageBreakBeforeEl = pPr?.firstChildElement("pageBreakBefore")
        val hasPageBreakBefore = pageBreakBeforeEl != null &&
            pageBreakBeforeEl.attrAnyNs("val") != "0" &&
            pageBreakBeforeEl.attrAnyNs("val") != "false"
        if (hasPageBreakBefore && outBlocks.isNotEmpty() && outBlocks.last() !is WordBlock.PageBreak) {
            outBlocks.add(WordBlock.PageBreak)
        }
        val sectPrEl = pPr?.firstChildElement("sectPr")
        val sectType = sectPrEl?.firstChildElement("type")?.attrAnyNs("val")?.lowercase()
        val hasSectionBreak = sectPrEl != null && sectType != "continuous"

        val runs = ArrayList<TextRun>()
        val embeddedImages = ArrayList<ExtractedImage>()
        var hasPageBreakAfter = false
        var sawPageBreakBeforeContent = false
        var imageBeforeText = false
        val fieldTracker = FieldTracker().apply {
            suppressHyperlinkStyle = isTocStyle(styleVal)
        }

        collectRunsAndImages(
            container = pEl,
            runs = runs,
            embeddedImages = embeddedImages,
            media = media,
            parsedStyles = parsedStyles,
            defaultBold = defaultBold,
            defaultItalic = defaultItalic,
            defaultCaps = defaultCaps,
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
                alignment = img.alignmentOverride ?: alignment,
                spaceBeforePt = img.spaceBeforePt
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
        val levels = numId?.let { numbering[it] }
        val def = levels?.get(ilvl)
        if (def == null || def.numFmt == "bullet" || def.numFmt == "none") {
            return if (def?.numFmt == "none") null else "• "
        }
        val key = numId to ilvl
        val nextNum = (listCounters[key] ?: (def.start - 1)) + 1
        listCounters[key] = nextNum
        // In multilevel lists, advancing a higher level (e.g. ilvl=0) resets deeper levels (ilvl=1,2,...)
        listCounters.keys.removeAll { it.first == numId && it.second > ilvl }

        val pattern = def.lvlText
        if (!pattern.isNullOrBlank() && pattern.contains('%')) {
            val formatted = Regex("%([1-9])").replace(pattern) { match ->
                val refLvl = (match.groupValues[1].toIntOrNull() ?: 1) - 1
                val refDef = levels[refLvl]
                val refVal = listCounters[numId to refLvl] ?: (refDef?.start ?: 1)
                formatSingleListNumber(refVal, refDef?.numFmt ?: "decimal")
            }
            return if (formatted.endsWith(" ")) formatted else "$formatted "
        }

        return "${formatSingleListNumber(nextNum, def.numFmt)}. "
    }

    private fun formatSingleListNumber(value: Int, numFmt: String): String = when (numFmt) {
        "lowerLetter" -> ('a'.code + ((value - 1).coerceAtLeast(0) % 26)).toChar().toString()
        "upperLetter" -> ('A'.code + ((value - 1).coerceAtLeast(0) % 26)).toChar().toString()
        "lowerRoman" -> toRoman(value).lowercase()
        "upperRoman" -> toRoman(value)
        else -> value.toString()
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
        parsedStyles: ParsedStyles,
        defaultBold: Boolean,
        defaultItalic: Boolean,
        defaultCaps: Boolean,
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
                        parsedStyles = parsedStyles,
                        defaultBold = defaultBold,
                        defaultItalic = defaultItalic,
                        defaultCaps = defaultCaps,
                        defaultFontSize = defaultFontSize,
                        defaultFontFamily = defaultFontFamily,
                        defaultColor = defaultColor,
                        contentWidthEmu = contentWidthEmu,
                        fieldTracker = fieldTracker,
                        onExplicitPageBreak = onExplicitPageBreak,
                        onRenderedPageBreak = onRenderedPageBreak,
                        onImageEncountered = onImageEncountered
                    )
                    "hyperlink" -> {
                        val prevSuppress = fieldTracker.suppressHyperlinkStyle
                        val anchor = node.attrAnyNs("anchor")
                        if (anchor?.startsWith("_Toc", ignoreCase = true) == true || hasDescendantElement(node, "webHidden")) {
                            fieldTracker.suppressHyperlinkStyle = true
                        }
                        collectRunsAndImages(
                            node, runs, embeddedImages, media, parsedStyles, defaultBold, defaultItalic, defaultCaps,
                            defaultFontSize, defaultFontFamily, defaultColor, contentWidthEmu, fieldTracker,
                            onExplicitPageBreak, onRenderedPageBreak, onImageEncountered
                        )
                        fieldTracker.suppressHyperlinkStyle = prevSuppress
                    }
                    "ins", "smartTag", "fldSimple" -> collectRunsAndImages(
                        node, runs, embeddedImages, media, parsedStyles, defaultBold, defaultItalic, defaultCaps,
                        defaultFontSize, defaultFontFamily, defaultColor, contentWidthEmu, fieldTracker,
                        onExplicitPageBreak, onRenderedPageBreak, onImageEncountered
                    )
                    "sdt" -> {
                        val content = node.firstChildElement("sdtContent")
                        if (content != null) {
                            collectRunsAndImages(
                                content, runs, embeddedImages, media, parsedStyles, defaultBold, defaultItalic, defaultCaps,
                                defaultFontSize, defaultFontFamily, defaultColor, contentWidthEmu, fieldTracker,
                                onExplicitPageBreak, onRenderedPageBreak, onImageEncountered
                            )
                        }
                    }
                    "AlternateContent" -> {
                        val choice = node.firstChildElement("Choice")
                        if (choice != null) {
                            collectRunsAndImages(
                                choice, runs, embeddedImages, media, parsedStyles, defaultBold, defaultItalic, defaultCaps,
                                defaultFontSize, defaultFontFamily, defaultColor, contentWidthEmu, fieldTracker,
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
        parsedStyles: ParsedStyles,
        defaultBold: Boolean,
        defaultItalic: Boolean,
        defaultCaps: Boolean,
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

        val rStyleId = rPr?.firstChildElement("rStyle")?.attrAnyNs("val")
        val hasWebHidden = rPr?.firstChildElement("webHidden") != null
        val ignoreHyperlinkCharStyle = (fieldTracker.suppressHyperlinkStyle || hasWebHidden) &&
            rStyleId != null && (rStyleId.equals("Hyperlink", ignoreCase = true) ||
            rStyleId.equals("FollowedHyperlink", ignoreCase = true))
        val charStyle = if (ignoreHyperlinkCharStyle) null else rStyleId?.let { parsedStyles.styles[it] }
        val bold = parseTriStateBool(rPr, "b") ?: charStyle?.bold ?: defaultBold
        val italic = parseTriStateBool(rPr, "i") ?: charStyle?.italic ?: defaultItalic
        val allCaps = parseTriStateBool(rPr, "caps") ?: charStyle?.allCaps ?: defaultCaps
        val underlineEl = rPr?.firstChildElement("u")
        val underline = if (underlineEl != null) {
            underlineEl.attrAnyNs("val") != "none"
        } else {
            charStyle?.underline ?: false
        }
        val strike = parseTriStateBool(rPr, "strike") ?: false
        val colorHex = parseColorHex(rPr?.firstChildElement("color")?.attrAnyNs("val"))
            ?: charStyle?.colorHex ?: defaultColor
        val szHalfPt = rPr?.firstChildElement("sz")?.attrAnyNs("val")?.toFloatOrNull()
        val fontSizeSp = szHalfPt?.let { (it / 2f).coerceIn(8f, 48f) }
            ?: charStyle?.fontSizeSp ?: defaultFontSize
        val fontFamily = parseFontFamily(rPr?.firstChildElement("rFonts"))
            ?: charStyle?.fontFamily ?: defaultFontFamily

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
            val rawStr = textSb.toString()
            val finalStr = if (allCaps) rawStr.uppercase(java.util.Locale.ROOT) else rawStr
            runs.add(
                TextRun(
                    text = finalStr,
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
        var anchorAlignText: String? = null
        var anchorPosHOffsetEmu: Float? = null
        var anchorPosHRelFrom: String? = null
        var anchorSpaceBeforePt = 0f

        fun resolveAnchorAlignment(): TextAlignMode? {
            return when (anchorAlignText) {
                "center" -> TextAlignMode.CENTER
                "right", "outside" -> TextAlignMode.RIGHT
                "left", "inside" -> TextAlignMode.LEFT
                else -> {
                    val posH = anchorPosHOffsetEmu
                    val width = cxEmu
                    if (posH != null && width != null && contentWidthEmu > 0f &&
                        (anchorPosHRelFrom == "column" || anchorPosHRelFrom == "margin")
                    ) {
                        val centerRatio = (posH + width / 2f) / contentWidthEmu
                        when {
                            centerRatio in 0.38f..0.62f -> TextAlignMode.CENTER
                            posH > contentWidthEmu * 0.45f -> TextAlignMode.RIGHT
                            else -> null
                        }
                    } else {
                        null
                    }
                }
            }
        }

        fun findExtentAndBlip(el: Element) {
            when (el.localTagName()) {
                "anchor" -> {
                    val posH = el.firstChildElement("positionH")
                    if (posH != null) {
                        anchorPosHRelFrom = posH.attrAnyNs("relativeFrom")?.lowercase()
                        anchorAlignText = posH.firstChildElement("align")?.textContent?.trim()?.lowercase()
                        anchorPosHOffsetEmu = posH.firstChildElement("posOffset")?.textContent?.trim()?.toFloatOrNull()
                    }
                    val behindDoc = el.attrAnyNs("behindDoc").let { it == "1" || it.equals("true", ignoreCase = true) }
                    val posV = el.firstChildElement("positionV")
                    if (!behindDoc && posV != null) {
                        val relV = posV.attrAnyNs("relativeFrom")?.lowercase()
                        val offsetV = posV.firstChildElement("posOffset")?.textContent?.trim()?.toFloatOrNull()
                        if ((relV == "paragraph" || relV == "line") && offsetV != null && offsetV > 0f) {
                            anchorSpaceBeforePt = (offsetV / EMU_PER_POINT).coerceIn(0f, 140f)
                        }
                    }
                }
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
                        embeddedImages.add(
                            ExtractedImage(
                                relId = embed,
                                widthFraction = widthFraction,
                                aspectRatio = aspect,
                                description = descr,
                                alignmentOverride = resolveAnchorAlignment(),
                                spaceBeforePt = anchorSpaceBeforePt
                            )
                        )
                    }
                }
                "imagedata" -> {
                    val rid = el.attrAnyNs("id")
                    if (rid != null && media.containsKey(rid)) {
                        embeddedImages.add(
                            ExtractedImage(
                                relId = rid,
                                widthFraction = null,
                                aspectRatio = null,
                                description = descr,
                                alignmentOverride = resolveAnchorAlignment(),
                                spaceBeforePt = anchorSpaceBeforePt
                            )
                        )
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

    private fun isTocStyle(styleVal: String?): Boolean {
        if (styleVal.isNullOrBlank()) return false
        return styleVal.startsWith("TOC", ignoreCase = true) ||
            styleVal.equals("TableofFigures", ignoreCase = true) ||
            styleVal.equals("TableofAuthorities", ignoreCase = true)
    }

    private fun hasDescendantElement(root: Element, localName: String): Boolean {
        var child: Node? = root.firstChild
        while (child != null) {
            if (child is Element) {
                if (child.localTagName() == localName || hasDescendantElement(child, localName)) {
                    return true
                }
            }
            child = child.nextSibling
        }
        return false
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

        val tblShdHex = parseShadingFill(tblPr?.firstChildElement("shd"))
        val rows = ArrayList<List<List<WordBlock.Paragraph>>>()
        val rowColSpans = ArrayList<List<Int>>()
        val rowShadings = ArrayList<List<String?>>()
        val deferredImages = ArrayList<WordBlock.Image>()
        for (tr in tblEl.childElements("tr")) {
            val trShdHex = parseShadingFill(tr.firstChildElement("trPr")?.firstChildElement("shd"))
            val cells = ArrayList<List<WordBlock.Paragraph>>()
            val spans = ArrayList<Int>()
            val shadings = ArrayList<String?>()
            for (tc in tr.childElements("tc")) {
                val tcPr = tc.firstChildElement("tcPr")
                val span = tcPr?.firstChildElement("gridSpan")?.attrAnyNs("val")
                    ?.toIntOrNull()?.coerceIn(1, 64) ?: 1
                val cellShd = parseShadingFill(tcPr?.firstChildElement("shd")) ?: trShdHex ?: tblShdHex
                val vMergeEl = tcPr?.firstChildElement("vMerge")
                val isVMergeContinue = vMergeEl != null && vMergeEl.attrAnyNs("val") != "restart"

                if (isVMergeContinue) {
                    cells.add(listOf(WordBlock.Paragraph(emptyList())))
                    spans.add(span)
                    shadings.add(cellShd)
                    continue
                }

                val cellBlocks = ArrayList<WordBlock>()
                parseBodyChildren(tc, cellBlocks, media, parsedStyles, numbering, listCounters, contentWidthEmu)
                val cellParagraphs = ArrayList<WordBlock.Paragraph>()
                for (cb in cellBlocks) {
                    when (cb) {
                        is WordBlock.Paragraph -> cellParagraphs.add(cb)
                        is WordBlock.Image -> deferredImages.add(cb)
                        is WordBlock.Table -> {
                            cb.rows.forEach { r ->
                                val joined = r.joinToString(" | ") { cell -> cell.joinToString(" ") { it.plainText }.trim() }.trim()
                                if (joined.isNotEmpty()) {
                                    cellParagraphs.add(WordBlock.Paragraph(listOf(TextRun(joined))))
                                }
                            }
                        }
                        WordBlock.PageBreak -> Unit
                    }
                }
                cells.add(cellParagraphs.ifEmpty { listOf(WordBlock.Paragraph(emptyList())) })
                spans.add(span)
                shadings.add(cellShd)
            }
            if (cells.isNotEmpty()) {
                rows.add(cells)
                rowColSpans.add(spans)
                rowShadings.add(shadings)
            }
        }
        if (rows.isNotEmpty()) {
            val hasMergedSpans = rowColSpans.any { r -> r.any { it > 1 } }
            val hasCellShading = rowShadings.any { r -> r.any { it != null } }
            outBlocks.add(
                WordBlock.Table(
                    rows = rows,
                    hasBorders = hasBorders,
                    colWeightFractions = colFractions,
                    cellColSpans = if (hasMergedSpans) rowColSpans else emptyList(),
                    cellShadingHex = if (hasCellShading) rowShadings else emptyList()
                )
            )
        }
        outBlocks.addAll(deferredImages)
    }

    private fun parseShadingFill(shdEl: Element?): String? {
        if (shdEl == null) return null
        val fillHex = parseColorHex(shdEl.attrAnyNs("fill"))
        if (fillHex != null && !fillHex.equals("#FFFFFF", ignoreCase = true)) {
            return fillHex
        }
        val shdVal = shdEl.attrAnyNs("val")?.lowercase()
        if (shdVal == "solid") {
            val colorHex = parseColorHex(shdEl.attrAnyNs("color"))
            if (colorHex != null && !colorHex.equals("#FFFFFF", ignoreCase = true)) {
                return colorHex
            }
        }
        return null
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
