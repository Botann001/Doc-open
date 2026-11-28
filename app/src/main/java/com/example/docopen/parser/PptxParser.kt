package com.example.docopen.parser

import com.example.docopen.model.DocFontFamily
import com.example.docopen.model.DocumentType
import com.example.docopen.model.ParsedDocument
import com.example.docopen.model.SlideData
import com.example.docopen.model.SlideElement
import com.example.docopen.model.SlideShapeKind
import com.example.docopen.model.TextAlignMode
import com.example.docopen.model.TextRun
import com.example.docopen.model.VerticalAlignMode
import com.example.docopen.model.WordBlock
import org.w3c.dom.Element
import org.w3c.dom.Node
import kotlin.math.roundToInt

object PptxParser {

    private const val EMU_PER_PT = 12_700f

    private data class Transform2D(
        val offsetX: Float = 0f,
        val offsetY: Float = 0f,
        val scaleX: Float = 1f,
        val scaleY: Float = 1f
    ) {
        fun mapBounds(x: Float, y: Float, w: Float, h: Float): Quad = Quad(
            l = offsetX + x * scaleX,
            t = offsetY + y * scaleY,
            w = w * scaleX,
            h = h * scaleY
        )

        fun childTransform(ox: Float, oy: Float, ex: Float, ey: Float, cox: Float, coy: Float, cex: Float, cey: Float): Transform2D {
            val sx = if (cex > 0f) (ex / cex) * scaleX else scaleX
            val sy = if (cey > 0f) (ey / cey) * scaleY else scaleY
            return Transform2D(
                offsetX = offsetX + (ox - cox * (if (cex > 0f) ex / cex else 1f)) * scaleX,
                offsetY = offsetY + (oy - coy * (if (cey > 0f) ey / cey else 1f)) * scaleY,
                scaleX = sx,
                scaleY = sy
            )
        }
    }

    private data class Quad(val l: Float?, val t: Float?, val w: Float?, val h: Float?)

    private data class RunStyle(
        val bold: Boolean? = null,
        val italic: Boolean? = null,
        val underline: Boolean? = null,
        val strikethrough: Boolean? = null,
        val fontSizeSp: Float? = null,
        val colorHex: String? = null,
        val fontFamily: DocFontFamily? = null
    ) {
        fun mergeOver(base: RunStyle?): RunStyle {
            if (base == null) return this
            return RunStyle(
                bold = bold ?: base.bold,
                italic = italic ?: base.italic,
                underline = underline ?: base.underline,
                strikethrough = strikethrough ?: base.strikethrough,
                fontSizeSp = fontSizeSp ?: base.fontSizeSp,
                colorHex = colorHex ?: base.colorHex,
                fontFamily = fontFamily ?: base.fontFamily
            )
        }
    }

    private data class LevelStyle(
        val alignment: TextAlignMode? = null,
        val runStyle: RunStyle = RunStyle()
    )

    private data class PlaceholderTemplate(
        val bounds: Quad?,
        val levelStyles: Map<Int, LevelStyle>
    )

    private data class MasterData(
        val clrMap: Map<String, String>,
        val bgHex: String?,
        val placeholders: Map<String, PlaceholderTemplate>,
        val titleStyles: Map<Int, LevelStyle>,
        val bodyStyles: Map<Int, LevelStyle>,
        val otherStyles: Map<Int, LevelStyle>
    )

    private data class LayoutData(
        val masterPath: String?,
        val bgHex: String?,
        val placeholders: Map<String, PlaceholderTemplate>
    )

    fun parse(fileName: String, bytes: ByteArray): ParsedDocument.Presentation {
        val entries = ZipXmlHelper.unzipAll(bytes)
        val presBytes = entries["ppt/presentation.xml"]
            ?: throw IllegalArgumentException("File PPTX tidak memiliki ppt/presentation.xml")

        val presRels = ZipXmlHelper.parseRelationships(entries["ppt/_rels/presentation.xml.rels"])
        val presDoc = ZipXmlHelper.parseXml(presBytes)

        val sldSz = presDoc.documentElement.firstChildElement("sldSz")
        val slideWidthEmu = sldSz?.getAttribute("cx")?.toFloatOrNull()?.takeIf { it > 0f } ?: 9_144_000f
        val slideHeightEmu = sldSz?.getAttribute("cy")?.toFloatOrNull()?.takeIf { it > 0f } ?: 6_858_000f

        val baseThemeColors = parseFirstThemeColors(entries)
        val defaultTextStyles = parseLevelStyles(presDoc.documentElement.firstChildElement("defaultTextStyle"), baseThemeColors)

        val slidePaths = ArrayList<String>()
        val sldIdLst = presDoc.documentElement.firstChildElement("sldIdLst")
        sldIdLst?.childElements("sldId")?.forEach { sldId ->
            val rId = sldId.attrAnyNs("id")
            val target = rId?.let { presRels[it] }
            if (target != null) {
                slidePaths.add(ZipXmlHelper.resolveZipTarget("ppt", target))
            }
        }

        if (slidePaths.isEmpty()) {
            entries.keys
                .filter { it.matches(Regex("ppt/slides/slide\\d+\\.xml")) }
                .sortedBy { extractTrailingInt(it) }
                .forEach { slidePaths.add(it) }
        }

        val masterCache = HashMap<String, MasterData>()
        val layoutCache = HashMap<String, LayoutData>()

        fun getMaster(masterPath: String): MasterData? {
            return masterCache.getOrPut(masterPath) {
                val mBytes = entries[masterPath] ?: return@getOrPut MasterData(
                    emptyMap(), null, emptyMap(), emptyMap(), emptyMap(), emptyMap()
                )
                parseMaster(masterPath, mBytes, entries, baseThemeColors)
            }
        }

        fun getLayout(layoutPath: String): LayoutData? {
            return layoutCache.getOrPut(layoutPath) {
                val lBytes = entries[layoutPath] ?: return@getOrPut LayoutData(null, null, emptyMap())
                parseLayout(layoutPath, lBytes, entries, baseThemeColors, ::getMaster)
            }
        }

        val media = LinkedHashMap<String, ByteArray>()
        val slides = ArrayList<SlideData>()

        slidePaths.forEachIndexed { idx, slidePath ->
            val slideBytes = entries[slidePath] ?: return@forEachIndexed
            val slideFileName = slidePath.substringAfterLast('/')
            val slideDir = slidePath.substringBeforeLast('/', "")
            val relsPath = if (slideDir.isBlank()) "_rels/$slideFileName.rels" else "$slideDir/_rels/$slideFileName.rels"
            val slideRels = ZipXmlHelper.parseRelationships(entries[relsPath])

            val slideLocalMedia = HashMap<String, String>()
            var notesText: String? = null
            var layoutPath: String? = null

            for ((rId, target) in slideRels) {
                val resolved = ZipXmlHelper.resolveZipTarget(slideDir, target)
                val targetBytes = entries[resolved] ?: continue
                when {
                    resolved.contains("notesSlide", ignoreCase = true) && resolved.endsWith(".xml") -> {
                        notesText = extractNotesText(targetBytes)
                    }
                    resolved.contains("slideLayout", ignoreCase = true) && resolved.endsWith(".xml") -> {
                        layoutPath = resolved
                    }
                    isImagePath(resolved) -> {
                        val mediaKey = "s${idx}_$rId"
                        media[mediaKey] = targetBytes
                        slideLocalMedia[rId] = mediaKey
                    }
                }
            }

            val layout = layoutPath?.let(::getLayout)
            val master = layout?.masterPath?.let(::getMaster)
            val effectiveTheme = buildEffectiveTheme(baseThemeColors, master?.clrMap ?: emptyMap())

            slides.add(
                parseSlide(
                    index = idx + 1,
                    bytes = slideBytes,
                    slideWidthEmu = slideWidthEmu,
                    slideHeightEmu = slideHeightEmu,
                    slideLocalMedia = slideLocalMedia,
                    notes = notesText,
                    themeColors = effectiveTheme,
                    layout = layout,
                    master = master,
                    defaultTextStyles = defaultTextStyles
                )
            )
        }

        return ParsedDocument.Presentation(
            fileName = fileName,
            documentType = DocumentType.PPTX,
            fileSizeBytes = bytes.size.toLong(),
            slides = slides,
            media = media,
            slideWidthPt = slideWidthEmu / EMU_PER_PT,
            slideHeightPt = slideHeightEmu / EMU_PER_PT
        )
    }

