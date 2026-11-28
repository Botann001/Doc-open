package com.example.docopen.parser

import com.example.docopen.model.DocumentType
import com.example.docopen.model.ParsedDocument
import com.example.docopen.model.TextRun
import com.example.docopen.model.WordBlock
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

/**
 * Pure Kotlin reader for legacy binary Microsoft Word `.doc` (Word 97-2003 FIB + CLX Piece Table).
 */
object DocBinaryParser {

    private val CP1252: Charset = runCatching { Charset.forName("windows-1252") }
        .getOrDefault(StandardCharsets.ISO_8859_1)

    fun parse(fileName: String, bytes: ByteArray): ParsedDocument.Word {
        val ole = Ole2Reader(bytes)
        val wordStream = ole.getStream("WordDocument")
            ?: throw IllegalArgumentException("Stream WordDocument tidak ditemukan pada file .doc")

        if (wordStream.size < 0x1B0) {
            throw IllegalArgumentException("Header FIB file .doc tidak valid")
        }

        val buf = ByteBuffer.wrap(wordStream).order(ByteOrder.LITTLE_ENDIAN)
        val flags = buf.getShort(0x0A).toInt() and 0xFFFF
        val isEncrypted = (flags and 0x0100) != 0
        if (isEncrypted) {
            throw IllegalArgumentException("File .doc terenkripsi / dilindungi kata sandi tidak didukung")
        }

        val tableStreamName = if ((flags and 0x0200) != 0) "1Table" else "0Table"
        val tableStream = ole.getStream(tableStreamName)

        val ccpText = buf.getInt(0x4C)
        val fcClx = buf.getInt(0x01A2)
        val lcbClx = buf.getInt(0x01A6)

        val rawText = if (tableStream != null && fcClx >= 0 && lcbClx > 0 && fcClx + lcbClx <= tableStream.size) {
            extractFromPieceTable(wordStream, tableStream, fcClx, lcbClx, ccpText)
        } else {
            ""
        }

        val finalText = rawText.ifBlank { fallbackExtractText(wordStream) }
        val blocks = buildWordBlocks(finalText)

        return ParsedDocument.Word(
            fileName = fileName,
            documentType = DocumentType.DOC,
            fileSizeBytes = bytes.size.toLong(),
            blocks = blocks,
            note = if (rawText.isBlank()) "Ditampilkan menggunakan ekstraksi teks cadangan (.doc)" else null
        )
    }

    private fun extractFromPieceTable(
        wordStream: ByteArray,
        tableStream: ByteArray,
        fcClx: Int,
        lcbClx: Int,
        ccpText: Int
    ): String {
        val clxBuf = ByteBuffer.wrap(tableStream, fcClx, lcbClx).order(ByteOrder.LITTLE_ENDIAN)
        var pos = fcClx
        val end = fcClx + lcbClx

        while (pos < end) {
            val clxt = tableStream[pos].toInt() and 0xFF
            pos++
            when (clxt) {
                0x01 -> {
                    if (pos + 2 > end) return ""
                    val cbGrpprl = clxBuf.getShort(pos).toInt() and 0xFFFF
                    pos += 2 + cbGrpprl
                }
                0x02 -> {
                    if (pos + 4 > end) return ""
                    val lcb = clxBuf.getInt(pos)
                    pos += 4
                    if (lcb < 16 || pos + lcb > end) return ""
                    val n = (lcb - 4) / 12
                    val cps = IntArray(n + 1) { i -> clxBuf.getInt(pos + i * 4) }
                    val pcdStart = pos + (n + 1) * 4

                    val sb = StringBuilder()
                    val textLimit = if (ccpText > 0) ccpText else cps.lastOrNull() ?: Int.MAX_VALUE
                    for (i in 0 until n) {
                        val cpStart = cps[i]
                        val cpEnd = cps[i + 1]
                        if (cpStart >= textLimit) break
                        val usableEnd = cpEnd.coerceAtMost(textLimit)
                        val charCount = usableEnd - cpStart
                        if (charCount <= 0) continue

                        val fc = clxBuf.getInt(pcdStart + i * 8 + 2)
                        val isCompressed = (fc and 0x40000000) != 0
                        if (isCompressed) {
                            val byteOffset = (fc and 0x3FFFFFFF) ushr 1
                            if (byteOffset >= 0 && byteOffset < wordStream.size) {
                                val len = charCount.coerceAtMost(wordStream.size - byteOffset)
                                sb.append(String(wordStream, byteOffset, len, CP1252))
                            }
                        } else {
                            val byteOffset = fc and 0x7FFFFFFF
                            val byteLen = charCount * 2
                            if (byteOffset >= 0 && byteOffset < wordStream.size) {
                                val len = byteLen.coerceAtMost(wordStream.size - byteOffset) and 0x7FFFFFFE
                                sb.append(String(wordStream, byteOffset, len, StandardCharsets.UTF_16LE))
                            }
                        }
                    }
                    return sb.toString()
                }
                else -> return ""
            }
        }
        return ""
    }

