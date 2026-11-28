package com.example.docopen.parser

import com.example.docopen.model.CellCoord
import com.example.docopen.model.CellValue
import com.example.docopen.model.DocumentType
import com.example.docopen.model.ParsedDocument
import com.example.docopen.model.SheetData
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

/**
 * Pure Kotlin BIFF8 `.xls` parser via `Ole2Reader`.
 * Extracts sheets, shared string table (with CONTINUE records), numbers, RK/MULRK, formulas, and booleans.
 */
object XlsBinaryParser {

    private const val REC_FORMULA = 0x0006
    private const val REC_EOF = 0x000A
    private const val REC_CONTINUE = 0x003C
    private const val REC_BOUNDSHEET = 0x0085
    private const val REC_MULRK = 0x00BD
    private const val REC_RSTRING = 0x00D6
    private const val REC_SST = 0x00FC
    private const val REC_LABELSST = 0x00FD
    private const val REC_NUMBER = 0x0203
    private const val REC_LABEL = 0x0204
    private const val REC_BOOLERR = 0x0205
    private const val REC_STRING = 0x0207
    private const val REC_RK = 0x027E
    private const val REC_BOF = 0x0809

    private val CP1252: Charset = runCatching { Charset.forName("windows-1252") }
        .getOrDefault(StandardCharsets.ISO_8859_1)

    private data class BoundSheet(val name: String, val streamOffset: Int)
    private data class BiffRecord(val type: Int, val offset: Int, val payload: ByteArray)

    fun parse(fileName: String, bytes: ByteArray): ParsedDocument.Spreadsheet {
        val ole = Ole2Reader(bytes)
        val workbook = ole.getStream("Workbook") ?: ole.getStream("Book")
            ?: throw IllegalArgumentException("Stream Workbook tidak ditemukan pada file .xls")

        val records = readRecords(workbook)
        val boundSheets = ArrayList<BoundSheet>()
        var sharedStrings = emptyList<String>()

        var i = 0
        while (i < records.size) {
            val rec = records[i]
            when (rec.type) {
                REC_BOUNDSHEET -> parseBoundSheet(rec.payload)?.let { boundSheets.add(it) }
                REC_SST -> {
                    val chunks = ArrayList<ByteArray>()
                    chunks.add(rec.payload)
                    var j = i + 1
                    while (j < records.size && records[j].type == REC_CONTINUE) {
                        chunks.add(records[j].payload)
                        j++
                    }
                    sharedStrings = parseSst(chunks)
                    i = j - 1
                }
            }
            i++
        }

        val sheets = ArrayList<SheetData>()
        if (boundSheets.isNotEmpty()) {
            val offsetToIndex = HashMap<Int, Int>()
            records.forEachIndexed { idx, rec -> offsetToIndex[rec.offset] = idx }

            for (bs in boundSheets) {
                val startIdx = offsetToIndex[bs.streamOffset] ?: continue
                sheets.add(parseSheetRecords(bs.name, records, startIdx, sharedStrings))
            }
        }

        if (sheets.isEmpty()) {
            // Fallback: scan for second+ BOF worksheet blocks
            var idx = 0
            var sheetCounter = 1
            while (idx < records.size) {
                if (records[idx].type == REC_BOF && records[idx].payload.size >= 4) {
                    val subType = ByteBuffer.wrap(records[idx].payload).order(ByteOrder.LITTLE_ENDIAN).getShort(2).toInt() and 0xFFFF
                    if (subType == 0x0010) {
                        sheets.add(parseSheetRecords("Sheet $sheetCounter", records, idx, sharedStrings))
                        sheetCounter++
                    }
                }
                idx++
            }
        }

        return ParsedDocument.Spreadsheet(
            fileName = fileName,
            documentType = DocumentType.XLS,
            fileSizeBytes = bytes.size.toLong(),
            sheets = sheets
        )
    }

    private fun readRecords(stream: ByteArray): List<BiffRecord> {
        val list = ArrayList<BiffRecord>()
        val buf = ByteBuffer.wrap(stream).order(ByteOrder.LITTLE_ENDIAN)
        var pos = 0
        while (pos + 4 <= stream.size) {
            val type = buf.getShort(pos).toInt() and 0xFFFF
            val len = buf.getShort(pos + 2).toInt() and 0xFFFF
            if (len < 0 || pos + 4 + len > stream.size) break
            val payload = stream.copyOfRange(pos + 4, pos + 4 + len)
            list.add(BiffRecord(type, pos, payload))
            pos += 4 + len
        }
        return list
    }

    private fun parseBoundSheet(payload: ByteArray): BoundSheet? {
        if (payload.size < 8) return null
        val buf = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        val bofOffset = buf.getInt(0)
        val cch = payload[6].toInt() and 0xFF
        val flags = payload[7].toInt() and 0xFF
        val isUtf16 = (flags and 0x01) != 0
        val name = readBiffShortString(payload, 8, cch, isUtf16)
        return BoundSheet(name.ifBlank { "Sheet" }, bofOffset)
    }