    private fun parseFirstThemeColors(entries: Map<String, ByteArray>): Map<String, String> {
        val themePath = entries.keys
            .filter { it.matches(Regex("ppt/theme/theme\\d+\\.xml")) }
            .sortedBy { extractTrailingInt(it) }
            .firstOrNull()
            ?: return emptyMap()
        val themeBytes = entries[themePath] ?: return emptyMap()
        val doc = ZipXmlHelper.parseXml(themeBytes)
        val clrScheme = doc.documentElement
            .firstChildElement("themeElements")
            ?.firstChildElement("clrScheme")
            ?: return emptyMap()

        val map = LinkedHashMap<String, String>()
        for (child in clrScheme.childElements()) {
            val key = child.localTagName()
            val srgb = child.firstChildElement("srgbClr")?.getAttribute("val")?.takeIf { it.length == 6 }
            val sysClr = child.firstChildElement("sysClr")?.getAttribute("lastClr")?.takeIf { it.length == 6 }
            val hex = srgb ?: sysClr
            if (hex != null) {
                map[key] = "#${hex.uppercase()}"
            }
        }
        // Standard OOXML aliases before clrMap overrides
        map["dk1"]?.let { map.putIfAbsent("tx1", it) }
        map["lt1"]?.let { map.putIfAbsent("bg1", it) }
        map["dk2"]?.let { map.putIfAbsent("tx2", it) }
        map["lt2"]?.let { map.putIfAbsent("bg2", it) }
        return map
    }

    private fun buildEffectiveTheme(base: Map<String, String>, clrMap: Map<String, String>): Map<String, String> {
        if (clrMap.isEmpty()) return base
        val merged = LinkedHashMap(base)
        for ((alias, target) in clrMap) {
            base[target]?.let { merged[alias] = it }
        }
        return merged
    }

    private fun parseMaster(
        masterPath: String,
        bytes: ByteArray,
        entries: Map<String, ByteArray>,
        baseThemeColors: Map<String, String>
    ): MasterData {
        val doc = ZipXmlHelper.parseXml(bytes)
        val root = doc.documentElement
        val clrMapEl = root.firstChildElement("clrMap")
        val clrMap = LinkedHashMap<String, String>()
        if (clrMapEl != null) {
            val attrs = clrMapEl.attributes
            for (i in 0 until attrs.length) {
                val attr = attrs.item(i)
                val name = attr.localName ?: attr.nodeName
                val value = attr.nodeValue
                if (!name.isNullOrBlank() && !value.isNullOrBlank()) {
                    clrMap[name] = value
                }
            }
        }
        val theme = buildEffectiveTheme(baseThemeColors, clrMap)
        val cSld = root.firstChildElement("cSld")
        val bgHex = extractBackgroundColor(cSld?.firstChildElement("bg"), theme)
        val placeholders = parsePlaceholders(cSld?.firstChildElement("spTree"), theme)

        val txStyles = root.firstChildElement("txStyles")
        val titleStyles = parseLevelStyles(txStyles?.firstChildElement("titleStyle"), theme)
        val bodyStyles = parseLevelStyles(txStyles?.firstChildElement("bodyStyle"), theme)
        val otherStyles = parseLevelStyles(txStyles?.firstChildElement("otherStyle"), theme)

        // Check if master points to a specific theme file
        val masterDir = masterPath.substringBeforeLast('/', "")
        val masterFile = masterPath.substringAfterLast('/')
        val masterRels = ZipXmlHelper.parseRelationships(entries["$masterDir/_rels/$masterFile.rels"])
        for ((_, target) in masterRels) {
            val resolved = ZipXmlHelper.resolveZipTarget(masterDir, target)
            if (resolved.contains("theme", ignoreCase = true) && resolved.endsWith(".xml")) {
                // Keep base theme fallback; already loaded
                break
            }
        }

        return MasterData(clrMap, bgHex, placeholders, titleStyles, bodyStyles, otherStyles)
    }