    private fun buildWordBlocks(raw: String): List<WordBlock> {
        val cleaned = stripWordFieldCodes(raw)
        val lines = cleaned.replace('\r', '\n').split('\n')
        val blocks = ArrayList<WordBlock>()

        val pendingTableRows = ArrayList<List<List<WordBlock.Paragraph>>>()
        for (line in lines) {
            if (line.contains('\u0007')) {
                val cells = line.split('\u0007')
                    .dropLastWhile { it.isEmpty() }
                    .map { cellText ->
                        listOf(WordBlock.Paragraph(runs = listOf(TextRun(cleanControlChars(cellText)))))
                    }
                if (cells.isNotEmpty()) {
                    pendingTableRows.add(cells)
                }
                continue
            }

            if (pendingTableRows.isNotEmpty()) {
                blocks.add(WordBlock.Table(pendingTableRows.toList()))
                pendingTableRows.clear()
            }

            val text = cleanControlChars(line)
            if (text.isNotEmpty()) {
                blocks.add(WordBlock.Paragraph(runs = listOf(TextRun(text))))
            } else if (blocks.isNotEmpty() && blocks.last() is WordBlock.Paragraph) {
                blocks.add(WordBlock.Paragraph(runs = emptyList()))
            }
        }
        if (pendingTableRows.isNotEmpty()) {
            blocks.add(WordBlock.Table(pendingTableRows.toList()))
        }

        if (blocks.isEmpty()) {
            blocks.add(WordBlock.Paragraph(runs = listOf(TextRun("(Dokumen .doc kosong)"))))
        }
        return blocks
    }

    private fun stripWordFieldCodes(text: String): String {
        val sb = StringBuilder(text.length)
        var depth = 0
        var inInstruction = false
        for (ch in text) {
            when (ch) {
                '\u0013' -> {
                    depth++
                    inInstruction = true
                }
                '\u0014' -> {
                    if (depth > 0) inInstruction = false
                }
                '\u0015' -> {
                    if (depth > 0) depth--
                    if (depth == 0) inInstruction = false
                }
                '\u000B' -> if (!inInstruction) sb.append('\n')
                '\u000C' -> if (!inInstruction) sb.append('\n')
                else -> if (!inInstruction) sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun cleanControlChars(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            when {
                ch == '\t' -> sb.append("    ")
                ch >= ' ' -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun fallbackExtractText(bytes: ByteArray): String {
        val sb = StringBuilder()
        var i = 0x800.coerceAtMost(bytes.size)
        val run = StringBuilder()
        while (i + 1 < bytes.size) {
            val lo = bytes[i].toInt() and 0xFF
            val hi = bytes[i + 1].toInt() and 0xFF
            val ch = ((hi shl 8) or lo).toChar()
            if (ch == '\r' || ch == '\n' || ch == '\t' || (ch.code in 0x20..0x7E) || (ch.code in 0x00A0..0x024F)) {
                run.append(if (ch == '\r') '\n' else ch)
            } else {
                if (run.length >= 12) {
                    sb.append(run).append('\n')
                }
                run.clear()
            }
            i += 2
        }
        if (run.length >= 12) sb.append(run)
        return sb.toString().trim()
    }
}
