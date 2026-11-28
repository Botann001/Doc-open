package com.example.docopen.parser

import com.example.docopen.model.CellCoord
import com.example.docopen.model.CellValue
import com.example.docopen.model.DocumentType
import com.example.docopen.model.ParsedDocument
import com.example.docopen.model.SheetData
import org.w3c.dom.Element
import java.text.DecimalFormat
import java.time.LocalDate
import java.time.format.DateTimeFormatter

object XlsxParser {

    private val numberFormat = DecimalFormat("#,##0.######")
    private val dateFormatter = DateTimeFormatter.ofPattern("dd/MM/yyyy")

    fun parse(fileName: String, bytes: ByteArray): ParsedDocument.Spreadsheet {
        val entries = ZipXmlHelper.unzipAll(bytes)
        val workbookBytes = entries["xl/workbook.xml"]
            ?: throw IllegalArgumentException("File XLSX tidak memiliki xl/workbook.xml")

        val sharedStrings = parseSharedStrings(entries["xl/sharedStrings.xml"])
        val dateStyleIndices = parseDateStyleIndices(entries["xl/styles.xml"])
        val rels = ZipXmlHelper.parseRelationships(entries["xl/_rels/workbook.xml.rels"])

        val wbDoc = ZipXmlHelper.parseXml(workbookBytes)
        val sheetsEl = wbDoc.documentElement.firstChildElement("sheets")
        val sheetEls = sheetsEl?.childElements("sheet").orEmpty()

        val sheets = ArrayList<SheetData>()
        for ((idx, sheetEl) in sheetEls.withIndex()) {
            val sheetName = sheetEl.getAttribute("name").ifBlank { "Sheet ${idx + 1}" }
            val rId = sheetEl.attrAnyNs("id")
            val target = rId?.let { rels[it] } ?: "worksheets/sheet${idx + 1}.xml"
            val path = ZipXmlHelper.resolveZipTarget("xl", target)
            val sheetBytes = entries[path] ?: continue
            sheets.add(parseWorksheet(sheetName, sheetBytes, sharedStrings, dateStyleIndices))
        }

        if (sheets.isEmpty()) {
            val fallbackKeys = entries.keys.filter { it.startsWith("xl/worksheets/sheet") && it.endsWith(".xml") }.sorted()
            for ((idx, key) in fallbackKeys.withIndex()) {
                val sheetBytes = entries[key] ?: continue
                sheets.add(parseWorksheet("Sheet ${idx + 1}", sheetBytes, sharedStrings, dateStyleIndices))
            }
        }

        return ParsedDocument.Spreadsheet(
            fileName = fileName,
            documentType = DocumentType.XLSX,
            fileSizeBytes = bytes.size.toLong(),
            sheets = sheets
        )
    }

    private fun parseSharedStrings(bytes: ByteArray?): List<String> {
        if (bytes == null) return emptyList()
        val doc = ZipXmlHelper.parseXml(bytes)
        val result = ArrayList<String>()
        for (si in doc.documentElement.childElements("si")) {
            val t = si.firstChildElement("t")
            if (t != null) {
                result.add(t.textContent ?: "")
            } else {
                val sb = StringBuilder()
                for (r in si.childElements("r")) {
                    sb.append(r.firstChildElement("t")?.textContent ?: "")
                }
                result.add(sb.toString())
            }
        }
        return result
    }

    private fun parseDateStyleIndices(bytes: ByteArray?): Set<Int> {
        if (bytes == null) return emptySet()
        val doc = ZipXmlHelper.parseXml(bytes)
        val customNumFmts = HashMap<Int, String>()
        doc.documentElement.firstChildElement("numFmts")?.childElements("numFmt")?.forEach { nf ->
            val id = nf.getAttribute("numFmtId").toIntOrNull()
            val code = nf.getAttribute("formatCode")
            if (id != null && code.isNotBlank()) {
                customNumFmts[id] = code
            }
        }

        val dateXfIndices = HashSet<Int>()
        val cellXfs = doc.documentElement.firstChildElement("cellXfs")?.childElements("xf").orEmpty()
        cellXfs.forEachIndexed { idx, xf ->
            val fmtId = xf.getAttribute("numFmtId").toIntOrNull() ?: return@forEachIndexed
            val isBuiltInDate = fmtId in 14..22 || fmtId in 45..47
            val customCode = customNumFmts[fmtId]?.lowercase()
            val isCustomDate = customCode != null &&
                (customCode.contains("yy") || customCode.contains("dd") || customCode.contains("mm/"))
            if (isBuiltInDate || isCustomDate) {
                dateXfIndices.add(idx)
            }
        }
        return dateXfIndices
    }