    private fun parseLayout(
        layoutPath: String,
        bytes: ByteArray,
        entries: Map<String, ByteArray>,
        baseThemeColors: Map<String, String>,
        getMaster: (String) -> MasterData?
    ): LayoutData {
        val layoutDir = layoutPath.substringBeforeLast('/', "")
        val layoutFile = layoutPath.substringAfterLast('/')
        val layoutRels = ZipXmlHelper.parseRelationships(entries["$layoutDir/_rels/$layoutFile.rels"])
        var masterPath: String? = null
        for ((_, target) in layoutRels) {
            val resolved = ZipXmlHelper.resolveZipTarget(layoutDir, target)
            if (resolved.contains("slideMaster", ignoreCase = true) && resolved.endsWith(".xml")) {
                masterPath = resolved
                break
            }
        }
        val master = masterPath?.let(getMaster)
        val theme = buildEffectiveTheme(baseThemeColors, master?.clrMap ?: emptyMap())
        val doc = ZipXmlHelper.parseXml(bytes)
        val cSld = doc.documentElement.firstChildElement("cSld")
        val bgHex = extractBackgroundColor(cSld?.firstChildElement("bg"), theme)
        val placeholders = parsePlaceholders(cSld?.firstChildElement("spTree"), theme)
        return LayoutData(masterPath, bgHex, placeholders)
    }

    private fun parsePlaceholders(spTree: Element?, themeColors: Map<String, String>): Map<String, PlaceholderTemplate> {
        if (spTree == null) return emptyMap()
        val result = LinkedHashMap<String, PlaceholderTemplate>()
        for (sp in spTree.childElements("sp")) {
            val ph = sp.firstChildElement("nvSpPr")?.firstChildElement("nvPr")?.firstChildElement("ph") ?: continue
            val phType = ph.getAttribute("type").ifBlank { "body" }
            val phIdx = ph.getAttribute("idx")
            val xfrm = sp.firstChildElement("spPr")?.firstChildElement("xfrm")
            val off = xfrm?.firstChildElement("off")
            val ext = xfrm?.firstChildElement("ext")
            val bounds = if (off != null && ext != null) {
                Quad(
                    off.getAttribute("x").toFloatOrNull(),
                    off.getAttribute("y").toFloatOrNull(),
                    ext.getAttribute("cx").toFloatOrNull(),
                    ext.getAttribute("cy").toFloatOrNull()
                )
            } else null
            val lstStyle = sp.firstChildElement("txBody")?.firstChildElement("lstStyle")
            val levels = parseLevelStyles(lstStyle, themeColors)
            val template = PlaceholderTemplate(bounds, levels)
            if (phIdx.isNotBlank()) result["idx:$phIdx"] = template
            result.putIfAbsent("type:$phType", template)
        }
        return result
    }

    private fun parseLevelStyles(container: Element?, themeColors: Map<String, String>): Map<Int, LevelStyle> {
        if (container == null) return emptyMap()
        val result = LinkedHashMap<Int, LevelStyle>()
        val defPPr = container.firstChildElement("defPPr")
        if (defPPr != null) {
            result[-1] = LevelStyle(
                alignment = parseAlign(defPPr.getAttribute("algn")),
                runStyle = extractRunStyle(defPPr.firstChildElement("defRPr"), themeColors)
            )
        }
        for (lvl in 1..9) {
            val lvlPr = container.firstChildElement("lvl${lvl}pPr") ?: continue
            result[lvl - 1] = LevelStyle(
                alignment = parseAlign(lvlPr.getAttribute("algn")),
                runStyle = extractRunStyle(lvlPr.firstChildElement("defRPr"), themeColors)
            )
        }
        return result
    }

    private fun parseSlide(
        index: Int,
        bytes: ByteArray,
        slideWidthEmu: Float,
        slideHeightEmu: Float,
        slideLocalMedia: Map<String, String>,
        notes: String?,
        themeColors: Map<String, String>,
        layout: LayoutData?,
        master: MasterData?,
        defaultTextStyles: Map<Int, LevelStyle>
    ): SlideData {
        val doc = ZipXmlHelper.parseXml(bytes)
        val cSld = doc.documentElement.firstChildElement("cSld")
        val explicitSlideBg = extractBackgroundColor(cSld?.firstChildElement("bg"), themeColors)
        var bgHex = explicitSlideBg ?: layout?.bgHex ?: master?.bgHex
        val spTree = cSld?.firstChildElement("spTree")

        val elements = ArrayList<SlideElement>()
        if (spTree != null) {
            collectShapeTreeElements(
                slideIndex = index,
                container = spTree,
                slideWidthEmu = slideWidthEmu,
                slideHeightEmu = slideHeightEmu,
                transform = Transform2D(),
                slideLocalMedia = slideLocalMedia,
                themeColors = themeColors,
                layout = layout,
                master = master,
                defaultTextStyles = defaultTextStyles,
                outElements = elements
            )
        }

        // If slide didn't specify <p:bg>, detect full-bleed background shape (common in modern decks)
        if (explicitSlideBg == null) {
            val fullBleedBg = elements.firstOrNull()?.let { first ->
                when (first) {
                    is SlideElement.Shape ->
                        if (first.leftFraction <= 0.02f && first.topFraction <= 0.02f &&
                            first.widthFraction >= 0.96f && first.heightFraction >= 0.96f
                        ) first.fillHex else null
                    is SlideElement.TextBox ->
                        if ((first.leftFraction ?: 1f) <= 0.02f && (first.topFraction ?: 1f) <= 0.02f &&
                            (first.widthFraction ?: 0f) >= 0.96f && (first.heightFraction ?: 0f) >= 0.96f
                        ) first.fillHex else null
                    is SlideElement.ImageBox -> null
                }
            }
            if (fullBleedBg != null) {
                bgHex = fullBleedBg
            }
        }

        val textBoxes = elements.filterIsInstance<SlideElement.TextBox>()
        val titleBox = textBoxes.firstOrNull { it.isTitle }
            ?: textBoxes.firstOrNull { box ->
                val txt = box.paragraphs.joinToString(" ") { it.plainText }.trim()
                txt.length > 2 || txt.any { it.isLetter() }
            }
            ?: textBoxes.firstOrNull()
        val detectedTitle = titleBox?.paragraphs?.joinToString(" ") { it.plainText }?.trim()?.ifBlank { null }

        return SlideData(
            index = index,
            title = detectedTitle,
            elements = elements,
            notes = notes,
            backgroundHex = bgHex
        )
    }

