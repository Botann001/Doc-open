package com.example.docopen.model

import java.io.File

enum class DocumentCategory(val displayName: String) {
    ALL("Semua"),
    PDF("PDF"),
    WORD("DOC"),
    EXCEL("XLS"),
    POWERPOINT("PPT"),
    TEXT("TXT")
}

enum class DocumentType(
    val label: String,
    val extension: String,
    val category: DocumentCategory,
    val mimeTypes: List<String>
) {
    PDF("PDF", "pdf", DocumentCategory.PDF, listOf("application/pdf")),
    DOC("DOC", "doc", DocumentCategory.WORD, listOf("application/msword")),
    DOCX(
        "DOCX",
        "docx",
        DocumentCategory.WORD,
        listOf("application/vnd.openxmlformats-officedocument.wordprocessingml.document")
    ),
    ODT(
        "ODT",
        "odt",
        DocumentCategory.WORD,
        listOf("application/vnd.oasis.opendocument.text")
    ),
    RTF(
        "RTF",
        "rtf",
        DocumentCategory.WORD,
        listOf("application/rtf", "text/rtf")
    ),
    XLS("XLS", "xls", DocumentCategory.EXCEL, listOf("application/vnd.ms-excel")),
    XLSX(
        "XLSX",
        "xlsx",
        DocumentCategory.EXCEL,
        listOf("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
    ),
    ODS(
        "ODS",
        "ods",
        DocumentCategory.EXCEL,
        listOf("application/vnd.oasis.opendocument.spreadsheet")
    ),
    PPT("PPT", "ppt", DocumentCategory.POWERPOINT, listOf("application/vnd.ms-powerpoint")),
    PPTX(
        "PPTX",
        "pptx",
        DocumentCategory.POWERPOINT,
        listOf("application/vnd.openxmlformats-officedocument.presentationml.presentation")
    ),
    ODP(
        "ODP",
        "odp",
        DocumentCategory.POWERPOINT,
        listOf("application/vnd.oasis.opendocument.presentation")
    ),
    TXT(
        "TXT",
        "txt",
        DocumentCategory.TEXT,
        listOf("text/plain", "text/csv", "text/markdown", "application/json", "application/xml")
    );

    val isOfficeFormat: Boolean
        get() = category == DocumentCategory.WORD ||
            category == DocumentCategory.EXCEL ||
            category == DocumentCategory.POWERPOINT

    companion object {
        fun fromExtension(ext: String?): DocumentType? {
            val clean = ext?.trim()?.lowercase()?.removePrefix(".") ?: return null
            return when (clean) {
                "pdf" -> PDF
                "doc" -> DOC
                "docx" -> DOCX
                "odt", "fodt" -> ODT
                "rtf" -> RTF
                "xls" -> XLS
                "xlsx" -> XLSX
                "ods", "fods" -> ODS
                "ppt" -> PPT
                "pptx" -> PPTX
                "odp", "fodp" -> ODP
                "txt", "log", "md", "csv", "json", "xml", "yaml", "yml", "ini", "conf" -> TXT
                else -> null
            }
        }

        fun fromMimeType(mime: String?): DocumentType? {
            val normalized = mime?.substringBefore(';')?.trim()?.lowercase() ?: return null
            if (normalized == "text/rtf") return RTF
            if (normalized.startsWith("text/")) return TXT
            return entries.firstOrNull { type ->
                type.mimeTypes.any { it.equals(normalized, ignoreCase = true) }
            }
        }

        fun allPickerMimeTypes(): Array<String> = arrayOf(
            "application/pdf",
            "text/plain",
            "text/csv",
            "text/markdown",
            "application/json",
            "application/msword",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/vnd.oasis.opendocument.text",
            "application/rtf",
            "text/rtf",
            "application/vnd.ms-excel",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "application/vnd.oasis.opendocument.spreadsheet",
            "application/vnd.ms-powerpoint",
            "application/vnd.openxmlformats-officedocument.presentationml.presentation",
            "application/vnd.oasis.opendocument.presentation"
        )
    }
}

enum class TextAlignMode {
    LEFT, CENTER, RIGHT, JUSTIFY
}

enum class DocFontFamily {
    DEFAULT, SERIF, SANS, MONO
}

enum class TabAlign {
    LEFT, CENTER, RIGHT
}

enum class TabLeader {
    NONE, DOT, HYPHEN, UNDERSCORE
}

data class TabStop(
    val posPt: Float,
    val align: TabAlign = TabAlign.LEFT,
    val leader: TabLeader = TabLeader.NONE
)

enum class PageNumberFormat {
    DECIMAL,
    LOWER_ROMAN,
    UPPER_ROMAN,
    LOWER_LETTER,
    UPPER_LETTER;

    fun format(number: Int): String {
        val safe = number.coerceAtLeast(1)
        return when (this) {
            DECIMAL -> safe.toString()
            LOWER_ROMAN -> toRomanNumeral(safe).lowercase(java.util.Locale.ROOT)
            UPPER_ROMAN -> toRomanNumeral(safe)
            LOWER_LETTER -> ('a'.code + ((safe - 1) % 26)).toChar().toString()
            UPPER_LETTER -> ('A'.code + ((safe - 1) % 26)).toChar().toString()
        }
    }

    companion object {
        fun toRomanNumeral(num: Int): String {
            val values = intArrayOf(1000, 900, 500, 400, 100, 90, 50, 40, 10, 9, 5, 4, 1)
            val symbols = arrayOf("M", "CM", "D", "CD", "C", "XC", "L", "XL", "X", "IX", "V", "IV", "I")
            var n = num.coerceIn(1, 3999)
            val sb = StringBuilder()
            for (i in values.indices) {
                while (n >= values[i]) {
                    sb.append(symbols[i])
                    n -= values[i]
                }
            }
            return sb.toString()
        }
    }
}

data class WordSection(
    /** Indeks blok (di [ParsedDocument.Word.blocks]) tempat section ini dimulai. */
    val startBlockIndex: Int = 0,
    val pageSettings: WordPageSettings = WordPageSettings(),
    val pageNumberFormat: PageNumberFormat = PageNumberFormat.DECIMAL,
    val startPageNumber: Int? = null,
    val suppressFirstPageHeaderFooter: Boolean = false,
    val headerBlocks: List<WordBlock> = emptyList(),
    val footerBlocks: List<WordBlock> = emptyList(),
    val firstPageHeaderBlocks: List<WordBlock> = emptyList(),
    val firstPageFooterBlocks: List<WordBlock> = emptyList()
)

data class ResolvedWordPageSpec(
    val pageIndex: Int,
    val numericPageNumber: Int,
    val formattedPageNumber: String,
    val pageSettings: WordPageSettings,
    val headerBlocks: List<WordBlock>,
    val footerBlocks: List<WordBlock>
)

data class WordPageSettings(
    val pageWidthPt: Float = 595f,
    val pageHeightPt: Float = 842f,
    val marginTopPt: Float = 72f,
    val marginBottomPt: Float = 72f,
    val marginLeftPt: Float = 72f,
    val marginRightPt: Float = 72f,
    val defaultFontFamily: DocFontFamily = DocFontFamily.DEFAULT,
    val defaultFontSizePt: Float = 11f
)

data class TextRun(
    val text: String,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val strikethrough: Boolean = false,
    val colorHex: String? = null,
    val fontSizeSp: Float? = null,
    val fontFamily: DocFontFamily = DocFontFamily.DEFAULT
)

sealed interface WordBlock {
    data class Paragraph(
        val runs: List<TextRun>,
        val headingLevel: Int = 0,
        val alignment: TextAlignMode = TextAlignMode.LEFT,
        val listPrefix: String? = null,
        val indentLevel: Int = 0,
        val indentLeftPt: Float = 0f,
        val firstLineIndentPt: Float = 0f,
        val hangingIndentPt: Float = 0f,
        val spaceBeforePt: Float = 0f,
        val spaceAfterPt: Float = 4f,
        val lineSpacingMultiplier: Float = 1.15f,
        val tabStops: List<TabStop> = emptyList(),
        val hasExplicitFontSize: Boolean = false,
        val defaultFontSizePt: Float? = null
    ) : WordBlock {
        val plainText: String get() = runs.joinToString("") { it.text }
    }

    data class Table(
        val rows: List<List<List<Paragraph>>>,
        val hasBorders: Boolean = true,
        val colWeightFractions: List<Float> = emptyList(),
        val cellColSpans: List<List<Int>> = emptyList(),
        val cellShadingHex: List<List<String?>> = emptyList()
    ) : WordBlock

    data class Image(
        val mediaId: String,
        val description: String = "",
        val widthFraction: Float? = null,
        val aspectRatio: Float? = null,
        val alignment: TextAlignMode = TextAlignMode.LEFT,
        val spaceBeforePt: Float = 0f
    ) : WordBlock

    data object PageBreak : WordBlock
}

/** Halaman hasil pemisahan [WordBlock.PageBreak], beserta indeks blok pertamanya. */
data class WordPageSlice(val startBlockIndex: Int, val blocks: List<WordBlock>)

/**
 * Memecah blok menjadi halaman. PageBreak berturut-turut tidak menghasilkan halaman kosong.
 */
fun splitWordBlocksIntoPages(blocks: List<WordBlock>): List<WordPageSlice> {
    val pages = ArrayList<WordPageSlice>()
    var current = ArrayList<WordBlock>()
    var currentStart = 0
    blocks.forEachIndexed { idx, block ->
        if (block is WordBlock.PageBreak) {
            if (current.isNotEmpty()) {
                pages.add(WordPageSlice(currentStart, current))
                current = ArrayList()
            }
            currentStart = idx + 1
        } else {
            if (current.isEmpty()) currentStart = idx
            current.add(block)
        }
    }
    if (current.isNotEmpty() || pages.isEmpty()) {
        pages.add(WordPageSlice(if (current.isEmpty()) 0 else currentStart, current))
    }
    return pages
}

data class CellCoord(val row: Int, val col: Int)

data class CellValue(
    val displayText: String,
    val rawFormula: String? = null,
    val isNumeric: Boolean = false
)

data class SheetData(
    val name: String,
    val rowCount: Int,
    val colCount: Int,
    val cells: Map<CellCoord, CellValue>
) {
    fun getCell(row: Int, col: Int): CellValue? = cells[CellCoord(row, col)]
}

enum class SlideShapeKind {
    RECT, ROUND_RECT, ELLIPSE, CHEVRON, DOWN_ARROW, RIGHT_ARROW, LINE
}

enum class VerticalAlignMode {
    TOP, CENTER, BOTTOM
}

sealed interface SlideElement {
    data class Shape(
        val shapeKind: SlideShapeKind = SlideShapeKind.RECT,
        val fillHex: String? = null,
        val strokeHex: String? = null,
        val strokeWidthPt: Float = 0f,
        val cornerRadiusFraction: Float? = null,
        val leftFraction: Float,
        val topFraction: Float,
        val widthFraction: Float,
        val heightFraction: Float
    ) : SlideElement

    data class TextBox(
        val paragraphs: List<WordBlock.Paragraph>,
        val isTitle: Boolean = false,
        val leftFraction: Float? = null,
        val topFraction: Float? = null,
        val widthFraction: Float? = null,
        val heightFraction: Float? = null,
        val shapeKind: SlideShapeKind = SlideShapeKind.RECT,
        val fillHex: String? = null,
        val strokeHex: String? = null,
        val strokeWidthPt: Float = 0f,
        val cornerRadiusFraction: Float? = null,
        val verticalAlign: VerticalAlignMode = VerticalAlignMode.TOP,
        val wrapText: Boolean = true,
        val paddingLeftPt: Float = 7.2f,
        val paddingTopPt: Float = 3.6f,
        val paddingRightPt: Float = 7.2f,
        val paddingBottomPt: Float = 3.6f
    ) : SlideElement

    data class ImageBox(
        val mediaId: String,
        val leftFraction: Float? = null,
        val topFraction: Float? = null,
        val widthFraction: Float? = null,
        val heightFraction: Float? = null
    ) : SlideElement
}

data class SlideData(
    val index: Int,
    val title: String?,
    val elements: List<SlideElement>,
    val notes: String? = null,
    val backgroundHex: String? = null
)

sealed interface ParsedDocument {
    val fileName: String
    val documentType: DocumentType
    val fileSizeBytes: Long

    data class Pdf(
        override val fileName: String,
        override val documentType: DocumentType,
        override val fileSizeBytes: Long,
        val localFile: File
    ) : ParsedDocument

    data class Text(
        override val fileName: String,
        override val documentType: DocumentType,
        override val fileSizeBytes: Long,
        val lines: List<String>,
        val encodingName: String = "UTF-8",
        val isTruncated: Boolean = false
    ) : ParsedDocument

    data class Word(
        override val fileName: String,
        override val documentType: DocumentType,
        override val fileSizeBytes: Long,
        val blocks: List<WordBlock>,
        val media: Map<String, ByteArray> = emptyMap(),
        val note: String? = null,
        val pageSettings: WordPageSettings = WordPageSettings(),
        val headerBlocks: List<WordBlock> = emptyList(),
        val footerBlocks: List<WordBlock> = emptyList(),
        val sections: List<WordSection> = emptyList()
    ) : ParsedDocument {
        /**
         * @param pageStartBlockIndices indeks blok pertama tiap halaman (hasil pemisahan PageBreak).
         */
        fun resolvePageSpecs(pageStartBlockIndices: List<Int>): List<ResolvedWordPageSpec> {
            val starts = pageStartBlockIndices.ifEmpty { listOf(0) }
            val safeCount = starts.size
            if (sections.isEmpty()) {
                return List(safeCount) { idx ->
                    val num = idx + 1
                    ResolvedWordPageSpec(
                        pageIndex = idx,
                        numericPageNumber = num,
                        formattedPageNumber = num.toString(),
                        pageSettings = pageSettings,
                        headerBlocks = headerBlocks,
                        footerBlocks = footerBlocks
                    )
                }
            }
            val result = ArrayList<ResolvedWordPageSpec>(safeCount)
            var currentNum = 0
            var prevSection: WordSection? = null
            for (idx in 0 until safeCount) {
                val blockStart = starts[idx]
                val sec = sections.lastOrNull { it.startBlockIndex <= blockStart } ?: sections.first()
                val isSectionStart = sec !== prevSection
                currentNum = if (isSectionStart && sec.startPageNumber != null) {
                    sec.startPageNumber.coerceAtLeast(1)
                } else {
                    currentNum + 1
                }
                prevSection = sec
                val useFirstHf = isSectionStart && sec.suppressFirstPageHeaderFooter
                result.add(
                    ResolvedWordPageSpec(
                        pageIndex = idx,
                        numericPageNumber = currentNum,
                        formattedPageNumber = sec.pageNumberFormat.format(currentNum),
                        pageSettings = sec.pageSettings,
                        headerBlocks = if (useFirstHf) sec.firstPageHeaderBlocks else sec.headerBlocks,
                        footerBlocks = if (useFirstHf) sec.firstPageFooterBlocks else sec.footerBlocks
                    )
                )
            }
            return result
        }
    }

    data class Spreadsheet(
        override val fileName: String,
        override val documentType: DocumentType,
        override val fileSizeBytes: Long,
        val sheets: List<SheetData>,
        val note: String? = null
    ) : ParsedDocument

    data class Presentation(
        override val fileName: String,
        override val documentType: DocumentType,
        override val fileSizeBytes: Long,
        val slides: List<SlideData>,
        val media: Map<String, ByteArray> = emptyMap(),
        val note: String? = null,
        val slideWidthPt: Float = 960f,
        val slideHeightPt: Float = 540f
    ) : ParsedDocument

    /** Dokumen Office (.doc/.docx/.odt/.rtf/.xls/.xlsx/.ods/.ppt/.pptx/.odp) dibuka via mesin LibreOfficeKit. */
    data class OfficeNative(
        override val fileName: String,
        override val documentType: DocumentType,
        override val fileSizeBytes: Long,
        val workingFile: File,
        val readOnly: Boolean = false
    ) : ParsedDocument
}
