package com.example.docopen.parser

import com.example.docopen.model.DocumentType
import com.example.docopen.model.ParsedDocument
import com.example.docopen.model.SlideData
import com.example.docopen.model.SlideElement
import com.example.docopen.model.TextRun
import com.example.docopen.model.WordBlock
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

/**
 * Pure Kotlin reader for legacy binary PowerPoint `.ppt` (PowerPoint 97-2003 record stream).
 */
object PptBinaryParser {

    private const val REC_DOCUMENT = 1000
    private const val REC_SLIDE = 1006
    private const val REC_SLIDE_PERSIST_ATOM = 1011
    private const val REC_TEXT_HEADER_ATOM = 3999
    private const val REC_TEXT_CHARS_ATOM = 4000
    private const val REC_TEXT_BYTES_ATOM = 4008
    private const val REC_SLIDE_LIST_WITH_TEXT = 4080

    private val CP1252: Charset = runCatching { Charset.forName("windows-1252") }
        .getOrDefault(StandardCharsets.ISO_8859_1)

    fun parse(fileName: String, bytes: ByteArray): ParsedDocument.Presentation {
        val ole = Ole2Reader(bytes)
        val pptStream = ole.getStream("PowerPoint Document")
            ?: throw IllegalArgumentException("Stream PowerPoint Document tidak ditemukan pada file .ppt")

        val slides = ArrayList<SlideData>()
        parseDocumentSlides(pptStream, slides)

        if (slides.isEmpty()) {
            // Fallback: scan all TextCharsAtom / TextBytesAtom across the stream
            val fallbackParagraphs = ArrayList<WordBlock.Paragraph>()
            scanAllTextAtoms(pptStream, 0, pptStream.size, fallbackParagraphs)
            if (fallbackParagraphs.isNotEmpty()) {
                slides.add(
                    SlideData(
                        index = 1,
                        title = fallbackParagraphs.firstOrNull()?.plainText,
                        elements = listOf(SlideElement.TextBox(paragraphs = fallbackParagraphs, isTitle = false))
                    )
                )
            }
        }

        return ParsedDocument.Presentation(
            fileName = fileName,
            documentType = DocumentType.PPT,
            fileSizeBytes = bytes.size.toLong(),
            slides = slides
        )
    }

    private fun parseDocumentSlides(stream: ByteArray, outSlides: MutableList<SlideData>) {
        val buf = ByteBuffer.wrap(stream).order(ByteOrder.LITTLE_ENDIAN)
        val slideGroups = ArrayList<MutableList<Pair<Int, String>>>() // (textType, text)
        val notesTexts = ArrayList<String>()

        fun walk(start: Int, end: Int, inNotesList: Boolean) {
            var pos = start
            while (pos + 8 <= end) {
                val verInst = buf.getShort(pos).toInt() and 0xFFFF
                val recVer = verInst and 0x000F
                val recInst = (verInst ushr 4) and 0x0FFF
                val recType = buf.getShort(pos + 2).toInt() and 0xFFFF
                val recLen = buf.getInt(pos + 4)
                val bodyStart = pos + 8
                if (recLen < 0 || bodyStart.toLong() + recLen.toLong() > end.toLong()) break
                val bodyEnd = bodyStart + recLen

                if (recType == REC_SLIDE_LIST_WITH_TEXT) {
                    val isNotes = recInst == 2
                    if (recInst == 0) {
                        parseSlideList(stream, buf, bodyStart, bodyEnd, slideGroups)
                    } else if (isNotes) {
                        val tmp = ArrayList<MutableList<Pair<Int, String>>>()
                        parseSlideList(stream, buf, bodyStart, bodyEnd, tmp)
                        tmp.forEach { group ->
                            notesTexts.add(group.joinToString("\n") { it.second }.trim())
                        }
                    } else {
                        walk(bodyStart, bodyEnd, inNotesList)
                    }
                } else if (recVer == 0x0F && (recType == REC_DOCUMENT || recType == REC_SLIDE || recType > 0)) {
                    walk(bodyStart, bodyEnd, inNotesList)
                }

                pos = bodyEnd
            }
        }

        walk(0, stream.size, false)

        slideGroups.forEachIndexed { idx, items ->
            val elements = ArrayList<SlideElement>()
            var title: String? = null
            for ((textType, text) in items) {
                val cleanLines = text.replace('\r', '\n').replace('\u000B', '\n')
                    .split('\n')
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                if (cleanLines.isEmpty()) continue
                val isTitle = textType == 0 || textType == 6
                if (isTitle && title == null) title = cleanLines.first()
                val paragraphs = cleanLines.map { line ->
                    WordBlock.Paragraph(
                        runs = listOf(TextRun(line, bold = isTitle)),
                        headingLevel = if (isTitle) 2 else 0,
                        listPrefix = if (!isTitle && cleanLines.size > 1) "• " else null
                    )
                }
                elements.add(SlideElement.TextBox(paragraphs = paragraphs, isTitle = isTitle))
            }
            val notes = notesTexts.getOrNull(idx)?.takeIf { it.isNotBlank() }
            if (elements.isNotEmpty() || notes != null) {
                outSlides.add(
                    SlideData(
                        index = outSlides.size + 1,
                        title = title,
                        elements = elements,
                        notes = notes
                    )
                )
            }
        }
    }