    private fun collectShapeTreeElements(
        slideIndex: Int,
        container: Element,
        slideWidthEmu: Float,
        slideHeightEmu: Float,
        transform: Transform2D,
        slideLocalMedia: Map<String, String>,
        themeColors: Map<String, String>,
        layout: LayoutData?,
        master: MasterData?,
        defaultTextStyles: Map<Int, LevelStyle>,
        outElements: MutableList<SlideElement>
    ) {
        var node: Node? = container.firstChild
        while (node != null) {
            if (node is Element) {
                when (node.localTagName()) {
                    "sp" -> parseShape(
                        slideIndex = slideIndex,
                        spEl = node,
                        slideW = slideWidthEmu,
                        slideH = slideHeightEmu,
                        transform = transform,
                        themeColors = themeColors,
                        layout = layout,
                        master = master,
                        defaultTextStyles = defaultTextStyles
                    )?.let { outElements.add(it) }
                    "cxnSp" -> parseConnectorShape(
                        spEl = node,
                        slideW = slideWidthEmu,
                        slideH = slideHeightEmu,
                        transform = transform,
                        themeColors = themeColors
                    )?.let { outElements.add(it) }
                    "pic" -> parsePicture(
                        picEl = node,
                        slideW = slideWidthEmu,
                        slideH = slideHeightEmu,
                        transform = transform,
                        slideLocalMedia = slideLocalMedia
                    )?.let { outElements.add(it) }
                    "graphicFrame" -> parseGraphicFrameTable(
                        frameEl = node,
                        slideW = slideWidthEmu,
                        slideH = slideHeightEmu,
                        transform = transform,
                        themeColors = themeColors,
                        outElements = outElements
                    )
                    "grpSp" -> {
                        val grpXfrm = node.firstChildElement("grpSpPr")?.firstChildElement("xfrm")
                        val childTransform = if (grpXfrm != null) {
                            val off = grpXfrm.firstChildElement("off")
                            val ext = grpXfrm.firstChildElement("ext")
                            val chOff = grpXfrm.firstChildElement("chOff")
                            val chExt = grpXfrm.firstChildElement("chExt")
                            transform.childTransform(
                                ox = off?.getAttribute("x")?.toFloatOrNull() ?: 0f,
                                oy = off?.getAttribute("y")?.toFloatOrNull() ?: 0f,
                                ex = ext?.getAttribute("cx")?.toFloatOrNull() ?: 1f,
                                ey = ext?.getAttribute("cy")?.toFloatOrNull() ?: 1f,
                                cox = chOff?.getAttribute("x")?.toFloatOrNull() ?: 0f,
                                coy = chOff?.getAttribute("y")?.toFloatOrNull() ?: 0f,
                                cex = chExt?.getAttribute("cx")?.toFloatOrNull() ?: 1f,
                                cey = chExt?.getAttribute("cy")?.toFloatOrNull() ?: 1f
                            )
                        } else transform
                        collectShapeTreeElements(
                            slideIndex = slideIndex,
                            container = node,
                            slideWidthEmu = slideWidthEmu,
                            slideHeightEmu = slideHeightEmu,
                            transform = childTransform,
                            slideLocalMedia = slideLocalMedia,
                            themeColors = themeColors,
                            layout = layout,
                            master = master,
                            defaultTextStyles = defaultTextStyles,
                            outElements = outElements
                        )
                    }
                }
            }
            node = node.nextSibling
        }
    }

