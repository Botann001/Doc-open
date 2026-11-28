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
    XLS("XLS", "xls", DocumentCategory.EXCEL, listOf("application/vnd.ms-excel")),
    XLSX(
        "XLSX",
        "xlsx",
        DocumentCategory.EXCEL,
        listOf("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
    ),
    PPT("PPT", "ppt", DocumentCategory.POWERPOINT, listOf("application/vnd.ms-powerpoint")),
    PPTX(
        "PPTX",
        "pptx",
        DocumentCategory.POWERPOINT,
        listOf("application/vnd.openxmlformats-officedocument.presentationml.presentation")
    ),
    TXT(
        "TXT",
        "txt",
        DocumentCategory.TEXT,
        listOf("text/plain", "text/csv", "text/markdown", "application/json", "application/xml")
    );

    companion object {
        fun fromExtension(ext: String?): DocumentType? {
            val clean = ext?.trim()?.lowercase()?.removePrefix(".") ?: return null
            return when (clean) {
                "pdf" -> PDF
                "doc" -> DOC
                "docx" -> DOCX
                "xls" -> XLS
                "xlsx" -> XLSX
                "ppt" -> PPT
                "pptx" -> PPTX
                "txt", "log", "md", "csv", "json", "xml", "yaml", "yml", "ini", "conf" -> TXT
                else -> null
            }
        }

        fun fromMimeType(mime: String?): DocumentType? {
            val normalized = mime?.substringBefore(';')?.trim()?.lowercase() ?: return null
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
            "application/vnd.ms-excel",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "application/vnd.ms-powerpoint",
            "application/vnd.openxmlformats-officedocument.presentationml.presentation"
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
        val colWeightFractions: List<Float> = emptyList()
    ) : WordBlock

    data class Image(
        val mediaId: String,
        val description: String = "",
        val widthFraction: Float? = null,
        val aspectRatio: Float? = null,
        val alignment: TextAlignMode = TextAlignMode.LEFT
    ) : WordBlock

    data object PageBreak : WordBlock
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
        val footerBlocks: List<WordBlock> = emptyList()
    ) : ParsedDocument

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
}