    private fun parseWorksheet(
        name: String,
        bytes: ByteArray,
        sharedStrings: List<String>,
        dateStyleIndices: Set<Int>
    ): SheetData {
        val doc = ZipXmlHelper.parseXml(bytes)
        val sheetDataEl = doc.documentElement.firstChildElement("sheetData")
            ?: return SheetData(name, 0, 0, emptyMap())

        val cells = LinkedHashMap<CellCoord, CellValue>()
        var maxRow = 0
        var maxCol = 0

        for (rowEl in sheetDataEl.childElements("row")) {
            val rowAttr = rowEl.getAttribute("r").toIntOrNull()
            val rowIdxFallback = if (rowAttr != null) rowAttr - 1 else maxRow

            var nextColFallback = 0
            for (cEl in rowEl.childElements("c")) {
                val ref = cEl.getAttribute("r")
                val coord = if (ref.isNotBlank()) {
                    parseCellRef(ref) ?: CellCoord(rowIdxFallback, nextColFallback)
                } else {
                    CellCoord(rowIdxFallback, nextColFallback)
                }
                nextColFallback = coord.col + 1

                val value = extractCellValue(cEl, sharedStrings, dateStyleIndices)
                if (value != null) {
                    cells[coord] = value
                    if (coord.row + 1 > maxRow) maxRow = coord.row + 1
                    if (coord.col + 1 > maxCol) maxCol = coord.col + 1
                }
            }
        }

        return SheetData(
            name = name,
            rowCount = maxRow.coerceAtLeast(1),
            colCount = maxCol.coerceAtLeast(1),
            cells = cells
        )
    }

    private fun extractCellValue(
        cEl: Element,
        sharedStrings: List<String>,
        dateStyleIndices: Set<Int>
    ): CellValue? {
        val type = cEl.getAttribute("t")
        val styleIdx = cEl.getAttribute("s").toIntOrNull()
        val formulaText = cEl.firstChildElement("f")?.textContent?.takeIf { it.isNotBlank() }?.let { "=$it" }
        val vText = cEl.firstChildElement("v")?.textContent

        return when (type) {
            "s" -> {
                val idx = vText?.toIntOrNull() ?: return null
                val text = sharedStrings.getOrNull(idx) ?: ""
                CellValue(displayText = text, rawFormula = formulaText)
            }
            "inlineStr" -> {
                val isEl = cEl.firstChildElement("is")
                val text = isEl?.firstChildElement("t")?.textContent
                    ?: isEl?.childElements("r")?.joinToString("") { it.firstChildElement("t")?.textContent ?: "" }
                    ?: ""
                CellValue(displayText = text, rawFormula = formulaText)
            }
            "b" -> {
                val b = if (vText == "1") "TRUE" else "FALSE"
                CellValue(displayText = b, rawFormula = formulaText)
            }
            "str", "e" -> {
                CellValue(displayText = vText ?: "", rawFormula = formulaText)
            }
            else -> {
                if (vText.isNullOrBlank()) {
                    formulaText?.let { CellValue(displayText = it, rawFormula = it) }
                } else {
                    val num = vText.toDoubleOrNull()
                    if (num != null && styleIdx != null && styleIdx in dateStyleIndices && num >= 1.0 && num < 100000.0) {
                        val dateText = excelSerialToDate(num)
                        CellValue(displayText = dateText, rawFormula = formulaText, isNumeric = false)
                    } else if (num != null) {
                        val formatted = formatNumber(num)
                        CellValue(displayText = formatted, rawFormula = formulaText, isNumeric = true)
                    } else {
                        CellValue(displayText = vText, rawFormula = formulaText)
                    }
                }
            }
        }
    }

    internal fun formatNumber(num: Double): String {
        if (num.isNaN() || num.isInfinite()) return num.toString()
        val longVal = num.toLong()
        return if (num == longVal.toDouble() && kotlin.math.abs(num) < 1e15) {
            longVal.toString()
        } else {
            numberFormat.format(num)
        }
    }

    private fun excelSerialToDate(serial: Double): String {
        val days = serial.toLong()
        val adjustedDays = if (days > 59) days - 1 else days // Excel 1900 leap-year bug
        val date = LocalDate.of(1899, 12, 31).plusDays(adjustedDays)
        return date.format(dateFormatter)
    }

    internal fun parseCellRef(ref: String): CellCoord? {
        var col = 0
        var rowStart = -1
        for (i in ref.indices) {
            val ch = ref[i]
            if (ch in 'A'..'Z' || ch in 'a'..'z') {
                col = col * 26 + (ch.uppercaseChar() - 'A' + 1)
            } else if (ch in '0'..'9') {
                rowStart = i
                break
            }
        }
        if (rowStart <= 0 || col <= 0) return null
        val row = ref.substring(rowStart).toIntOrNull() ?: return null
        return CellCoord(row - 1, col - 1)
    }
}