    private fun parseShape(
        slideIndex: Int,
        spEl: Element,
        slideW: Float,
        slideH: Float,
        transform: Transform2D,
        themeColors: Map<String, String>,
        layout: LayoutData?,
        master: MasterData?,
        defaultTextStyles: Map<Int, LevelStyle>
    ): SlideElement? {
        val nvSpPr = spEl.firstChildElement("nvSpPr")
        val ph = nvSpPr?.firstChildElement("nvPr")?.firstChildElement("ph")
        val phType = ph?.getAttribute("type")?.ifBlank { if (ph.hasAttribute("idx")) "body" else "" }
        val phIdx = ph?.getAttribute("idx")?.ifBlank { null }
        val isTitle = phType == "title" || phType == "ctrTitle"

        val layoutPh = phIdx?.let { layout?.placeholders?.get("idx:$it") }
            ?: phType?.let { layout?.placeholders?.get("type:$it") }
        val masterPh = phIdx?.let { master?.placeholders?.get("idx:$it") }
            ?: phType?.let { master?.placeholders?.get("type:$it") }

        val spPr = spEl.firstChildElement("spPr")
        val rawBounds = extractEmuBounds(spPr)
            ?: layoutPh?.bounds
            ?: masterPh?.bounds
        val mapped = rawBounds?.let { q ->
            if (q.l != null && q.t != null && q.w != null && q.h != null) {
                val m = transform.mapBounds(q.l, q.t, q.w, q.h)
                Quad(m.l?.div(slideW), m.t?.div(slideH), m.w?.div(slideW), m.h?.div(slideH))
            } else null
        } ?: Quad(null, null, null, null)

        val prstGeom = spPr?.firstChildElement("prstGeom")
        val shapeKind = parseShapeKind(prstGeom?.getAttribute("prst"))
        val cornerRadiusFrac = if (shapeKind == SlideShapeKind.ROUND_RECT) {
            extractRoundRectRadius(prstGeom)
        } else null

        val styleEl = spEl.firstChildElement("style")
        val fillHex = extractShapeFillColor(spPr, styleEl, themeColors)
        val (strokeHex, strokeWidthPt) = extractShapeStroke(spPr, styleEl, themeColors)

        val txBody = spEl.firstChildElement("txBody")
        val bodyPr = txBody?.firstChildElement("bodyPr")
        val verticalAlign = when (bodyPr?.getAttribute("anchor")) {
            "ctr" -> VerticalAlignMode.CENTER
            "b" -> VerticalAlignMode.BOTTOM
            else -> VerticalAlignMode.TOP
        }
        val wrapText = bodyPr?.getAttribute("wrap") != "none"
        val padL = bodyPr?.getAttribute("lIns")?.toFloatOrNull()?.div(EMU_PER_PT) ?: 7.2f
        val padT = bodyPr?.getAttribute("tIns")?.toFloatOrNull()?.div(EMU_PER_PT) ?: 3.6f
        val padR = bodyPr?.getAttribute("rIns")?.toFloatOrNull()?.div(EMU_PER_PT) ?: 7.2f
        val padB = bodyPr?.getAttribute("bIns")?.toFloatOrNull()?.div(EMU_PER_PT) ?: 3.6f

        val fontRefEl = styleEl?.firstChildElement("fontRef")
        val styleFontColorHex = fontRefEl?.let { extractColorFromContainer(it, themeColors) }

        val shapeLstStyles = parseLevelStyles(txBody?.firstChildElement("lstStyle"), themeColors)
        val masterRoleStyles = when {
            isTitle -> master?.titleStyles ?: emptyMap()
            phType == "body" || phType == "subTitle" -> master?.bodyStyles ?: emptyMap()
            else -> master?.otherStyles ?: emptyMap()
        }

        val paragraphs = ArrayList<WordBlock.Paragraph>()
        if (txBody != null) {
            for (pEl in txBody.childElements("p")) {
                val pPr = pEl.firstChildElement("pPr")
                val level = pPr?.getAttribute("lvl")?.toIntOrNull() ?: 0

                val inheritedLvlStyle = resolveLevelStyle(
                    level = level,
                    shapeLstStyles = shapeLstStyles,
                    layoutPh = layoutPh,
                    masterPh = masterPh,
                    masterRoleStyles = masterRoleStyles,
                    defaultTextStyles = defaultTextStyles
                )
                val pAlgn = parseAlign(pPr?.getAttribute("algn"))
                    ?: inheritedLvlStyle?.alignment
                    ?: if (phType == "ctrTitle") TextAlignMode.CENTER else TextAlignMode.LEFT

                val defRunStyle = extractRunStyle(pPr?.firstChildElement("defRPr"), themeColors)
                    .mergeOver(inheritedLvlStyle?.runStyle)

                val spaceBeforePt = pPr?.firstChildElement("spcBef")?.firstChildElement("spcPts")
                    ?.getAttribute("val")?.toFloatOrNull()?.div(100f) ?: 0f
                val spaceAfterPt = pPr?.firstChildElement("spcAft")?.firstChildElement("spcPts")
                    ?.getAttribute("val")?.toFloatOrNull()?.div(100f) ?: 0f
                val lineSpacingMult = pPr?.firstChildElement("lnSpc")?.firstChildElement("spcPct")
                    ?.getAttribute("val")?.toFloatOrNull()?.div(100_000f)?.coerceIn(0.85f, 2.5f) ?: 1.10f

                val hasBulletNone = pPr?.firstChildElement("buNone") != null
                val buChar = pPr?.firstChildElement("buChar")?.getAttribute("char")?.takeIf { it.isNotEmpty() }
                val hasAutoNum = pPr?.firstChildElement("buAutoNum") != null
                val listPrefix = when {
                    isTitle || hasBulletNone -> null
                    buChar != null -> "$buChar "
                    hasAutoNum || level > 0 -> "• "
                    else -> null
                }

                val defaultFontSize = defRunStyle.fontSizeSp ?: if (isTitle) 24f else null

                val runs = ArrayList<TextRun>()
                for (child in pEl.childElements()) {
                    when (child.localTagName()) {
                        "r" -> {
                            val rStyle = extractRunStyle(child.firstChildElement("rPr"), themeColors)
                                .mergeOver(defRunStyle)
                            val bold = rStyle.bold ?: isTitle
                            val italic = rStyle.italic ?: false
                            val underline = rStyle.underline ?: false
                            val strike = rStyle.strikethrough ?: false
                            val colorHex = rStyle.colorHex
                                ?: if (fillHex != null && styleFontColorHex != null) styleFontColorHex else null
                            val sz = rStyle.fontSizeSp
                            val family = rStyle.fontFamily ?: DocFontFamily.DEFAULT
                            val text = child.firstChildElement("t")?.textContent ?: ""
                            if (text.isNotEmpty()) {
                                runs.add(
                                    TextRun(
                                        text = text,
                                        bold = bold,
                                        italic = italic,
                                        underline = underline,
                                        strikethrough = strike,
                                        colorHex = colorHex,
                                        fontSizeSp = sz,
                                        fontFamily = family
                                    )
                                )
                            }
                        }
                        "br" -> {
                            runs.add(
                                TextRun(
                                    text = "\n",
                                    fontSizeSp = defRunStyle.fontSizeSp,
                                    colorHex = defRunStyle.colorHex
                                )
                            )
                        }
                        "fld" -> {
                            val fldType = child.getAttribute("type")
                            val rStyle = extractRunStyle(child.firstChildElement("rPr"), themeColors)
                                .mergeOver(defRunStyle)
                            var text = child.firstChildElement("t")?.textContent ?: ""
                            if (fldType.equals("slidenum", ignoreCase = true) || text == "‹#›") {
                                text = slideIndex.toString()
                            }
                            if (text.isNotEmpty()) {
                                runs.add(
                                    TextRun(
                                        text = text,
                                        bold = rStyle.bold ?: false,
                                        italic = rStyle.italic ?: false,
                                        underline = rStyle.underline ?: false,
                                        colorHex = rStyle.colorHex,
                                        fontSizeSp = rStyle.fontSizeSp,
                                        fontFamily = rStyle.fontFamily ?: DocFontFamily.DEFAULT
                                    )
                                )
                            }
                        }
                    }
                }
                if (runs.isNotEmpty()) {
                    paragraphs.add(
                        WordBlock.Paragraph(
                            runs = runs,
                            headingLevel = if (isTitle) 2 else 0,
                            alignment = pAlgn,
                            listPrefix = listPrefix,
                            indentLevel = level,
                            spaceBeforePt = spaceBeforePt,
                            spaceAfterPt = spaceAfterPt,
                            lineSpacingMultiplier = lineSpacingMult,
                            hasExplicitFontSize = defaultFontSize != null,
                            defaultFontSizePt = defaultFontSize
                        )
                    )
                }
            }
        }

        if (paragraphs.isNotEmpty()) {
            return SlideElement.TextBox(
                paragraphs = paragraphs,
                isTitle = isTitle,
                leftFraction = mapped.l,
                topFraction = mapped.t,
                widthFraction = mapped.w,
                heightFraction = mapped.h,
                shapeKind = shapeKind,
                fillHex = fillHex,
                strokeHex = strokeHex,
                strokeWidthPt = strokeWidthPt,
                cornerRadiusFraction = cornerRadiusFrac,
                verticalAlign = verticalAlign,
                wrapText = wrapText,
                paddingLeftPt = padL,
                paddingTopPt = padT,
                paddingRightPt = padR,
                paddingBottomPt = padB
            )
        }

        // Pure visual/decorative shape without text
        val l = mapped.l ?: return null
        val t = mapped.t ?: return null
        val w = mapped.w ?: return null
        val h = mapped.h ?: return null
        if (fillHex == null && strokeHex == null) return null

        return SlideElement.Shape(
            shapeKind = shapeKind,
            fillHex = fillHex,
            strokeHex = strokeHex,
            strokeWidthPt = strokeWidthPt,
            cornerRadiusFraction = cornerRadiusFrac,
            leftFraction = l,
            topFraction = t,
            widthFraction = w,
            heightFraction = h
        )
    }

