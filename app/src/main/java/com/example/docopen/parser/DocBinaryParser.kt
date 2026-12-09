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

        val extracted = if (tableStream != null && fcClx >= 0 && lcbClx > 0 && fcClx + lcbClx <= tableStream.size) {
            extractFromPieceTable(wordStream, tableStream, fcClx, lcbClx, ccpText)
        } else {
            null
        }
        var rawText = extracted?.text ?: ""
        if (extracted != null && tableStream != null) {
            rawText = markTableRowEnds(rawText, extracted.pieces, wordStream, tableStream, ole.getStream("Data"), buf)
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
    ): ExtractedText? {
        val pieces = ArrayList<Piece>()
        val clxBuf = ByteBuffer.wrap(tableStream, fcClx, lcbClx).order(ByteOrder.LITTLE_ENDIAN)
        var pos = fcClx
        val end = fcClx + lcbClx

        while (pos < end) {
            val clxt = tableStream[pos].toInt() and 0xFF
            pos++
            when (clxt) {
                0x01 -> {
                    if (pos + 2 > end) return null
                    val cbGrpprl = clxBuf.getShort(pos).toInt() and 0xFFFF
                    pos += 2 + cbGrpprl
                }
                0x02 -> {
                    if (pos + 4 > end) return null
                    val lcb = clxBuf.getInt(pos)
                    pos += 4
                    if (lcb < 16 || pos + lcb > end) return null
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
                                pieces.add(Piece(cpStart, sb.length, byteOffset, len, true))
                                sb.append(String(wordStream, byteOffset, len, CP1252))
                            }
                        } else {
                            val byteOffset = fc and 0x7FFFFFFF
                            val byteLen = charCount * 2
                            if (byteOffset >= 0 && byteOffset < wordStream.size) {
                                val len = byteLen.coerceAtMost(wordStream.size - byteOffset) and 0x7FFFFFFE
                                pieces.add(Piece(cpStart, sb.length, byteOffset, len, false))
                                sb.append(String(wordStream, byteOffset, len, StandardCharsets.UTF_16LE))
                            }
                        }
                    }
                    return ExtractedText(sb.toString(), pieces)
                }
                else -> return null
            }
        }
        return null
    }

    /** Penanda internal untuk karakter akhir-baris-tabel (TTP), menggantikan U+0007 tersebut. */
    private const val ROW_END = '\uE000'

    private class Piece(
        val cpStart: Int,
        val textStart: Int,
        val byteOffset: Int,
        val byteLen: Int,
        val compressed: Boolean
    )

    private class ExtractedText(val text: String, val pieces: List<Piece>)

    /**
     * Cell mark dan row-end mark sama-sama berupa U+0007 pada teks. Pembeda ada di PAPX:
     * paragraf dengan sprmPFTtp (0x2417) adalah penutup baris. Fungsi ini mencari paragraf
     * tersebut lewat PlcBtePapx dan mengganti karakternya dengan [ROW_END].
     */
    private fun markTableRowEnds(
        text: String,
        pieces: List<Piece>,
        wordStream: ByteArray,
        tableStream: ByteArray,
        dataStream: ByteArray?,
        fib: ByteBuffer
    ): String {
        val ends = runCatching { findRowEndTextIndexes(pieces, wordStream, tableStream, dataStream, fib, text.length) }
            .getOrDefault(emptySet())
        if (ends.isEmpty()) return text
        val chars = text.toCharArray()
        for (i in ends) if (chars[i] == '\u0007') chars[i] = ROW_END
        return String(chars)
    }

    private fun findRowEndTextIndexes(
        pieces: List<Piece>,
        wordStream: ByteArray,
        tableStream: ByteArray,
        dataStream: ByteArray?,
        fib: ByteBuffer,
        textLen: Int
    ): Set<Int> {
        val fcPlc = fib.getInt(0x0102)
        val lcbPlc = fib.getInt(0x0106)
        if (fcPlc < 0 || lcbPlc < 12 || fcPlc + lcbPlc > tableStream.size) return emptySet()
        val tb = ByteBuffer.wrap(tableStream).order(ByteOrder.LITTLE_ENDIAN)
        val ws = ByteBuffer.wrap(wordStream).order(ByteOrder.LITTLE_ENDIAN)
        val n = (lcbPlc - 4) / 8
        val result = HashSet<Int>()

        for (i in 0 until n) {
            val pn = tb.getInt(fcPlc + (n + 1) * 4 + i * 4) and 0x3FFFFF
            val page = pn.toLong() * 512L
            if (page < 0 || page + 512 > wordStream.size) continue
            val pageStart = page.toInt()
            val crun = wordStream[pageStart + 511].toInt() and 0xFF
            if (crun == 0 || 4 * (crun + 1) + 13 * crun > 511) continue
            for (r in 0 until crun) {
                val fcStart = ws.getInt(pageStart + r * 4)
                val fcEnd = ws.getInt(pageStart + (r + 1) * 4)
                if (fcEnd <= fcStart) continue
                val bOffset = wordStream[pageStart + 4 * (crun + 1) + r * 13].toInt() and 0xFF
                if (bOffset == 0) continue
                if (!papxHasTtp(wordStream, pageStart + bOffset * 2, dataStream)) continue
                // Paragraf TTP hanya berisi satu karakter penutup; ambil karakter terakhir paragraf.
                val idx = textIndexOfFileOffset(pieces, fcEnd - 1) ?: continue
                if (idx in 0 until textLen) result.add(idx)
            }
        }
        return result
    }

    private fun papxHasTtp(ws: ByteArray, start: Int, data: ByteArray?): Boolean {
        if (start < 0 || start >= ws.size) return false
        var cb = ws[start].toInt() and 0xFF
        val dataStart: Int
        val dataLen: Int
        if (cb == 0) {
            if (start + 1 >= ws.size) return false
            cb = ws[start + 1].toInt() and 0xFF
            dataStart = start + 2
            dataLen = cb * 2
        } else {
            dataStart = start + 1
            dataLen = cb * 2 - 1
        }
        val end = (dataStart + dataLen).coerceAtMost(ws.size)
        return grpprlHasTtp(ws, dataStart + 2, end, data) // lewati istd
    }

    /**
     * Memindai daftar SPRM. sprmPHugePapx (0x6646) menunjuk ke stream Data yang berisi
     * properti tambahan; Word memakainya untuk baris tabel berproperti besar (mis. shading per sel).
     */
    private fun grpprlHasTtp(ws: ByteArray, from: Int, end: Int, data: ByteArray?): Boolean {
        var pos = from
        while (pos + 2 <= end) {
            val op = (ws[pos].toInt() and 0xFF) or ((ws[pos + 1].toInt() and 0xFF) shl 8)
            val spra = (op ushr 13) and 7
            pos += 2
            val size = when (spra) {
                0, 1 -> 1
                2, 4, 5 -> 2
                3 -> 4
                6 -> if (op == 0xD608) {
                    // sprmTDefTable: operand diawali cb 2 byte; total operand = cb + 1 byte.
                    if (pos + 1 < end) ((ws[pos].toInt() and 0xFF) or ((ws[pos + 1].toInt() and 0xFF) shl 8)) + 1 else return false
                } else {
                    if (pos < end) (ws[pos].toInt() and 0xFF) + 1 else return false
                }
                else -> 3
            }
            if (op == 0x2417 && pos < end && ws[pos].toInt() != 0) return true
            if (op == 0x6646 && data != null && pos + 4 <= end) {
                val off = (ws[pos].toInt() and 0xFF) or ((ws[pos + 1].toInt() and 0xFF) shl 8) or
                    ((ws[pos + 2].toInt() and 0xFF) shl 16) or ((ws[pos + 3].toInt() and 0xFF) shl 24)
                if (off >= 0 && off + 2 <= data.size) {
                    val hugeCb = (data[off].toInt() and 0xFF) or ((data[off + 1].toInt() and 0xFF) shl 8)
                    val hugeEnd = (off + 2 + hugeCb).coerceAtMost(data.size)
                    // Data PapxInVariant tidak punya sprmPHugePapx bersarang; berikan null.
                    if (grpprlHasTtp(data, off + 2, hugeEnd, null)) return true
                }
            }
            pos += size
        }
        return false
    }

    private fun textIndexOfFileOffset(pieces: List<Piece>, offset: Int): Int? {
        for (p in pieces) {
            if (offset >= p.byteOffset && offset < p.byteOffset + p.byteLen) {
                val delta = offset - p.byteOffset
                return p.textStart + if (p.compressed) delta else delta / 2
            }
        }
        return null
    }

    private fun buildWordBlocks(raw: String): List<WordBlock> {
        val cleaned = stripWordFieldCodes(raw)
        val hasRowMarks = cleaned.indexOf(ROW_END) >= 0
        val blocks = ArrayList<WordBlock>()

        val rows = ArrayList<List<List<WordBlock.Paragraph>>>()
        var rowCells = ArrayList<List<WordBlock.Paragraph>>()
        var cellParas = ArrayList<String>()
        val para = StringBuilder()
        var prevWasCellMark = false

        fun flushTable() {
            if (rowCells.isNotEmpty()) {
                rows.add(rowCells.toList())
                rowCells = ArrayList()
            }
            if (rows.isNotEmpty()) {
                blocks.add(WordBlock.Table(rows.toList(), colWeightFractions = estimateColumnWeights(rows)))
                rows.clear()
            }
        }

        fun cellParagraphs(items: List<String>): List<WordBlock.Paragraph> =
            items.map { WordBlock.Paragraph(runs = listOf(TextRun(cleanControlChars(it)))) }

        fun endRow() {
            if (rowCells.isNotEmpty()) rows.add(rowCells.toList())
            rowCells = ArrayList()
            cellParas = ArrayList()
        }

        for (ch in cleaned) {
            when {
                ch == ROW_END -> {
                    endRow()
                    para.setLength(0)
                    prevWasCellMark = false
                }
                ch == '\u0007' -> {
                    // Tanpa data PAPX, dua U+0007 berurutan dianggap akhir baris.
                    if (!hasRowMarks && prevWasCellMark && para.isEmpty() && cellParas.isEmpty() && rowCells.isNotEmpty()) {
                        endRow()
                    } else {
                        cellParas.add(para.toString())
                        para.setLength(0)
                        rowCells.add(cellParagraphs(cellParas))
                        cellParas = ArrayList()
                    }
                    prevWasCellMark = true
                }
                ch == '\r' || ch == '\n' -> {
                    val midRow = rowCells.isNotEmpty() || cellParas.isNotEmpty()
                    if (midRow) {
                        // Paragraf tambahan di dalam sel yang sama.
                        cellParas.add(para.toString())
                    } else {
                        flushTable()
                        val text = cleanControlChars(para.toString())
                        if (text.isNotEmpty()) {
                            blocks.add(WordBlock.Paragraph(runs = listOf(TextRun(text))))
                        } else if (blocks.isNotEmpty() && blocks.last() is WordBlock.Paragraph) {
                            blocks.add(WordBlock.Paragraph(runs = emptyList()))
                        }
                    }
                    para.setLength(0)
                    prevWasCellMark = false
                }
                else -> {
                    para.append(ch)
                    prevWasCellMark = false
                }
            }
        }

        flushTable()
        val tail = cleanControlChars(para.toString())
        if (tail.isNotEmpty()) blocks.add(WordBlock.Paragraph(runs = listOf(TextRun(tail))))

        if (blocks.isEmpty()) {
            blocks.add(WordBlock.Paragraph(runs = listOf(TextRun("(Dokumen .doc kosong)"))))
        }
        return blocks
    }

    /** Lebar kolom relatif dari panjang teks terpanjang tiap kolom (hanya baris dengan jumlah sel terbanyak). */
    private fun estimateColumnWeights(rows: List<List<List<WordBlock.Paragraph>>>): List<Float> {
        val maxCols = rows.maxOfOrNull { it.size } ?: return emptyList()
        if (maxCols <= 1) return emptyList()
        val weights = FloatArray(maxCols) { 4f }
        for (row in rows) {
            if (row.size != maxCols) continue
            row.forEachIndexed { c, paras ->
                val len = paras.maxOfOrNull { it.plainText.length } ?: 0
                weights[c] = maxOf(weights[c], len.coerceAtMost(28).toFloat())
            }
        }
        return weights.toList()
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