    private fun parseSst(chunks: List<ByteArray>): List<String> {
        if (chunks.isEmpty() || chunks[0].size < 8) return emptyList()
        val firstBuf = ByteBuffer.wrap(chunks[0]).order(ByteOrder.LITTLE_ENDIAN)
        val uniqueCount = firstBuf.getInt(4).coerceIn(0, 500_000)
        val result = ArrayList<String>(uniqueCount)

        var chunkIdx = 0
        var pos = 8

        fun ensureAvailable(): Boolean {
            while (chunkIdx < chunks.size && pos >= chunks[chunkIdx].size) {
                chunkIdx++
                pos = 0
            }
            return chunkIdx < chunks.size
        }

        fun readByte(): Int {
            if (!ensureAvailable()) return -1
            return chunks[chunkIdx][pos++].toInt() and 0xFF
        }

        fun readUShort(): Int {
            val b0 = readByte()
            val b1 = readByte()
            if (b0 < 0 || b1 < 0) return -1
            return b0 or (b1 shl 8)
        }

        fun readInt(): Int {
            val b0 = readByte()
            val b1 = readByte()
            val b2 = readByte()
            val b3 = readByte()
            if (b3 < 0) return 0
            return b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
        }

        fun skipBytes(count: Int) {
            var remaining = count
            while (remaining > 0 && ensureAvailable()) {
                val avail = chunks[chunkIdx].size - pos
                val step = remaining.coerceAtMost(avail)
                pos += step
                remaining -= step
            }
        }

        for (sIdx in 0 until uniqueCount) {
            val charCount = readUShort()
            val flags = readByte()
            if (charCount < 0 || flags < 0) break
            var isUtf16 = (flags and 0x01) != 0
            val hasAsian = (flags and 0x04) != 0
            val hasRich = (flags and 0x08) != 0
            val richRuns = if (hasRich) readUShort().coerceAtLeast(0) else 0
            val asianBytes = if (hasAsian) readInt().coerceAtLeast(0) else 0

            val sb = StringBuilder(charCount)
            var charsLeft = charCount
            while (charsLeft > 0) {
                if (pos >= chunks[chunkIdx].size) {
                    chunkIdx++
                    if (chunkIdx >= chunks.size) break
                    // First byte of CONTINUE record in SST indicates UTF-16LE (1) or compressed (0)
                    val contFlags = chunks[chunkIdx][0].toInt() and 0xFF
                    isUtf16 = (contFlags and 0x01) != 0
                    pos = 1
                }
                val bytesAvail = chunks[chunkIdx].size - pos
                if (isUtf16) {
                    val charsHere = (bytesAvail / 2).coerceAtMost(charsLeft)
                    if (charsHere == 0) {
                        pos = chunks[chunkIdx].size
                        continue
                    }
                    sb.append(String(chunks[chunkIdx], pos, charsHere * 2, StandardCharsets.UTF_16LE))
                    pos += charsHere * 2
                    charsLeft -= charsHere
                } else {
                    val charsHere = bytesAvail.coerceAtMost(charsLeft)
                    sb.append(String(chunks[chunkIdx], pos, charsHere, CP1252))
                    pos += charsHere
                    charsLeft -= charsHere
                }
            }
            if (richRuns > 0) skipBytes(richRuns * 4)
            if (asianBytes > 0) skipBytes(asianBytes)
            result.add(sb.toString())
        }
        return result
    }