    private fun parseConnectorShape(
        spEl: Element,
        slideW: Float,
        slideH: Float,
        transform: Transform2D,
        themeColors: Map<String, String>
    ): SlideElement.Shape? {
        val spPr = spEl.firstChildElement("spPr") ?: return null
        val raw = extractEmuBounds(spPr) ?: return null
        if (raw.l == null || raw.t == null || raw.w == null || raw.h == null) return null
        val m = transform.mapBounds(raw.l, raw.t, raw.w, raw.h)
        val (strokeHex, strokeWidth) = extractShapeStroke(spPr, spEl.firstChildElement("style"), themeColors)
        val hex = strokeHex ?: return null
        return SlideElement.Shape(
            shapeKind = SlideShapeKind.LINE,
            strokeHex = hex,
            strokeWidthPt = strokeWidth.coerceAtLeast(1f),
            leftFraction = (m.l ?: 0f) / slideW,
            topFraction = (m.t ?: 0f) / slideH,
            widthFraction = (m.w ?: 0f) / slideW,
            heightFraction = (m.h ?: 0f) / slideH
        )
    }

    private fun parsePicture(
        picEl: Element,
        slideW: Float,
        slideH: Float,
        transform: Transform2D,
        slideLocalMedia: Map<String, String>
    ): SlideElement.ImageBox? {
        val blip = picEl.firstChildElement("blipFill")?.firstChildElement("blip") ?: return null
        val rId = blip.attrAnyNs("embed") ?: return null
        val mediaId = slideLocalMedia[rId] ?: return null
        val raw = extractEmuBounds(picEl.firstChildElement("spPr"))
        val mapped = raw?.let { q ->
            if (q.l != null && q.t != null && q.w != null && q.h != null) {
                val m = transform.mapBounds(q.l, q.t, q.w, q.h)
                Quad(m.l?.div(slideW), m.t?.div(slideH), m.w?.div(slideW), m.h?.div(slideH))
            } else null
        } ?: Quad(null, null, null, null)
        return SlideElement.ImageBox(mediaId, mapped.l, mapped.t, mapped.w, mapped.h)
    }

    private fun parseGraphicFrameTable(
        frameEl: Element,
        slideW: Float,
        slideH: Float,
        transform: Transform2D,
        themeColors: Map<String, String>,
        outElements: MutableList<SlideElement>
    ) {
        val xfrm = frameEl.firstChildElement("xfrm")
        val off = xfrm?.firstChildElement("off")
        val ext = xfrm?.firstChildElement("ext")
        val tbl = frameEl.firstChildElement("graphic")
            ?.firstChildElement("graphicData")
            ?.firstChildElement("tbl")
            ?: return

        val baseX = off?.getAttribute("x")?.toFloatOrNull() ?: 0f
        val baseY = off?.getAttribute("y")?.toFloatOrNull() ?: 0f
        val frameW = ext?.getAttribute("cx")?.toFloatOrNull() ?: (slideW * 0.8f)
        val frameH = ext?.getAttribute("cy")?.toFloatOrNull() ?: (slideH * 0.5f)

        val gridCols = tbl.firstChildElement("tblGrid")?.childElements("gridCol")
            ?.mapNotNull { it.getAttribute("w").toFloatOrNull() }.orEmpty()
        val rows = tbl.childElements("tr")
        if (rows.isEmpty()) return

        val colWidths = if (gridCols.isNotEmpty() && gridCols.sum() > 0f) {
            val sum = gridCols.sum()
            gridCols.map { it / sum * frameW }
        } else {
            val maxCols = rows.maxOfOrNull { it.childElements("tc").size }?.coerceAtLeast(1) ?: 1
            List(maxCols) { frameW / maxCols }
        }
        val rowHeights = rows.map { tr ->
            tr.getAttribute("h").toFloatOrNull()?.takeIf { it > 0f } ?: (frameH / rows.size)
        }
        val totalH = rowHeights.sum().coerceAtLeast(1f)

        var curY = baseY
        rows.forEachIndexed { rIdx, tr ->
            val rH = rowHeights[rIdx] / totalH * frameH
            var curX = baseX
            tr.childElements("tc").forEachIndexed { cIdx, tc ->
                val cW = colWidths.getOrElse(cIdx) { frameW / colWidths.size.coerceAtLeast(1) }
                val cellBg = tc.firstChildElement("tcPr")?.let { extractColorFromContainer(it.firstChildElement("solidFill"), themeColors) }
                    ?: if (rIdx == 0) "#E2E8F0" else "#FFFFFF"
                val cellParas = ArrayList<WordBlock.Paragraph>()
                tc.firstChildElement("txBody")?.childElements("p")?.forEach { pEl ->
                    val txt = pEl.childElements("r").joinToString("") { it.firstChildElement("t")?.textContent ?: "" }
                    if (txt.isNotEmpty()) {
                        cellParas.add(
                            WordBlock.Paragraph(
                                runs = listOf(TextRun(txt, bold = rIdx == 0, fontSizeSp = 11f)),
                                alignment = parseAlign(pEl.firstChildElement("pPr")?.getAttribute("algn")) ?: TextAlignMode.LEFT,
                                spaceAfterPt = 0f
                            )
                        )
                    }
                }
                val mapped = transform.mapBounds(curX, curY, cW, rH)
                outElements.add(
                    SlideElement.TextBox(
                        paragraphs = cellParas.ifEmpty { listOf(WordBlock.Paragraph(listOf(TextRun(" ")), spaceAfterPt = 0f)) },
                        leftFraction = mapped.l?.div(slideW),
                        topFraction = mapped.t?.div(slideH),
                        widthFraction = mapped.w?.div(slideW),
                        heightFraction = mapped.h?.div(slideH),
                        fillHex = cellBg,
                        strokeHex = "#CBD5E1",
                        strokeWidthPt = 0.75f,
                        verticalAlign = VerticalAlignMode.CENTER,
                        paddingLeftPt = 4f,
                        paddingTopPt = 2f,
                        paddingRightPt = 4f,
                        paddingBottomPt = 2f
                    )
                )
                curX += cW
            }
            curY += rH
        }
    }