    private fun parseSlideList(
        stream: ByteArray,
        buf: ByteBuffer,
        start: Int,
        end: Int,
        outGroups: MutableList<MutableList<Pair<Int, String>>>
    ) {
        var pos = start
        var currentGroup: MutableList<Pair<Int, String>>? = null
        var currentTextType = 1

        while (pos + 8 <= end) {
            val verInst = buf.getShort(pos).toInt() and 0xFFFF
            val recVer = verInst and 0x000F
            val recType = buf.getShort(pos + 2).toInt() and 0xFFFF
            val recLen = buf.getInt(pos + 4)
            val bodyStart = pos + 8
            if (recLen < 0 || bodyStart.toLong() + recLen.toLong() > end.toLong()) break
            val bodyEnd = bodyStart + recLen

            when (recType) {
                REC_SLIDE_PERSIST_ATOM -> {
                    currentGroup = ArrayList()
                    outGroups.add(currentGroup)
                    currentTextType = 1
                }
                REC_TEXT_HEADER_ATOM -> if (recLen >= 4) {
                    currentTextType = buf.getInt(bodyStart)
                }
                REC_TEXT_CHARS_ATOM -> {
                    val text = String(stream, bodyStart, recLen and 0x7FFFFFFE, StandardCharsets.UTF_16LE)
                    if (currentGroup == null) {
                        currentGroup = ArrayList()
                        outGroups.add(currentGroup)
                    }
                    currentGroup.add(currentTextType to text)
                }
                REC_TEXT_BYTES_ATOM -> {
                    val text = String(stream, bodyStart, recLen, CP1252)
                    if (currentGroup == null) {
                        currentGroup = ArrayList()
                        outGroups.add(currentGroup)
                    }
                    currentGroup.add(currentTextType to text)
                }
                else -> if (recVer == 0x0F) {
                    parseSlideList(stream, buf, bodyStart, bodyEnd, outGroups)
                }
            }
            pos = bodyEnd
        }
    }

    private fun scanAllTextAtoms(
        stream: ByteArray,
        start: Int,
        end: Int,
        out: MutableList<WordBlock.Paragraph>
    ) {
        val buf = ByteBuffer.wrap(stream).order(ByteOrder.LITTLE_ENDIAN)
        var pos = start
        while (pos + 8 <= end) {
            val verInst = buf.getShort(pos).toInt() and 0xFFFF
            val recVer = verInst and 0x000F
            val recType = buf.getShort(pos + 2).toInt() and 0xFFFF
            val recLen = buf.getInt(pos + 4)
            val bodyStart = pos + 8
            if (recLen < 0 || bodyStart.toLong() + recLen.toLong() > end.toLong()) break
            val bodyEnd = bodyStart + recLen

            when (recType) {
                REC_TEXT_CHARS_ATOM -> {
                    val text = String(stream, bodyStart, recLen and 0x7FFFFFFE, StandardCharsets.UTF_16LE).trim()
                    if (text.isNotEmpty()) out.add(WordBlock.Paragraph(listOf(TextRun(text))))
                }
                REC_TEXT_BYTES_ATOM -> {
                    val text = String(stream, bodyStart, recLen, CP1252).trim()
                    if (text.isNotEmpty()) out.add(WordBlock.Paragraph(listOf(TextRun(text))))
                }
                else -> if (recVer == 0x0F) scanAllTextAtoms(stream, bodyStart, bodyEnd, out)
            }
            pos = bodyEnd
        }
    }
}