    private fun parseSheetRecords(
        name: String,
        records: List<BiffRecord>,
        startIdx: Int,
        sharedStrings: List<String>
    ): SheetData {
        val cells = LinkedHashMap<CellCoord, CellValue>()
        var maxRow = 0
        var maxCol = 0
        var lastFormulaCoord: CellCoord? = null

        var i = startIdx
        while (i < records.size) {
            val rec = records[i]
            if (i > startIdx && rec.type == REC_EOF) break
            val p = rec.payload
            val buf = ByteBuffer.wrap(p).order(ByteOrder.LITTLE_ENDIAN)

            when (rec.type) {
                REC_LABELSST -> if (p.size >= 10) {
                    val row = buf.getShort(0).toInt() and 0xFFFF
                    val col = buf.getShort(2).toInt() and 0xFFFF
                    val sstIdx = buf.getInt(6)
                    val text = sharedStrings.getOrNull(sstIdx) ?: ""
                    cells[CellCoord(row, col)] = CellValue(displayText = text)
                    maxRow = maxOf(maxRow, row + 1)
                    maxCol = maxOf(maxCol, col + 1)
                }
                REC_NUMBER -> if (p.size >= 14) {
                    val row = buf.getShort(0).toInt() and 0xFFFF
                    val col = buf.getShort(2).toInt() and 0xFFFF
                    val num = buf.getDouble(6)
                    cells[CellCoord(row, col)] = CellValue(XlsxParser.formatNumber(num), isNumeric = true)
                    maxRow = maxOf(maxRow, row + 1)
                    maxCol = maxOf(maxCol, col + 1)
                }
                REC_RK -> if (p.size >= 10) {
                    val row = buf.getShort(0).toInt() and 0xFFFF
                    val col = buf.getShort(2).toInt() and 0xFFFF
                    val num = decodeRk(buf.getInt(6))
                    cells[CellCoord(row, col)] = CellValue(XlsxParser.formatNumber(num), isNumeric = true)
                    maxRow = maxOf(maxRow, row + 1)
                    maxCol = maxOf(maxCol, col + 1)
                }
                REC_MULRK -> if (p.size >= 10) {
                    val row = buf.getShort(0).toInt() and 0xFFFF
                    val colFirst = buf.getShort(2).toInt() and 0xFFFF
                    val count = (p.size - 6) / 6
                    for (k in 0 until count) {
                        val col = colFirst + k
                        val num = decodeRk(buf.getInt(4 + k * 6 + 2))
                        cells[CellCoord(row, col)] = CellValue(XlsxParser.formatNumber(num), isNumeric = true)
                        maxCol = maxOf(maxCol, col + 1)
                    }
                    maxRow = maxOf(maxRow, row + 1)
                }
                REC_LABEL, REC_RSTRING -> if (p.size >= 9) {
                    val row = buf.getShort(0).toInt() and 0xFFFF
                    val col = buf.getShort(2).toInt() and 0xFFFF
                    val cch = buf.getShort(6).toInt() and 0xFFFF
                    val flags = p[8].toInt() and 0xFF
                    val text = readBiffShortString(p, 9, cch, (flags and 0x01) != 0)
                    cells[CellCoord(row, col)] = CellValue(displayText = text)
                    maxRow = maxOf(maxRow, row + 1)
                    maxCol = maxOf(maxCol, col + 1)
                }
                REC_BOOLERR -> if (p.size >= 8) {
                    val row = buf.getShort(0).toInt() and 0xFFFF
                    val col = buf.getShort(2).toInt() and 0xFFFF
                    val bVal = p[6].toInt() and 0xFF
                    val isErr = (p[7].toInt() and 0xFF) != 0
                    val text = if (isErr) "#ERR" else if (bVal != 0) "TRUE" else "FALSE"
                    cells[CellCoord(row, col)] = CellValue(displayText = text)
                    maxRow = maxOf(maxRow, row + 1)
                    maxCol = maxOf(maxCol, col + 1)
                }
                REC_FORMULA -> if (p.size >= 14) {
                    val row = buf.getShort(0).toInt() and 0xFFFF
                    val col = buf.getShort(2).toInt() and 0xFFFF
                    val coord = CellCoord(row, col)
                    val marker = buf.getShort(12).toInt() and 0xFFFF
                    if (marker == 0xFFFF) {
                        val kind = p[6].toInt() and 0xFF
                        when (kind) {
                            0 -> lastFormulaCoord = coord // string result follows in REC_STRING
                            1 -> cells[coord] = CellValue(if ((p[8].toInt() and 0xFF) != 0) "TRUE" else "FALSE")
                            2 -> cells[coord] = CellValue("#ERR")
                            3 -> cells[coord] = CellValue("")
                        }
                    } else {
                        val num = buf.getDouble(6)
                        cells[coord] = CellValue(XlsxParser.formatNumber(num), isNumeric = true)
                    }
                    maxRow = maxOf(maxRow, row + 1)
                    maxCol = maxOf(maxCol, col + 1)
                }
                REC_STRING -> if (p.size >= 3 && lastFormulaCoord != null) {
                    val cch = buf.getShort(0).toInt() and 0xFFFF
                    val flags = p[2].toInt() and 0xFF
                    val text = readBiffShortString(p, 3, cch, (flags and 0x01) != 0)
                    cells[lastFormulaCoord] = CellValue(displayText = text)
                    lastFormulaCoord = null
                }
            }
            if (rec.type != REC_FORMULA) {
                if (rec.type != REC_STRING) lastFormulaCoord = null
            }
            i++
        }

        return SheetData(
            name = name,
            rowCount = maxRow.coerceAtLeast(1),
            colCount = maxCol.coerceAtLeast(1),
            cells = cells
        )
    }

    private fun decodeRk(rk: Int): Double {
        val div100 = (rk and 0x01) != 0
        val isInt = (rk and 0x02) != 0
        val base = if (isInt) {
            (rk shr 2).toDouble()
        } else {
            val highBits = (rk and 0xFFFFFFFC.toInt()).toLong() shl 32
            java.lang.Double.longBitsToDouble(highBits)
        }
        return if (div100) base / 100.0 else base
    }

    private fun readBiffShortString(data: ByteArray, offset: Int, charCount: Int, isUtf16: Boolean): String {
        if (offset >= data.size || charCount <= 0) return ""
        return if (isUtf16) {
            val byteLen = (charCount * 2).coerceAtMost(data.size - offset) and 0x7FFFFFFE
            String(data, offset, byteLen, StandardCharsets.UTF_16LE)
        } else {
            val byteLen = charCount.coerceAtMost(data.size - offset)
            String(data, offset, byteLen, CP1252)
        }
    }
}