    private fun resolveLevelStyle(
        level: Int,
        shapeLstStyles: Map<Int, LevelStyle>,
        layoutPh: PlaceholderTemplate?,
        masterPh: PlaceholderTemplate?,
        masterRoleStyles: Map<Int, LevelStyle>,
        defaultTextStyles: Map<Int, LevelStyle>
    ): LevelStyle? {
        val sources = listOf(
            shapeLstStyles[level] ?: shapeLstStyles[-1],
            layoutPh?.levelStyles?.get(level) ?: layoutPh?.levelStyles?.get(-1),
            masterPh?.levelStyles?.get(level) ?: masterPh?.levelStyles?.get(-1),
            masterRoleStyles[level] ?: masterRoleStyles[-1],
            defaultTextStyles[level] ?: defaultTextStyles[-1]
        )
        var align: TextAlignMode? = null
        var run = RunStyle()
        // Merge from lowest priority to highest
        for (src in sources.asReversed()) {
            if (src != null) {
                if (src.alignment != null) align = src.alignment
                run = src.runStyle.mergeOver(run)
            }
        }
        return if (align == null && run == RunStyle()) null else LevelStyle(align, run)
    }

    private fun extractRunStyle(rPr: Element?, themeColors: Map<String, String>): RunStyle {
        if (rPr == null) return RunStyle()
        val bold = when (rPr.getAttribute("b")) {
            "1", "true" -> true
            "0", "false" -> false
            else -> null
        }
        val italic = when (rPr.getAttribute("i")) {
            "1", "true" -> true
            "0", "false" -> false
            else -> null
        }
        val uAttr = rPr.getAttribute("u")
        val underline = when {
            uAttr.isBlank() -> null
            uAttr == "none" -> false
            else -> true
        }
        val strikeAttr = rPr.getAttribute("strike")
        val strike = when {
            strikeAttr.isBlank() -> null
            strikeAttr == "noStrike" -> false
            else -> true
        }
        val sz = rPr.getAttribute("sz").toFloatOrNull()?.let { (it / 100f).coerceIn(6f, 96f) }
        val colorHex = extractColorFromContainer(rPr.firstChildElement("solidFill"), themeColors)
        val typeface = rPr.firstChildElement("latin")?.getAttribute("typeface")
        val family = typeface?.let(::classifyFontFamily)
        return RunStyle(bold, italic, underline, strike, sz, colorHex, family)
    }

    private fun classifyFontFamily(typeface: String): DocFontFamily? {
        val lower = typeface.lowercase()
        if (lower.startsWith("+")) return null
        return when {
            lower.contains("times") || lower.contains("georgia") || lower.contains("garamond") ||
                lower.contains("cambria") || lower.contains("serif") -> DocFontFamily.SERIF
            lower.contains("courier") || lower.contains("consolas") || lower.contains("mono") -> DocFontFamily.MONO
            typeface.isNotBlank() -> DocFontFamily.SANS
            else -> null
        }
    }

    private fun extractEmuBounds(spPr: Element?): Quad? {
        val xfrm = spPr?.firstChildElement("xfrm") ?: return null
        val off = xfrm.firstChildElement("off")
        val ext = xfrm.firstChildElement("ext")
        val x = off?.getAttribute("x")?.toFloatOrNull() ?: return null
        val y = off.getAttribute("y").toFloatOrNull() ?: return null
        val w = ext?.getAttribute("cx")?.toFloatOrNull() ?: return null
        val h = ext.getAttribute("cy").toFloatOrNull() ?: return null
        return Quad(x, y, w, h)
    }

    private fun parseShapeKind(prst: String?): SlideShapeKind = when (prst) {
        "roundRect", "round1Rect", "round2SameRect", "snipRoundRect" -> SlideShapeKind.ROUND_RECT
        "ellipse" -> SlideShapeKind.ELLIPSE
        "chevron", "homePlate" -> SlideShapeKind.CHEVRON
        "downArrow" -> SlideShapeKind.DOWN_ARROW
        "rightArrow" -> SlideShapeKind.RIGHT_ARROW
        "line", "straightConnector1" -> SlideShapeKind.LINE
        else -> SlideShapeKind.RECT
    }

    private fun extractRoundRectRadius(prstGeom: Element?): Float {
        val avLst = prstGeom?.firstChildElement("avLst")
        val gd = avLst?.childElements("gd")?.firstOrNull { it.getAttribute("name") == "adj" }
        val fmla = gd?.getAttribute("fmla") ?: ""
        val raw = fmla.removePrefix("val ").trim().toFloatOrNull()
        return if (raw != null) (raw / 100_000f).coerceIn(0f, 0.5f) else 0.16667f
    }

    private fun extractShapeFillColor(spPr: Element?, styleEl: Element?, themeColors: Map<String, String>): String? {
        if (spPr != null) {
            if (spPr.firstChildElement("noFill") != null) return null
            spPr.firstChildElement("solidFill")?.let { return extractColorFromContainer(it, themeColors) }
            spPr.firstChildElement("gradFill")?.firstChildElement("gsLst")?.childElements("gs")
                ?.firstOrNull()?.let { return extractColorFromContainer(it, themeColors) }
        }
        val fillRef = styleEl?.firstChildElement("fillRef")
        val idx = fillRef?.getAttribute("idx")?.toIntOrNull() ?: 0
        if (idx > 0 && fillRef != null) {
            return extractColorFromContainer(fillRef, themeColors)
        }
        return null
    }

