package com.example.docopen.data

import android.content.Context
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import com.example.docopen.model.DocumentType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class SampleDocumentItem(
    val file: File,
    val title: String,
    val subtitle: String,
    val documentType: DocumentType
)

object SampleDocumentsGenerator {

    suspend fun ensureSamples(context: Context): List<SampleDocumentItem> = withContext(Dispatchers.IO) {
        val dir = File(context.filesDir, "samples").apply { mkdirs() }

        val pdfFile = File(dir, "Panduan_DocOpen.pdf")
        if (!pdfFile.exists()) createSamplePdf(pdfFile)

        val docxFile = File(dir, "Laporan_Proyek.docx")
        if (!docxFile.exists()) createSampleDocx(docxFile)

        val xlsxFile = File(dir, "Anggaran_2026.xlsx")
        if (!xlsxFile.exists()) createSampleXlsx(xlsxFile)

        val pptxFile = File(dir, "Presentasi_Produk.pptx")
        if (!pptxFile.exists()) createSamplePptx(pptxFile)

        val txtFile = File(dir, "Catatan_Rilis.txt")
        if (!txtFile.exists()) createSampleTxt(txtFile)

        listOf(
            SampleDocumentItem(pdfFile, "Panduan_DocOpen.pdf", "Contoh dokumen PDF 2 halaman", DocumentType.PDF),
            SampleDocumentItem(docxFile, "Laporan_Proyek.docx", "Contoh dokumen Word + tabel", DocumentType.DOCX),
            SampleDocumentItem(xlsxFile, "Anggaran_2026.xlsx", "Contoh spreadsheet 2 sheet", DocumentType.XLSX),
            SampleDocumentItem(pptxFile, "Presentasi_Produk.pptx", "Contoh slide presentasi 3 halaman", DocumentType.PPTX),
            SampleDocumentItem(txtFile, "Catatan_Rilis.txt", "Contoh file teks UTF-8", DocumentType.TXT)
        )
    }

    private fun createSamplePdf(target: File) {
        val pdf = PdfDocument()
        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(26, 75, 140)
            textSize = 24f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(45, 55, 72)
            textSize = 14f
        }
        val accentPaint = Paint().apply {
            color = Color.rgb(219, 234, 254)
        }

        val page1 = pdf.startPage(PdfDocument.PageInfo.Builder(595, 842, 1).create())
        page1.canvas.drawColor(Color.WHITE)
        page1.canvas.drawRect(40f, 40f, 555f, 110f, accentPaint)
        page1.canvas.drawText("Panduan Pengguna DocOpen", 56f, 84f, titlePaint)
        val linesP1 = listOf(
            "DocOpen adalah aplikasi pembaca dokumen Android serbaguna.",
            "",
            "Format yang didukung:",
            "• PDF (.pdf) dengan zoom cubit & navigasi halaman",
            "• Word (.doc & .docx) dengan heading, format teks, dan tabel",
            "• Excel (.xls & .xlsx) dengan tab sheet & inspektor sel",
            "• PowerPoint (.ppt & .pptx) dengan slide & catatan pembicara",
            "• Teks (.txt, .csv, .md, .json, .xml) dengan pencarian & tema baca"
        )
        linesP1.forEachIndexed { idx, line ->
            page1.canvas.drawText(line, 48f, 160f + idx * 28f, bodyPaint)
        }
        pdf.finishPage(page1)

        val page2 = pdf.startPage(PdfDocument.PageInfo.Builder(595, 842, 2).create())
        page2.canvas.drawColor(Color.WHITE)
        page2.canvas.drawText("Halaman 2 — Tips Navigasi", 48f, 76f, titlePaint)
        val linesP2 = listOf(
            "1. Ketuk dua kali atau cubit layar untuk memperbesar PDF.",
            "2. Buka file langsung dari WhatsApp, Files, atau Gmail via 'Open With'.",
            "3. Tandai dokumen penting dengan ikon bintang agar selalu di atas."
        )
        linesP2.forEachIndexed { idx, line ->
            page2.canvas.drawText(line, 48f, 130f + idx * 30f, bodyPaint)
        }
        pdf.finishPage(page2)