    private fun extractShapeStroke(
        spPr: Element?,
        styleEl: Element?,
        themeColors: Map<String, String>
    ): Pair<String?, Float> {
        val ln = spPr?.firstChildElement("ln")
        if (ln != null) {
            if (ln.firstChildElement("noFill") != null) return null to 0f
            val solid = ln.firstChildElement("solidFill")
            if (solid != null) {
                val color = extractColorFromContainer(solid, themeColors)
                val wPt = (ln.getAttribute("w").toFloatOrNull() ?: EMU_PER_PT) / EMU_PER_PT
                return color to wPt.coerceAtLeast(0.5f)
            }
        }
        // Only fall back to lnRef when <a:ln> wasn't explicitly set to noFill
        if (ln == null && styleEl != null && spPr?.firstChildElement("noFill") == null) {
            val lnRef = styleEl.firstChildElement("lnRef")
            val idx = lnRef?.getAttribute("idx")?.toIntOrNull() ?: 0
            if (idx > 0 && lnRef != null) {
                val color = extractColorFromContainer(lnRef, themeColors)
                if (color != null) return color to 1f
            }
        }
        return null to 0f
    }

    private fun extractBackgroundColor(bgEl: Element?, themeColors: Map<String, String>): String? {
        if (bgEl == null) return null
        val bgPr = bgEl.firstChildElement("bgPr")
        if (bgPr != null) {
            if (bgPr.firstChildElement("noFill") != null) return null
            bgPr.firstChildElement("solidFill")?.let { return extractColorFromContainer(it, themeColors) }
            bgPr.firstChildElement("gradFill")?.firstChildElement("gsLst")?.childElements("gs")
                ?.firstOrNull()?.let { return extractColorFromContainer(it, themeColors) }
        }
        val bgRef = bgEl.firstChildElement("bgRef")
        if (bgRef != null) {
            return extractColorFromContainer(bgRef, themeColors)
        }
        return null
    }

    private fun extractColorFromContainer(container: Element?, themeColors: Map<String, String>): String? {
        if (container == null) return null
        val srgbEl = container.firstChildElement("srgbClr")
        if (srgbEl != null) {
            val hex = srgbEl.getAttribute("val").takeIf { it.length == 6 }?.let { "#${it.uppercase()}" }
            if (hex != null) return applyColorModifiers(hex, srgbEl)
        }
        val schemeEl = container.firstChildElement("schemeClr")
        if (schemeEl != null) {
            val schemeName = schemeEl.getAttribute("val")
            val baseHex = themeColors[schemeName]
            if (baseHex != null) return applyColorModifiers(baseHex, schemeEl)
        }
        val sysEl = container.firstChildElement("sysClr")
        if (sysEl != null) {
            val hex = sysEl.getAttribute("lastClr").takeIf { it.length == 6 }?.let { "#${it.uppercase()}" }
            if (hex != null) return applyColorModifiers(hex, sysEl)
        }
        return null
    }

    private fun applyColorModifiers(hex: String, colorEl: Element): String {
        val clean = hex.removePrefix("#")
        if (clean.length != 6) return hex
        var r = clean.substring(0, 2).toIntOrNull(16)?.div(255f) ?: return hex
        var g = clean.substring(2, 4).toIntOrNull(16)?.div(255f) ?: return hex
        var b = clean.substring(4, 6).toIntOrNull(16)?.div(255f) ?: return hex

        var modified = false
        for (mod in colorEl.childElements()) {
            val v = mod.getAttribute("val").toFloatOrNull()?.div(100_000f) ?: continue
            when (mod.localTagName()) {
                "tint" -> {
                    r = r * v + (1f - v)
                    g = g * v + (1f - v)
                    b = b * v + (1f - v)
                    modified = true
                }
                "shade" -> {
                    r *= v
                    g *= v
                    b *= v
                    modified = true
                }
                "lumMod" -> {
                    r *= v
                    g *= v
                    b *= v
                    modified = true
                }
                "lumOff" -> {
                    r += v
                    g += v
                    b += v
                    modified = true
                }
            }
        }
        if (!modified) return hex
        val ri = (r.coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
        val gi = (g.coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
        val bi = (b.coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
        return String.format("#%02X%02X%02X", ri, gi, bi)
    }

    private fun parseAlign(algn: String?): TextAlignMode? = when (algn) {
        "ctr" -> TextAlignMode.CENTER
        "r" -> TextAlignMode.RIGHT
        "just" -> TextAlignMode.JUSTIFY
        "l" -> TextAlignMode.LEFT
        else -> null
    }

    private fun extractNotesText(bytes: ByteArray): String? {
        val doc = ZipXmlHelper.parseXml(bytes)
        val spTree = doc.documentElement.firstChildElement("cSld")?.firstChildElement("spTree")
            ?: doc.documentElement
        val sb = StringBuilder()
        fun walk(el: Element) {
            if (el.localTagName() == "sp") {
                val phType = el.firstChildElement("nvSpPr")?.firstChildElement("nvPr")
                    ?.firstChildElement("ph")?.getAttribute("type")
                if (phType == "sldImg" || phType == "sldNum") return
            }
            if (el.localTagName() == "t") {
                val txt = el.textContent ?: ""
                if (txt.isNotBlank()) {
                    if (sb.isNotEmpty()) sb.append(' ')
                    sb.append(txt)
                }
            }
            var c: Node? = el.firstChild
            while (c != null) {
                if (c is Element) walk(c)
                c = c.nextSibling
            }
        }
        walk(spTree)
        val res = sb.toString().trim()
        return res.takeIf { it.isNotBlank() }
    }

    private fun extractTrailingInt(path: String): Int =
        Regex("(\\d+)\\.xml$").find(path)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0

    private fun isImagePath(path: String): Boolean {
        val lower = path.lowercase()
        return lower.endsWith(".png") || lower.endsWith(".jpg") ||
            lower.endsWith(".jpeg") || lower.endsWith(".webp") || lower.endsWith(".gif")
    }
}