        FileOutputStream(target).use { pdf.writeTo(it) }
        pdf.close()
    }

    private fun createSampleTxt(target: File) {
        val content = """
            DocOpen v1.0.0 — Catatan Rilis
            =====================================

            Fitur Utama:
            1. Pembaca PDF native beresolusi tinggi (pinch-to-zoom & pindah halaman).
            2. Pembaca Word (.doc & .docx) mendukung heading, daftar poin, dan tabel.
            3. Pembaca Excel (.xls & .xlsx) mendukung banyak sheet dan inspektor rumus.
            4. Pembaca PowerPoint (.ppt & .pptx) mendukung carousel slide & speaker notes.
            5. Pembaca Teks (.txt, .md, .csv, .json, .xml) dengan mode Terang / Sepia / Gelap.

            Tips:
            Gunakan tombol pencarian (ikon kaca pembesar) di bagian atas layar untuk
            menemukan kata kunci di dalam dokumen secara cepat.
        """.trimIndent()
        target.writeText(content, StandardCharsets.UTF_8)
    }

    private fun createSampleDocx(target: File) {
        val documentXml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:body>
                <w:p>
                  <w:pPr><w:pStyle w:val="Heading1"/></w:pPr>
                  <w:r><w:t>Laporan Ringkas Proyek Q4</w:t></w:r>
                </w:p>
                <w:p>
                  <w:r><w:t>Dokumen ini adalah contoh file </w:t></w:r>
                  <w:r><w:rPr><w:b/></w:rPr><w:t>DOCX</w:t></w:r>
                  <w:r><w:t> yang dibuat otomatis untuk menguji tampilan paragraf, </w:t></w:r>
                  <w:r><w:rPr><w:i/></w:rPr><w:t>teks miring</w:t></w:r>
                  <w:r><w:t>, </w:t></w:r>
                  <w:r><w:rPr><w:u w:val="single"/></w:rPr><w:t>garis bawah</w:t></w:r>
                  <w:r><w:t>, daftar poin, dan tabel.</w:t></w:r>
                </w:p>
                <w:p>
                  <w:pPr><w:pStyle w:val="Heading2"/></w:pPr>
                  <w:r><w:t>Poin Pencapaian</w:t></w:r>
                </w:p>
                <w:p>
                  <w:pPr><w:numPr><w:ilvl w:val="0"/><w:numId w:val="1"/></w:numPr></w:pPr>
                  <w:r><w:t>Integrasi pembaca DOC, PPT, XLS, PDF, dan TXT selesai.</w:t></w:r>
                </w:p>
                <w:p>
                  <w:pPr><w:numPr><w:ilvl w:val="0"/><w:numId w:val="1"/></w:numPr></w:pPr>
                  <w:r><w:t>Pencarian teks dalam dokumen berfungsi cepat dan responsif.</w:t></w:r>
                </w:p>
                <w:tbl>
                  <w:tr>
                    <w:tc><w:p><w:r><w:rPr><w:b/></w:rPr><w:t>Modul</w:t></w:r></w:p></w:tc>
                    <w:tc><w:p><w:r><w:rPr><w:b/></w:rPr><w:t>Format</w:t></w:r></w:p></w:tc>
                    <w:tc><w:p><w:r><w:rPr><w:b/></w:rPr><w:t>Status</w:t></w:r></w:p></w:tc>
                  </w:tr>
                  <w:tr>
                    <w:tc><w:p><w:r><w:t>Word Reader</w:t></w:r></w:p></w:tc>
                    <w:tc><w:p><w:r><w:t>.doc / .docx</w:t></w:r></w:p></w:tc>
                    <w:tc><w:p><w:r><w:t>Aktif</w:t></w:r></w:p></w:tc>
                  </w:tr>
                  <w:tr>
                    <w:tc><w:p><w:r><w:t>Sheet Reader</w:t></w:r></w:p></w:tc>
                    <w:tc><w:p><w:r><w:t>.xls / .xlsx</w:t></w:r></w:p></w:tc>
                    <w:tc><w:r/><w:p><w:r><w:t>Aktif</w:t></w:r></w:p></w:tc>
                  </w:tr>
                </w:tbl>
              </w:body>
            </w:document>
        """.trimIndent()
        writeZip(target, mapOf("word/document.xml" to documentXml))
    }

    private fun createSampleXlsx(target: File) {
        val workbookXml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"
                      xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
              <sheets>
                <sheet name="Anggaran" sheetId="1" r:id="rId1"/>
                <sheet name="Ringkasan" sheetId="2" r:id="rId2"/>
              </sheets>
            </workbook>
        """.trimIndent()
        val relsXml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
              <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet2.xml"/>
            </Relationships>
        """.trimIndent()
        val sheet1Xml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
              <sheetData>
                <row r="1">
                  <c r="A1" t="inlineStr"><is><t>Kategori</t></is></c>
                  <c r="B1" t="inlineStr"><is><t>Q1</t></is></c>
                  <c r="C1" t="inlineStr"><is><t>Q2</t></is></c>
                  <c r="D1" t="inlineStr"><is><t>Total</t></is></c>
                </row>
                <row r="2">
                  <c r="A2" t="inlineStr"><is><t>Infrastruktur Cloud</t></is></c>
                  <c r="B2"><v>12500000</v></c>
                  <c r="C2"><v>14200000</v></c>
                  <c r="D2"><f>SUM(B2:C2)</f><v>26700000</v></c>
                </row>
                <row r="3">
                  <c r="A3" t="inlineStr"><is><t>Desain &amp; Riset</t></is></c>
                  <c r="B3"><v>8000000</v></c>
                  <c r="C3"><v>9500000</v></c>
                  <c r="D3"><f>SUM(B3:C3)</f><v>17500000</v></c>
                </row>
                <row r="4">
                  <c r="A4" t="inlineStr"><is><t>Total Keseluruhan</t></is></c>
                  <c r="B4"><f>SUM(B2:B3)</f><v>20500000</v></c>
                  <c r="C4"><f>SUM(C2:C3)</f><v>23700000</v></c>
                  <c r="D4"><f>SUM(D2:D3)</f><v>44200000</v></c>
                </row>
              </sheetData>
            </worksheet>
        """.trimIndent()
        val sheet2Xml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
              <sheetData>
                <row r="1">
                  <c r="A1" t="inlineStr"><is><t>Status Persetujuan</t></is></c>
                  <c r="B1" t="inlineStr"><is><t>Disetujui</t></is></c>
                </row>
                <row r="2">
                  <c r="A2" t="inlineStr"><is><t>Catatan</t></is></c>
                  <c r="B2" t="inlineStr"><is><t>Ketuk sel mana saja untuk melihat rumus</t></is></c>
                </row>
              </sheetData>
            </worksheet>
        """.trimIndent()
        writeZip(
            target,
            mapOf(
                "xl/workbook.xml" to workbookXml,
                "xl/_rels/workbook.xml.rels" to relsXml,
                "xl/worksheets/sheet1.xml" to sheet1Xml,
                "xl/worksheets/sheet2.xml" to sheet2Xml
            )
        )
    }

    private fun createSamplePptx(target: File) {
        val presXml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <p:presentation xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                            xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
              <p:sldIdLst>
                <p:sldId id="256" r:id="rId1"/>
                <p:sldId id="257" r:id="rId2"/>
                <p:sldId id="258" r:id="rId3"/>
              </p:sldIdLst>
              <p:sldSz cx="9144000" cy="5143500"/>
            </p:presentation>
        """.trimIndent()
        val presRels = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides/slide1.xml"/>
              <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides/slide2.xml"/>
              <Relationship Id="rId3" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides/slide3.xml"/>
            </Relationships>
        """.trimIndent()
        val slide1 = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                   xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
              <p:cSld>
                <p:bg><p:bgPr><a:solidFill><a:srgbClr val="1E3A8A"/></a:solidFill></p:bgPr></p:bg>
                <p:spTree>
                  <p:sp>
                    <p:nvSpPr><p:nvPr><p:ph type="ctrTitle"/></p:nvPr></p:nvSpPr>
                    <p:txBody><a:p><a:r><a:rPr sz="3200"><a:solidFill><a:srgbClr val="FFFFFF"/></a:solidFill></a:rPr><a:t>Presentasi Produk DocOpen</a:t></a:r></a:p></p:txBody>
                  </p:sp>
                  <p:sp>
                    <p:nvSpPr><p:nvPr><p:ph type="subTitle"/></p:nvPr></p:nvSpPr>
                    <p:txBody><a:p><a:r><a:rPr sz="1800"><a:solidFill><a:srgbClr val="DBEAFE"/></a:solidFill></a:rPr><a:t>Satu aplikasi untuk DOC, PPT, XLS, PDF, dan TXT</a:t></a:r></a:p></p:txBody>
                  </p:sp>
                </p:spTree>
              </p:cSld>
            </p:sld>
        """.trimIndent()
        val slide2 = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                   xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
              <p:cSld>
                <p:spTree>
                  <p:sp>
                    <p:nvSpPr><p:nvPr><p:ph type="title"/></p:nvPr></p:nvSpPr>
                    <p:txBody><a:p><a:r><a:t>Keunggulan Utama</a:t></a:r></a:p></p:txBody>
                  </p:sp>
                  <p:sp>
                    <p:nvSpPr><p:nvPr><p:ph type="body"/></p:nvPr></p:nvSpPr>
                    <p:txBody>
                      <a:p><a:pPr lvl="1"/><a:r><a:t>Ringan &amp; cepat tanpa perlu koneksi internet</a:t></a:r></a:p>
                      <a:p><a:pPr lvl="1"/><a:r><a:t>Mendukung format Office lama (.doc, .xls, .ppt) &amp; baru (.docx, .xlsx, .pptx)</a:t></a:r></a:p>
                      <a:p><a:pPr lvl="1"/><a:r><a:t>Pencarian teks dan dukungan catatan pembicara</a:t></a:r></a:p>
                    </p:txBody>
                  </p:sp>
                </p:spTree>
              </p:cSld>
            </p:sld>
        """.trimIndent()
        val slide3 = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                   xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
              <p:cSld>
                <p:spTree>
                  <p:sp>
                    <p:nvSpPr><p:nvPr><p:ph type="title"/></p:nvPr></p:nvSpPr>
                    <p:txBody><a:p><a:r><a:t>Terima Kasih!</a:t></a:r></a:p></p:txBody>
                  </p:sp>
                  <p:sp>
                    <p:nvSpPr><p:nvPr><p:ph type="body"/></p:nvPr></p:nvSpPr>
                    <p:txBody><a:p><a:r><a:t>Geser ke kiri atau kanan untuk berpindah slide.</a:t></a:r></a:p></p:txBody>
                  </p:sp>
                </p:spTree>
              </p:cSld>
            </p:sld>
        """.trimIndent()
        val slide2Rels = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/notesSlide" Target="../notesSlides/notesSlide2.xml"/>
            </Relationships>
        """.trimIndent()
        val notes2 = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <p:notes xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                     xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
              <p:cSld><p:spTree><p:sp><p:txBody><a:p><a:r><a:t>Catatan pembicara: Tekankan bahwa seluruh proses berjalan offline di perangkat.</a:t></a:r></a:p></p:txBody></p:sp></p:spTree></p:cSld>
            </p:notes>
        """.trimIndent()
        writeZip(
            target,
            mapOf(
                "ppt/presentation.xml" to presXml,
                "ppt/_rels/presentation.xml.rels" to presRels,
                "ppt/slides/slide1.xml" to slide1,
                "ppt/slides/slide2.xml" to slide2,
                "ppt/slides/_rels/slide2.xml.rels" to slide2Rels,
                "ppt/notesSlides/notesSlide2.xml" to notes2,
                "ppt/slides/slide3.xml" to slide3
            )
        )
    }

    private fun writeZip(target: File, entries: Map<String, String>) {
        ZipOutputStream(FileOutputStream(target)).use { zos ->
            for ((name, xml) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(xml.toByteArray(StandardCharsets.UTF_8))
                zos.closeEntry()
            }
        }
    }
}
