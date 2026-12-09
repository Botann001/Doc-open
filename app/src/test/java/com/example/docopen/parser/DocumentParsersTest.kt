package com.example.docopen.parser

import com.example.docopen.model.CellCoord
import com.example.docopen.model.DocFontFamily
import com.example.docopen.model.DocumentType
import com.example.docopen.model.PageNumberFormat
import com.example.docopen.model.SlideElement
import com.example.docopen.model.TabAlign
import com.example.docopen.model.TabLeader
import com.example.docopen.model.TextAlignMode
import com.example.docopen.model.WordBlock
import com.example.docopen.model.splitWordBlocksIntoPages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DocumentParsersTest {

    @Test
    fun txtParser_handlesUtf8BomAndLineEndings() {
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        val textBytes = "Baris 1\r\nBaris 2\nBaris 3".toByteArray(StandardCharsets.UTF_8)
        val parsed = TxtParser.parse("catatan.txt", bom + textBytes)
        assertEquals(listOf("Baris 1", "Baris 2", "Baris 3"), parsed.lines)
        assertEquals("UTF-8", parsed.encodingName)
    }

    @Test
    fun docxParser_extractsHeadingsFormattingListsAndTables() {
        val docXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:body>
                <w:p><w:pPr><w:pStyle w:val="Heading1"/></w:pPr><w:r><w:t>Judul Utama</w:t></w:r></w:p>
                <w:p>
                  <w:pPr><w:numPr><w:ilvl w:val="0"/></w:numPr></w:pPr>
                  <w:r><w:rPr><w:b/></w:rPr><w:t>Tebal</w:t></w:r>
                  <w:r><w:t> biasa</w:t></w:r>
                </w:p>
                <w:tbl>
                  <w:tr>
                    <w:tc><w:p><w:r><w:t>Kolom A</w:t></w:r></w:p></w:tc>
                    <w:tc><w:p><w:r><w:t>Kolom B</w:t></w:r></w:p></w:tc>
                  </w:tr>
                </w:tbl>
              </w:body>
            </w:document>
        """.trimIndent()
        val zipBytes = buildZip(mapOf("word/document.xml" to docXml))
        val parsed = DocxParser.parse("test.docx", zipBytes)

        assertEquals(3, parsed.blocks.size)
        val h1 = parsed.blocks[0] as WordBlock.Paragraph
        assertEquals(1, h1.headingLevel)
        assertEquals("Judul Utama", h1.plainText)

        val item = parsed.blocks[1] as WordBlock.Paragraph
        assertEquals("• ", item.listPrefix)
        assertTrue(item.runs[0].bold)
        assertEquals("Tebal biasa", item.plainText)

        val table = parsed.blocks[2] as WordBlock.Table
        assertEquals("Kolom A", table.rows[0][0][0].plainText)
        assertEquals("Kolom B", table.rows[0][1][0].plainText)
        assertEquals(DocumentType.DOCX, DocumentLoader.detectTypeFromBytes(zipBytes, null))
    }

    @Test
    fun docxParser_handlesStylesNumberingPageBreakAndBorderlessTable() {
        val stylesXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:style w:type="paragraph" w:styleId="CoverTitle">
                <w:pPr><w:jc w:val="center"/></w:pPr>
                <w:rPr><w:b/><w:sz w:val="32"/></w:rPr>
              </w:style>
            </w:styles>
        """.trimIndent()
        val numberingXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <w:numbering xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:abstractNum w:abstractNumId="10">
                <w:lvl w:ilvl="0"><w:start w:val="1"/><w:numFmt w:val="decimal"/></w:lvl>
              </w:abstractNum>
              <w:num w:numId="5"><w:abstractNumId w:val="10"/></w:num>
            </w:numbering>
        """.trimIndent()
        val docXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:body>
                <w:p><w:pPr><w:pStyle w:val="CoverTitle"/></w:pPr><w:r><w:t>MAKALAH</w:t></w:r></w:p>
                <w:p><w:pPr><w:numPr><w:ilvl w:val="0"/><w:numId w:val="5"/></w:numPr></w:pPr><w:r><w:t>Bab Satu</w:t></w:r></w:p>
                <w:p><w:r><w:br w:type="page"/></w:r></w:p>
                <w:tbl>
                  <w:tblPr><w:tblBorders><w:top w:val="none"/><w:bottom w:val="none"/><w:left w:val="none"/><w:right w:val="none"/><w:insideH w:val="none"/><w:insideV w:val="none"/></w:tblBorders></w:tblPr>
                  <w:tr><w:tc><w:p><w:r><w:t>Nama</w:t></w:r></w:p></w:tc><w:tc><w:p><w:r><w:t>: Budi</w:t></w:r></w:p></w:tc></w:tr>
                </w:tbl>
              </w:body>
            </w:document>
        """.trimIndent()

        val zipBytes = buildZip(
            mapOf(
                "word/document.xml" to docXml,
                "word/styles.xml" to stylesXml,
                "word/numbering.xml" to numberingXml
            )
        )
        val parsed = DocxParser.parse("makalah.docx", zipBytes)
        val p0 = parsed.blocks[0] as WordBlock.Paragraph
        assertEquals(TextAlignMode.CENTER, p0.alignment)
        assertTrue(p0.runs[0].bold)
        assertEquals(16f, p0.runs[0].fontSizeSp)

        val p1 = parsed.blocks[1] as WordBlock.Paragraph
        assertEquals("1. ", p1.listPrefix)

        assertTrue(parsed.blocks[2] is WordBlock.PageBreak)

        val tbl = parsed.blocks[3] as WordBlock.Table
        assertEquals(false, tbl.hasBorders)
    }

    @Test
    fun docxParser_extractsDocDefaultsFontsMarginsSpacingAndHeadersFooters() {
        val stylesXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:docDefaults>
                <w:rPrDefault>
                  <w:rPr>
                    <w:rFonts w:ascii="Times New Roman" w:hAnsi="Times New Roman"/>
                    <w:sz w:val="24"/>
                  </w:rPr>
                </w:rPrDefault>
                <w:pPrDefault>
                  <w:pPr><w:spacing w:after="160" w:line="360" w:lineRule="auto"/></w:pPr>
                </w:pPrDefault>
              </w:docDefaults>
            </w:styles>
        """.trimIndent()
        val relsXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rIdH1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/header" Target="header1.xml"/>
              <Relationship Id="rIdF1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/footer" Target="footer1.xml"/>
            </Relationships>
        """.trimIndent()
        val headerXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <w:hdr xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:p><w:r><w:t>Header Makalah</w:t></w:r></w:p>
            </w:hdr>
        """.trimIndent()
        val footerXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <w:ftr xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:p><w:r><w:t>Footer Fakultas</w:t></w:r></w:p>
            </w:ftr>
        """.trimIndent()
        val docXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
                        xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
              <w:body>
                <w:p>
                  <w:r><w:t>Paragraf terlihat</w:t></w:r>
                  <w:r><w:rPr><w:vanish/></w:rPr><w:t>Tersembunyi</w:t></w:r>
                </w:p>
                <w:sectPr>
                  <w:headerReference w:type="default" r:id="rIdH1"/>
                  <w:footerReference w:type="default" r:id="rIdF1"/>
                  <w:pgSz w:w="11906" w:h="16838"/>
                  <w:pgMar w:top="1701" w:right="1701" w:bottom="1701" w:left="2268"/>
                </w:sectPr>
              </w:body>
            </w:document>
        """.trimIndent()

        val zipBytes = buildZip(
            mapOf(
                "word/document.xml" to docXml,
                "word/_rels/document.xml.rels" to relsXml,
                "word/styles.xml" to stylesXml,
                "word/header1.xml" to headerXml,
                "word/footer1.xml" to footerXml
            )
        )
        val parsed = DocxParser.parse("a4.docx", zipBytes)

        assertEquals(DocFontFamily.SERIF, parsed.pageSettings.defaultFontFamily)
        assertEquals(12f, parsed.pageSettings.defaultFontSizePt, 0.01f)
        assertEquals(595.3f, parsed.pageSettings.pageWidthPt, 0.1f)
        assertEquals(113.4f, parsed.pageSettings.marginLeftPt, 0.1f)

        val p0 = parsed.blocks[0] as WordBlock.Paragraph
        assertEquals("Paragraf terlihat", p0.plainText)
        assertEquals(1.5f, p0.lineSpacingMultiplier, 0.01f)
        assertEquals(DocFontFamily.SERIF, p0.runs[0].fontFamily)

        assertEquals("Header Makalah", (parsed.headerBlocks[0] as WordBlock.Paragraph).plainText)
        assertEquals("Footer Fakultas", (parsed.footerBlocks[0] as WordBlock.Paragraph).plainText)
    }

    @Test
    fun docxParser_isolatesFooterMediaAndSplitsOnLastRenderedPageBreak() {
        val docRelsXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="media/body.png"/>
              <Relationship Id="rIdF1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/footer" Target="footer1.xml"/>
            </Relationships>
        """.trimIndent()
        val footerXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <w:ftr xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
                   xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
                   xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
              <w:p><w:r><w:drawing><a:blip r:embed="rId1"/></w:drawing></w:r></w:p>
            </w:ftr>
        """.trimIndent()
        val docXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
                        xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
              <w:body>
                <w:p><w:r><w:t>Halaman Satu</w:t></w:r></w:p>
                <w:p><w:r><w:lastRenderedPageBreak/><w:t>Halaman Dua</w:t></w:r></w:p>
                <w:sectPr><w:footerReference w:type="default" r:id="rIdF1"/></w:sectPr>
              </w:body>
            </w:document>
        """.trimIndent()

        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            fun put(name: String, bytes: ByteArray) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(bytes)
                zos.closeEntry()
            }
            put("word/document.xml", docXml.toByteArray(StandardCharsets.UTF_8))
            put("word/_rels/document.xml.rels", docRelsXml.toByteArray(StandardCharsets.UTF_8))
            put("word/footer1.xml", footerXml.toByteArray(StandardCharsets.UTF_8))
            put("word/media/body.png", byteArrayOf(1, 2, 3, 4))
        }

        val parsed = DocxParser.parse("break.docx", out.toByteArray())
        // Footer has no rId1 in footer1.xml.rels, so it must NOT leak body's rId1 image!
        assertTrue(parsed.footerBlocks.none { it is WordBlock.Image })
        // lastRenderedPageBreak at start of "Halaman Dua" splits Halaman Satu and Halaman Dua cleanly
        assertEquals("Halaman Satu", (parsed.blocks[0] as WordBlock.Paragraph).plainText)
        assertTrue(parsed.blocks[1] is WordBlock.PageBreak)
        assertEquals("Halaman Dua", (parsed.blocks[2] as WordBlock.Paragraph).plainText)
    }

    @Test
    fun docxParser_resolvesBasedOnStylesTabsIndentAndPageField() {
        val stylesXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:style w:type="paragraph" w:styleId="Default">
                <w:rPr><w:rFonts w:ascii="Times New Roman"/><w:sz w:val="24"/></w:rPr>
              </w:style>
              <w:style w:type="paragraph" w:styleId="Heading1">
                <w:basedOn w:val="Default"/>
                <w:pPr><w:jc w:val="center"/></w:pPr>
                <w:rPr><w:b/><w:sz w:val="28"/></w:rPr>
              </w:style>
            </w:styles>
        """.trimIndent()
        val relsXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rIdF1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/footer" Target="footer1.xml"/>
            </Relationships>
        """.trimIndent()
        val footerXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <w:ftr xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:p>
                <w:pPr><w:jc w:val="center"/></w:pPr>
                <w:r><w:fldChar w:fldCharType="begin"/></w:r>
                <w:r><w:instrText xml:space="preserve"> PAGE \* MERGEFORMAT </w:instrText></w:r>
                <w:r><w:fldChar w:fldCharType="separate"/></w:r>
                <w:r><w:t>2</w:t></w:r>
                <w:r><w:fldChar w:fldCharType="end"/></w:r>
              </w:p>
            </w:ftr>
        """.trimIndent()
        val docXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
                        xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
              <w:body>
                <w:p><w:pPr><w:pStyle w:val="Heading1"/></w:pPr><w:r><w:t>DAFTAR ISI</w:t></w:r></w:p>
                <w:p>
                  <w:pPr>
                    <w:tabs><w:tab w:val="right" w:leader="dot" w:pos="9350"/></w:tabs>
                    <w:ind w:left="200" w:firstLine="720"/>
                  </w:pPr>
                  <w:r><w:t>BAB I</w:t></w:r>
                  <w:r><w:tab/></w:r>
                  <w:r><w:t>4</w:t></w:r>
                </w:p>
                <w:sectPr><w:footerReference w:type="default" r:id="rIdF1"/></w:sectPr>
              </w:body>
            </w:document>
        """.trimIndent()

        val zipBytes = buildZip(
            mapOf(
                "word/document.xml" to docXml,
                "word/_rels/document.xml.rels" to relsXml,
                "word/styles.xml" to stylesXml,
                "word/footer1.xml" to footerXml
            )
        )
        val parsed = DocxParser.parse("toc.docx", zipBytes)

        val h1 = parsed.blocks[0] as WordBlock.Paragraph
        assertTrue(h1.runs[0].bold)
        assertEquals(DocFontFamily.SERIF, h1.runs[0].fontFamily)
        assertEquals(14f, h1.runs[0].fontSizeSp)

        val toc = parsed.blocks[1] as WordBlock.Paragraph
        assertEquals("BAB I\t4", toc.plainText)
        assertEquals(10f, toc.indentLeftPt, 0.01f)
        assertEquals(36f, toc.firstLineIndentPt, 0.01f)
        assertEquals(TabAlign.RIGHT, toc.tabStops[0].align)
        assertEquals(TabLeader.DOT, toc.tabStops[0].leader)

        val footerPara = parsed.footerBlocks[0] as WordBlock.Paragraph
        assertEquals("{{PAGE_NUMBER}}", footerPara.plainText)
    }

    @Test
    fun docxParser_inheritsFooterAcrossMultiSectionAndReadsHangingIndent() {
        val numberingXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <w:numbering xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:abstractNum w:abstractNumId="1">
                <w:lvl w:ilvl="0">
                  <w:start w:val="1"/><w:numFmt w:val="upperRoman"/>
                  <w:pPr><w:ind w:left="1080" w:hanging="720"/></w:pPr>
                </w:lvl>
              </w:abstractNum>
              <w:num w:numId="1"><w:abstractNumId w:val="1"/></w:num>
            </w:numbering>
        """.trimIndent()
        val relsXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rIdF1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/footer" Target="footer1.xml"/>
            </Relationships>
        """.trimIndent()
        val footerXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <w:ftr xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:p><w:r><w:t>Halaman Footer</w:t></w:r></w:p>
            </w:ftr>
        """.trimIndent()
        val docXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
                        xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
              <w:body>
                <w:p>
                  <w:pPr><w:sectPr><w:footerReference w:type="default" r:id="rIdF1"/></w:sectPr></w:pPr>
                  <w:r><w:t>Bagian 1</w:t></w:r>
                </w:p>
                <w:p>
                  <w:pPr><w:numPr><w:ilvl w:val="0"/><w:numId w:val="1"/></w:numPr></w:pPr>
                  <w:r><w:t>Deskripsi Topik</w:t></w:r>
                </w:p>
                <w:sectPr><w:pgSz w:w="12240" w:h="15840"/></w:sectPr>
              </w:body>
            </w:document>
        """.trimIndent()

        val zipBytes = buildZip(
            mapOf(
                "word/document.xml" to docXml,
                "word/_rels/document.xml.rels" to relsXml,
                "word/numbering.xml" to numberingXml,
                "word/footer1.xml" to footerXml
            )
        )
        val parsed = DocxParser.parse("multisect.docx", zipBytes)
        assertEquals("Halaman Footer", (parsed.footerBlocks[0] as WordBlock.Paragraph).plainText)
        val sub = parsed.blocks[2] as WordBlock.Paragraph
        assertEquals("I. ", sub.listPrefix)
        assertEquals(54f, sub.indentLeftPt, 0.01f)
        assertEquals(36f, sub.hangingIndentPt, 0.01f)
    }

    @Test
    fun docxParser_resetsSubLevelNumberingAndSkipsBulletsOnPlainListParagraph() {
        val stylesXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:style w:type="paragraph" w:styleId="ListParagraph">
                <w:pPr><w:ind w:left="720"/></w:pPr>
              </w:style>
              <w:style w:type="paragraph" w:styleId="Heading2">
                <w:pPr><w:numPr><w:ilvl w:val="0"/><w:numId w:val="1"/></w:numPr></w:pPr>
              </w:style>
              <w:style w:type="paragraph" w:styleId="Heading3">
                <w:basedOn w:val="ListParagraph"/>
                <w:pPr><w:numPr><w:ilvl w:val="1"/><w:numId w:val="1"/></w:numPr></w:pPr>
              </w:style>
            </w:styles>
        """.trimIndent()
        val numberingXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <w:numbering xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:abstractNum w:abstractNumId="1">
                <w:lvl w:ilvl="0"><w:start w:val="1"/><w:numFmt w:val="upperRoman"/></w:lvl>
                <w:lvl w:ilvl="1"><w:start w:val="1"/><w:numFmt w:val="lowerLetter"/></w:lvl>
              </w:abstractNum>
              <w:num w:numId="1"><w:abstractNumId w:val="1"/></w:num>
            </w:numbering>
        """.trimIndent()
        val docXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:body>
                <w:p><w:pPr><w:pStyle w:val="Heading2"/></w:pPr><w:r><w:t>Model</w:t></w:r></w:p>
                <w:p><w:pPr><w:pStyle w:val="Heading3"/></w:pPr><w:r><w:t>Definisi</w:t></w:r></w:p>
                <w:p><w:pPr><w:pStyle w:val="Heading3"/></w:pPr><w:r><w:t>Tahapan</w:t></w:r></w:p>
                <w:p><w:pPr><w:pStyle w:val="Heading2"/></w:pPr><w:r><w:t>Flowchart</w:t></w:r></w:p>
                <w:p><w:pPr><w:pStyle w:val="Heading3"/></w:pPr><w:r><w:t>Berjalan</w:t></w:r></w:p>
                <w:p><w:pPr><w:pStyle w:val="ListParagraph"/></w:pPr><w:r><w:t>Deskripsi Sistem Lama:</w:t></w:r></w:p>
              </w:body>
            </w:document>
        """.trimIndent()

        val parsed = DocxParser.parse(
            "reset.docx",
            buildZip(
                mapOf(
                    "word/document.xml" to docXml,
                    "word/styles.xml" to stylesXml,
                    "word/numbering.xml" to numberingXml
                )
            )
        )
        val paras = parsed.blocks.filterIsInstance<WordBlock.Paragraph>()
        assertEquals("I. ", paras[0].listPrefix)
        assertEquals("a. ", paras[1].listPrefix)
        assertEquals("b. ", paras[2].listPrefix)
        assertEquals("II. ", paras[3].listPrefix)
        assertEquals("a. ", paras[4].listPrefix) // Must reset back to 'a.', not 'c.'!
        assertEquals(null, paras[5].listPrefix)  // ListParagraph without numPr must NOT get a fake bullet!
    }

    @Test
    fun xlsxParser_extractsSheetsSharedStringsFormulasAndDates() {
        val wbXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"
                      xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
              <sheets>
                <sheet name="Data" sheetId="1" r:id="rId1"/>
              </sheets>
            </workbook>
        """.trimIndent()
        val relsXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
            </Relationships>
        """.trimIndent()
        val sstXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
              <si><t>Produk</t></si>
              <si><t>Harga</t></si>
            </sst>
        """.trimIndent()
        val stylesXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
              <cellXfs count="2">
                <xf numFmtId="0"/>
                <xf numFmtId="14"/>
              </cellXfs>
            </styleSheet>
        """.trimIndent()
        val sheetXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
              <sheetData>
                <row r="1">
                  <c r="A1" t="s"><v>0</v></c>
                  <c r="B1" t="s"><v>1</v></c>
                  <c r="C1" t="inlineStr"><is><t>Tanggal</t></is></c>
                </row>
                <row r="2">
                  <c r="A2" t="inlineStr"><is><t>Buku</t></is></c>
                  <c r="B2"><f>10000*2</f><v>20000</v></c>
                  <c r="C2" s="1"><v>46023</v></c>
                </row>
              </sheetData>
            </worksheet>
        """.trimIndent()

        val zipBytes = buildZip(
            mapOf(
                "xl/workbook.xml" to wbXml,
                "xl/_rels/workbook.xml.rels" to relsXml,
                "xl/sharedStrings.xml" to sstXml,
                "xl/styles.xml" to stylesXml,
                "xl/worksheets/sheet1.xml" to sheetXml
            )
        )
        val parsed = XlsxParser.parse("data.xlsx", zipBytes)
        assertEquals(1, parsed.sheets.size)
        val sheet = parsed.sheets[0]
        assertEquals("Data", sheet.name)
        assertEquals("Produk", sheet.getCell(0, 0)?.displayText)
        assertEquals("Harga", sheet.getCell(0, 1)?.displayText)
        assertEquals("20000", sheet.getCell(1, 1)?.displayText)
        assertEquals("=10000*2", sheet.getCell(1, 1)?.rawFormula)
        assertEquals("01/01/2026", sheet.getCell(1, 2)?.displayText)
        assertEquals(CellCoord(11, 2), XlsxParser.parseCellRef("C12"))
        assertEquals(DocumentType.XLSX, DocumentLoader.detectTypeFromBytes(zipBytes, null))
    }

    @Test
    fun pptxParser_extractsSlidesBackgroundAndNotes() {
        val presXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <p:presentation xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                            xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
              <p:sldIdLst><p:sldId id="256" r:id="rId1"/></p:sldIdLst>
              <p:sldSz cx="9144000" cy="5143500"/>
            </p:presentation>
        """.trimIndent()
        val presRels = """
            <?xml version="1.0" encoding="UTF-8"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides/slide1.xml"/>
            </Relationships>
        """.trimIndent()
        val slide1 = """
            <?xml version="1.0" encoding="UTF-8"?>
            <p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                   xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
              <p:cSld>
                <p:bg><p:bgPr><a:solidFill><a:srgbClr val="1E3A8A"/></a:solidFill></p:bgPr></p:bg>
                <p:spTree>
                  <p:sp>
                    <p:nvSpPr><p:nvPr><p:ph type="title"/></p:nvPr></p:nvSpPr>
                    <p:txBody><a:p><a:r><a:t>Judul Slide</a:t></a:r></a:p></p:txBody>
                  </p:sp>
                </p:spTree>
              </p:cSld>
            </p:sld>
        """.trimIndent()
        val slide1Rels = """
            <?xml version="1.0" encoding="UTF-8"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/notesSlide" Target="../notesSlides/notesSlide1.xml"/>
            </Relationships>
        """.trimIndent()
        val notes1 = """
            <?xml version="1.0" encoding="UTF-8"?>
            <p:notes xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                     xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
              <p:cSld><p:spTree><p:sp><p:txBody><a:p><a:r><a:t>Catatan uji</a:t></a:r></a:p></p:txBody></p:sp></p:spTree></p:cSld>
            </p:notes>
        """.trimIndent()

        val zipBytes = buildZip(
            mapOf(
                "ppt/presentation.xml" to presXml,
                "ppt/_rels/presentation.xml.rels" to presRels,
                "ppt/slides/slide1.xml" to slide1,
                "ppt/slides/_rels/slide1.xml.rels" to slide1Rels,
                "ppt/notesSlides/notesSlide1.xml" to notes1
            )
        )
        val parsed = PptxParser.parse("deck.pptx", zipBytes)
        assertEquals(1, parsed.slides.size)
        val s1 = parsed.slides[0]
        assertEquals("Judul Slide", s1.title)
        assertEquals("#1E3A8A", s1.backgroundHex)
        assertEquals("Catatan uji", s1.notes)
        assertEquals(DocumentType.PPTX, DocumentLoader.detectTypeFromBytes(zipBytes, null))
    }

    @Test
    fun pptxParser_extractsDimensionsShapesDefRPrThemeColorsAndMasterInheritance() {
        val themeXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <a:theme xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
              <a:themeElements>
                <a:clrScheme name="Custom">
                  <a:dk1><a:srgbClr val="112233"/></a:dk1>
                  <a:lt1><a:srgbClr val="FFFFFF"/></a:lt1>
                  <a:dk2><a:srgbClr val="1F497D"/></a:dk2>
                  <a:lt2><a:srgbClr val="EEECE1"/></a:lt2>
                  <a:accent1><a:srgbClr val="20785B"/></a:accent1>
                  <a:accent2><a:srgbClr val="429D7B"/></a:accent2>
                </a:clrScheme>
              </a:themeElements>
            </a:theme>
        """.trimIndent()
        val presXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <p:presentation xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                            xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
              <p:sldIdLst><p:sldId id="256" r:id="rId1"/></p:sldIdLst>
              <p:sldSz cx="12192000" cy="6858000"/>
            </p:presentation>
        """.trimIndent()
        val presRels = """
            <?xml version="1.0" encoding="UTF-8"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides/slide1.xml"/>
            </Relationships>
        """.trimIndent()
        val slide1 = """
            <?xml version="1.0" encoding="UTF-8"?>
            <p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                   xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
              <p:cSld>
                <p:spTree>
                  <p:sp>
                    <p:nvSpPr><p:cNvPr id="2" name="BgRect"/><p:cNvSpPr/><p:nvPr/></p:nvSpPr>
                    <p:spPr>
                      <a:xfrm><a:off x="0" y="0"/><a:ext cx="12192000" cy="6858000"/></a:xfrm>
                      <a:prstGeom prst="rect"><a:avLst/></a:prstGeom>
                      <a:solidFill><a:srgbClr val="18302B"/></a:solidFill>
                      <a:ln><a:noFill/></a:ln>
                    </p:spPr>
                    <p:txBody><a:bodyPr anchor="ctr"/><a:lstStyle/><a:p><a:pPr algn="ctr"/></a:p></p:txBody>
                  </p:sp>
                  <p:sp>
                    <p:nvSpPr><p:cNvPr id="3" name="Arrow1"/><p:cNvSpPr/><p:nvPr/></p:nvSpPr>
                    <p:spPr>
                      <a:xfrm><a:off x="609600" y="685800"/><a:ext cx="1219200" cy="685800"/></a:xfrm>
                      <a:prstGeom prst="chevron"><a:avLst/></a:prstGeom>
                      <a:solidFill><a:schemeClr val="accent2"/></a:solidFill>
                    </p:spPr>
                  </p:sp>
                  <p:sp>
                    <p:nvSpPr><p:cNvPr id="4" name="Badge1"/><p:cNvSpPr/><p:nvPr/></p:nvSpPr>
                    <p:spPr>
                      <a:xfrm><a:off x="2438400" y="685800"/><a:ext cx="2438400" cy="1371600"/></a:xfrm>
                      <a:prstGeom prst="roundRect"><a:avLst/></a:prstGeom>
                      <a:solidFill><a:srgbClr val="E2F1EB"/></a:solidFill>
                      <a:ln w="12700"><a:solidFill><a:schemeClr val="accent1"/></a:solidFill></a:ln>
                    </p:spPr>
                    <p:txBody>
                      <a:bodyPr wrap="none" anchor="ctr"/>
                      <a:p>
                        <a:pPr algn="ctr"><a:defRPr sz="2000" b="1"><a:solidFill><a:srgbClr val="18302B"/></a:solidFill></a:defRPr></a:pPr>
                        <a:r><a:t>SIDANG SKRIPSI</a:t></a:r>
                      </a:p>
                    </p:txBody>
                  </p:sp>
                </p:spTree>
              </p:cSld>
            </p:sld>
        """.trimIndent()

        val zipBytes = buildZip(
            mapOf(
                "ppt/theme/theme1.xml" to themeXml,
                "ppt/presentation.xml" to presXml,
                "ppt/_rels/presentation.xml.rels" to presRels,
                "ppt/slides/slide1.xml" to slide1
            )
        )
        val parsed = PptxParser.parse("sidang.pptx", zipBytes)
        assertEquals(960f, parsed.slideWidthPt, 0.1f)
        assertEquals(540f, parsed.slideHeightPt, 0.1f)

        val s1 = parsed.slides[0]
        assertEquals("#18302B", s1.backgroundHex)
        assertEquals("SIDANG SKRIPSI", s1.title)
        assertEquals(3, s1.elements.size)

        val bgShape = s1.elements[0] as SlideElement.Shape
        assertEquals("#18302B", bgShape.fillHex)

        val chevron = s1.elements[1] as SlideElement.Shape
        assertEquals(com.example.docopen.model.SlideShapeKind.CHEVRON, chevron.shapeKind)
        assertEquals("#429D7B", chevron.fillHex)

        val badge = s1.elements[2] as SlideElement.TextBox
        assertEquals(com.example.docopen.model.SlideShapeKind.ROUND_RECT, badge.shapeKind)
        assertEquals("#E2F1EB", badge.fillHex)
        assertEquals("#20785B", badge.strokeHex)
        assertEquals(1f, badge.strokeWidthPt, 0.01f)
        assertEquals(com.example.docopen.model.VerticalAlignMode.CENTER, badge.verticalAlign)
        assertEquals(false, badge.wrapText)

        val run = badge.paragraphs[0].runs[0]
        assertTrue(run.bold)
        assertEquals(20f, run.fontSizeSp ?: 0f, 0.01f)
        assertEquals("#18302B", run.colorHex)
    }

    @Test
    fun docBinaryParser_readsOle2FibAndPieceTable() {
        val text = "Halo Dunia DOC\r\u0013 HYPERLINK \"x\" \u0014Tautan\u0015\r"
        val textBytes = text.toByteArray(StandardCharsets.ISO_8859_1)
        val wordStream = ByteArray(0x400 + textBytes.size)
        System.arraycopy(textBytes, 0, wordStream, 0x400, textBytes.size)

        val wBuf = ByteBuffer.wrap(wordStream).order(ByteOrder.LITTLE_ENDIAN)
        wBuf.putShort(0x00, 0xA5EC.toShort())
        wBuf.putShort(0x0A, 0x0200.toShort()) // fWhichTblStm -> 1Table
        wBuf.putInt(0x4C, text.length)       // ccpText

        // Build CLX: clxt=2, lcb = 4*(2) + 8*(1) = 16
        val clx = ByteArray(1 + 4 + 16)
        val cBuf = ByteBuffer.wrap(clx).order(ByteOrder.LITTLE_ENDIAN)
        clx[0] = 0x02
        cBuf.putInt(1, 16)
        cBuf.putInt(5, 0)
        cBuf.putInt(9, text.length)
        // PCD: fc compressed = (0x400 * 2) | 0x40000000
        cBuf.putInt(5 + 8 + 2, (0x400 shl 1) or 0x40000000)

        wBuf.putInt(0x01A2, 0)         // fcClx
        wBuf.putInt(0x01A6, clx.size)  // lcbClx

        val oleBytes = buildOle2(mapOf("WordDocument" to wordStream, "1Table" to clx))
        assertEquals(DocumentType.DOC, DocumentLoader.detectTypeFromBytes(oleBytes, null))

        val parsed = DocBinaryParser.parse("lama.doc", oleBytes)
        val paragraphs = parsed.blocks.filterIsInstance<WordBlock.Paragraph>()
        assertEquals("Halo Dunia DOC", paragraphs[0].plainText)
        assertEquals("Tautan", paragraphs[1].plainText)
    }

    private fun buildDocWithTable(text: String, ttpIndexes: List<Int>?, tdefBeforeTtp: Boolean = false): ByteArray {
        val textBytes = text.toByteArray(StandardCharsets.ISO_8859_1)
        val wordStream = ByteArray(0x400 + textBytes.size)
        System.arraycopy(textBytes, 0, wordStream, 0x400, textBytes.size)
        val wBuf = ByteBuffer.wrap(wordStream).order(ByteOrder.LITTLE_ENDIAN)
        wBuf.putShort(0x00, 0xA5EC.toShort())
        wBuf.putShort(0x0A, 0x0200.toShort())
        wBuf.putInt(0x4C, text.length)

        val table = ByteArray(64)
        val tBuf = ByteBuffer.wrap(table).order(ByteOrder.LITTLE_ENDIAN)
        table[0] = 0x02
        tBuf.putInt(1, 16)
        tBuf.putInt(5, 0)
        tBuf.putInt(9, text.length)
        tBuf.putInt(5 + 8 + 2, (0x400 shl 1) or 0x40000000)
        wBuf.putInt(0x01A2, 0)
        wBuf.putInt(0x01A6, 21)

        if (ttpIndexes != null) {
            // PlcBtePapx di table stream offset 32: 2 FC + 1 PN, menunjuk FKP di WordDocument 0x200.
            wBuf.putInt(0x0102, 32)
            wBuf.putInt(0x0106, 12)
            tBuf.putInt(32, 0x400)
            tBuf.putInt(36, 0x400 + text.length)
            tBuf.putInt(40, 1)

            // FKP: tiap indeks TTP menjadi run 1 karakter; sisanya run tanpa properti.
            val bounds = ArrayList<Int>()
            val hasProps = ArrayList<Boolean>()
            var cursor = 0
            for (idx in ttpIndexes) {
                if (idx > cursor) { bounds.add(cursor); hasProps.add(false) }
                bounds.add(idx); hasProps.add(true)
                cursor = idx + 1
            }
            if (cursor < text.length) { bounds.add(cursor); hasProps.add(false) }
            bounds.add(text.length)
            val crun = hasProps.size
            val page = 0x200
            for (i in bounds.indices) wBuf.putInt(page + i * 4, 0x400 + bounds[i])
            val bxStart = page + 4 * (crun + 1)
            val papxWordOffset = 100 / 2
            for (r in 0 until crun) {
                if (hasProps[r]) wordStream[bxStart + r * 13] = papxWordOffset.toByte()
            }
            val papx = page + 100
            if (tdefBeforeTtp) {
                // istd(2) + sprmTDefTable(2 opcode + 6 operand, cb=5) + sprmPFTtp(3) = 13 byte -> cb 7
                wordStream[papx] = 7
                wordStream[papx + 3] = 0x08
                wordStream[papx + 4] = 0xD6.toByte()
                wordStream[papx + 5] = 5
                wordStream[papx + 6] = 0
                wordStream[papx + 11] = 0x17
                wordStream[papx + 12] = 0x24
                wordStream[papx + 13] = 1
            } else {
                wordStream[papx] = 3                       // cb -> 2*3-1 = 5 byte data
                wordStream[papx + 3] = 0x17                // sprmPFTtp = 0x2417
                wordStream[papx + 4] = 0x24
                wordStream[papx + 5] = 1
            }
            wordStream[page + 511] = crun.toByte()
        }
        return buildOle2(mapOf("WordDocument" to wordStream, "1Table" to table))
    }

    @Test
    fun docBinaryParser_splitsTableRowsUsingPapxTtpFlag() {
        // Baris 1: [A, (kosong), B]; baris 2: [C, D, E]. Penutup baris juga U+0007.
        val text = "Judul\rA\u0007\u0007B\u0007\u0007C\u0007D\u0007E\u0007\u0007Akhir\r"
        val ttp = listOf(text.indexOf("B\u0007\u0007") + 2, text.indexOf("E\u0007\u0007") + 2)
        val parsed = DocBinaryParser.parse("tabel.doc", buildDocWithTable(text, ttp))

        val table = parsed.blocks.filterIsInstance<WordBlock.Table>().single()
        assertEquals(2, table.rows.size)
        assertEquals(listOf("A", "", "B"), table.rows[0].map { it[0].plainText })
        assertEquals(listOf("C", "D", "E"), table.rows[1].map { it[0].plainText })
        val paragraphs = parsed.blocks.filterIsInstance<WordBlock.Paragraph>().map { it.plainText }
        assertEquals(listOf("Judul", "Akhir"), paragraphs)
    }

    @Test
    fun docBinaryParser_findsTtpAfterTableDefinitionSprm() {
        val text = "A\u0007B\u0007\u0007C\u0007\u0007\u0007D\u0007E\u0007\u0007Akhir\r"
        val first = text.indexOf("B\u0007\u0007") + 2
        val second = text.indexOf("C\u0007\u0007\u0007") + 3
        val third = text.indexOf("E\u0007\u0007") + 2
        val parsed = DocBinaryParser.parse("tabel.doc", buildDocWithTable(text, listOf(first, second, third), tdefBeforeTtp = true))
        val table = parsed.blocks.filterIsInstance<WordBlock.Table>().single()
        assertEquals(3, table.rows.size)
        assertEquals(listOf("A", "B"), table.rows[0].map { it[0].plainText })
        assertEquals(listOf("C", ""), table.rows[1].map { it[0].plainText })
        assertEquals(listOf("D", "E"), table.rows[2].map { it[0].plainText })
    }

    @Test
    fun docBinaryParser_withoutPapxFallsBackToDoubleCellMarkAsRowEnd() {
        val text = "A\u0007B\u0007\u0007C\u0007D\u0007\u0007Akhir\r"
        val parsed = DocBinaryParser.parse("tabel.doc", buildDocWithTable(text, null))
        val table = parsed.blocks.filterIsInstance<WordBlock.Table>().single()
        assertEquals(2, table.rows.size)
        assertEquals(listOf("A", "B"), table.rows[0].map { it[0].plainText })
        assertEquals(listOf("C", "D"), table.rows[1].map { it[0].plainText })
    }

    @Test
    fun xlsBinaryParser_readsOle2Biff8SheetSstAndNumbers() {
        val wbOut = ByteArrayOutputStream()
        fun writeRec(type: Int, payload: ByteArray) {
            val hdr = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
            hdr.putShort(0, type.toShort())
            hdr.putShort(2, payload.size.toShort())
            wbOut.write(hdr.array())
            wbOut.write(payload)
        }

        // Workbook BOF
        writeRec(0x0809, ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).apply { putShort(2, 0x0005) }.array())

        // Placeholder BOUNDSHEET (we will patch offset after knowing where sheet BOF starts)
        val bsOffsetInStream = wbOut.size()
        val sheetNameBytes = "SheetUji".toByteArray(StandardCharsets.ISO_8859_1)
        val bsPayload = ByteArray(8 + sheetNameBytes.size)
        bsPayload[6] = sheetNameBytes.size.toByte()
        bsPayload[7] = 0
        System.arraycopy(sheetNameBytes, 0, bsPayload, 8, sheetNameBytes.size)
        writeRec(0x0085, bsPayload)

        // SST with 1 string: "Total"
        val sstStr = "Total".toByteArray(StandardCharsets.ISO_8859_1)
        val sstPayload = ByteArray(8 + 3 + sstStr.size)
        val sstBuf = ByteBuffer.wrap(sstPayload).order(ByteOrder.LITTLE_ENDIAN)
        sstBuf.putInt(0, 1)
        sstBuf.putInt(4, 1)
        sstBuf.putShort(8, sstStr.size.toShort())
        sstPayload[10] = 0
        System.arraycopy(sstStr, 0, sstPayload, 11, sstStr.size)
        writeRec(0x00FC, sstPayload)

        // Workbook EOF
        writeRec(0x000A, ByteArray(0))

        // Sheet BOF offset
        val sheetBofOffset = wbOut.size()
        writeRec(0x0809, ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).apply { putShort(2, 0x0010) }.array())

        // LABELSST (row=0, col=0, sstIdx=0)
        writeRec(0x00FD, ByteBuffer.allocate(10).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(0, 0)
            putShort(2, 0)
            putInt(6, 0)
        }.array())

        // NUMBER (row=0, col=1, val=42.5)
        writeRec(0x0203, ByteBuffer.allocate(14).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(0, 0)
            putShort(2, 1)
            putDouble(6, 42.5)
        }.array())

        // Sheet EOF
        writeRec(0x000A, ByteArray(0))

        val wbBytes = wbOut.toByteArray()
        ByteBuffer.wrap(wbBytes).order(ByteOrder.LITTLE_ENDIAN).putInt(bsOffsetInStream + 4, sheetBofOffset)

        val oleBytes = buildOle2(mapOf("Workbook" to wbBytes))
        assertEquals(DocumentType.XLS, DocumentLoader.detectTypeFromBytes(oleBytes, null))

        val parsed = XlsBinaryParser.parse("lama.xls", oleBytes)
        assertEquals(1, parsed.sheets.size)
        assertEquals("SheetUji", parsed.sheets[0].name)
        assertEquals("Total", parsed.sheets[0].getCell(0, 0)?.displayText)
        assertEquals("42.5", parsed.sheets[0].getCell(0, 1)?.displayText)
    }

    @Test
    fun pptBinaryParser_readsOle2SlideListWithText() {
        fun record(ver: Int, inst: Int, type: Int, body: ByteArray): ByteArray {
            val out = ByteArray(8 + body.size)
            val buf = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
            buf.putShort(0, ((inst shl 4) or (ver and 0x0F)).toShort())
            buf.putShort(2, type.toShort())
            buf.putInt(4, body.size)
            System.arraycopy(body, 0, out, 8, body.size)
            return out
        }

        val persistAtom = record(0, 0, 1011, ByteArray(20))
        val titleHeader = record(0, 0, 3999, ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(0, 0).array())
        val titleChars = record(0, 0, 4000, "Judul PPT Lama".toByteArray(StandardCharsets.UTF_16LE))
        val bodyHeader = record(0, 0, 3999, ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(0, 1).array())
        val bodyBytes = record(0, 0, 4008, "Isi slide pertama".toByteArray(StandardCharsets.ISO_8859_1))

        val slwtBody = persistAtom + titleHeader + titleChars + bodyHeader + bodyBytes
        val slwt = record(0x0F, 0, 4080, slwtBody)
        val docContainer = record(0x0F, 0, 1000, slwt)

        val oleBytes = buildOle2(mapOf("PowerPoint Document" to docContainer))
        assertEquals(DocumentType.PPT, DocumentLoader.detectTypeFromBytes(oleBytes, null))

        val parsed = PptBinaryParser.parse("lama.ppt", oleBytes)
        assertEquals(1, parsed.slides.size)
        assertEquals("Judul PPT Lama", parsed.slides[0].title)
        val secondBox = parsed.slides[0].elements[1] as SlideElement.TextBox
        assertEquals("Isi slide pertama", secondBox.paragraphs[0].plainText)
    }

    @Test
    fun pdfMagicSignature_isDetectedWithoutExtension() {
        val fakePdf = "%PDF-1.4\n1 0 obj\n".toByteArray(StandardCharsets.US_ASCII)
        assertEquals(DocumentType.PDF, DocumentLoader.detectTypeFromBytes(fakePdf, null))
    }

    @Test
    fun docxParser_formatsHierarchicalLvlTextCapsCharStyleAndMergedTables() {
        val stylesXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:style w:type="character" w:styleId="StrongCaps">
                <w:rPr><w:b/><w:caps/></w:rPr>
              </w:style>
            </w:styles>
        """.trimIndent()
        val numberingXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <w:numbering xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:abstractNum w:abstractNumId="7">
                <w:lvl w:ilvl="0"><w:start w:val="1"/><w:numFmt w:val="decimal"/><w:lvlText w:val="%1."/></w:lvl>
                <w:lvl w:ilvl="1"><w:start w:val="1"/><w:numFmt w:val="decimal"/><w:lvlText w:val="%1.%2"/></w:lvl>
                <w:lvl w:ilvl="2"><w:start w:val="1"/><w:numFmt w:val="decimal"/><w:lvlText w:val="%1.%2.%3"/></w:lvl>
              </w:abstractNum>
              <w:num w:numId="7"><w:abstractNumId w:val="7"/></w:num>
            </w:numbering>
        """.trimIndent()
        val docXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:body>
                <w:p><w:pPr><w:numPr><w:ilvl w:val="0"/><w:numId w:val="7"/></w:numPr></w:pPr><w:r><w:t>Pendahuluan</w:t></w:r></w:p>
                <w:p><w:pPr><w:numPr><w:ilvl w:val="1"/><w:numId w:val="7"/></w:numPr></w:pPr><w:r><w:t>Latar Belakang</w:t></w:r></w:p>
                <w:p><w:pPr><w:numPr><w:ilvl w:val="1"/><w:numId w:val="7"/></w:numPr></w:pPr><w:r><w:t>Rumusan Masalah</w:t></w:r></w:p>
                <w:p><w:pPr><w:numPr><w:ilvl w:val="2"/><w:numId w:val="7"/></w:numPr></w:pPr><w:r><w:t>Sub Rumusan</w:t></w:r></w:p>
                <w:p>
                  <w:r><w:rPr><w:rStyle w:val="StrongCaps"/></w:rPr><w:t>Gambar 3.1 Flowchart Sistem</w:t></w:r>
                </w:p>
                <w:tbl>
                  <w:tblGrid><w:gridCol w:w="2000"/><w:gridCol w:w="3000"/><w:gridCol w:w="5000"/></w:tblGrid>
                  <w:tr>
                    <w:tc><w:tcPr><w:gridSpan w:val="2"/></w:tcPr><w:p><w:r><w:t>Gabung Dua</w:t></w:r></w:p></w:tc>
                    <w:tc><w:p><w:r><w:t>Kanan</w:t></w:r></w:p></w:tc>
                  </w:tr>
                  <w:tr>
                    <w:tc><w:p><w:r><w:t>A</w:t></w:r></w:p></w:tc>
                    <w:tc><w:p><w:r><w:t>B</w:t></w:r></w:p></w:tc>
                    <w:tc><w:p><w:r><w:t>C</w:t></w:r></w:p></w:tc>
                  </w:tr>
                </w:tbl>
              </w:body>
            </w:document>
        """.trimIndent()

        val parsed = DocxParser.parse(
            "proposal.docx",
            buildZip(
                mapOf(
                    "word/document.xml" to docXml,
                    "word/styles.xml" to stylesXml,
                    "word/numbering.xml" to numberingXml
                )
            )
        )
        val paras = parsed.blocks.filterIsInstance<WordBlock.Paragraph>()
        assertEquals("1. ", paras[0].listPrefix)
        assertEquals("1.1 ", paras[1].listPrefix)
        assertEquals("1.2 ", paras[2].listPrefix)
        assertEquals("1.2.1 ", paras[3].listPrefix)

        assertEquals("GAMBAR 3.1 FLOWCHART SISTEM", paras[4].plainText)
        assertTrue(paras[4].runs[0].bold)

        val tbl = parsed.blocks.filterIsInstance<WordBlock.Table>().single()
        assertEquals(listOf(listOf(2, 1), listOf(1, 1, 1)), tbl.cellColSpans)
    }

    @Test
    fun docxParser_centersAnchoredImageSuppressesTocHyperlinkAndResolvesMultiSectionNumbering() {
        val stylesXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:style w:type="paragraph" w:default="1" w:styleId="Normal">
                <w:rPr><w:rFonts w:ascii="Times New Roman"/><w:sz w:val="24"/></w:rPr>
              </w:style>
              <w:style w:type="paragraph" w:styleId="NormalWeb">
                <w:basedOn w:val="Normal"/>
              </w:style>
              <w:style w:type="character" w:styleId="Hyperlink">
                <w:rPr><w:color w:val="0563C1"/><w:u w:val="single"/></w:rPr>
              </w:style>
              <w:style w:type="paragraph" w:styleId="TOC1">
                <w:basedOn w:val="Normal"/>
                <w:pPr><w:tabs><w:tab w:val="right" w:leader="dot" w:pos="7927"/></w:tabs></w:pPr>
                <w:rPr><w:b/></w:rPr>
              </w:style>
              <w:style w:type="paragraph" w:styleId="TableofFigures">
                <w:basedOn w:val="Normal"/>
                <w:pPr><w:ind w:left="480" w:hanging="480"/></w:pPr>
              </w:style>
            </w:styles>
        """.trimIndent()
        val relsXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rIdImg" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="media/logo.png"/>
              <Relationship Id="rIdF1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/footer" Target="footer1.xml"/>
              <Relationship Id="rIdExt" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/hyperlink" Target="https://example.org" TargetMode="External"/>
            </Relationships>
        """.trimIndent()
        val footerXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <w:ftr xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:p>
                <w:pPr><w:jc w:val="center"/></w:pPr>
                <w:r><w:fldChar w:fldCharType="begin"/></w:r>
                <w:r><w:instrText xml:space="preserve"> PAGE </w:instrText></w:r>
                <w:r><w:fldChar w:fldCharType="separate"/></w:r>
                <w:r><w:t>1</w:t></w:r>
                <w:r><w:fldChar w:fldCharType="end"/></w:r>
              </w:p>
            </w:ftr>
        """.trimIndent()
        val docXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
                        xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"
                        xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
                        xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
                        xmlns:pic="http://schemas.openxmlformats.org/drawingml/2006/picture">
              <w:body>
                <w:p><w:pPr><w:jc w:val="center"/></w:pPr><w:r><w:t>PROPOSAL SKRIPSI</w:t></w:r></w:p>
                <w:p>
                  <w:pPr><w:pStyle w:val="NormalWeb"/></w:pPr>
                  <w:r>
                    <w:drawing>
                      <wp:anchor behindDoc="0">
                        <wp:positionH relativeFrom="margin"><wp:align>center</wp:align></wp:positionH>
                        <wp:positionV relativeFrom="paragraph"><wp:posOffset>529590</wp:posOffset></wp:positionV>
                        <wp:extent cx="1800000" cy="1800000"/>
                        <wp:wrapTopAndBottom/>
                        <wp:docPr id="1" name="Logo UNISKA"/>
                        <a:graphic><a:graphicData uri="http://schemas.openxmlformats.org/drawingml/2006/picture">
                          <pic:pic><pic:blipFill><a:blip r:embed="rIdImg"/></pic:blipFill></pic:pic>
                        </a:graphicData></a:graphic>
                      </wp:anchor>
                    </w:drawing>
                  </w:r>
                </w:p>
                <w:p/>
                <w:p/>
                <w:p><w:r><w:br w:type="page"/></w:r></w:p>
                <w:p>
                  <w:pPr><w:pStyle w:val="TOC1"/></w:pPr>
                  <w:hyperlink w:anchor="_Toc123">
                    <w:r><w:rPr><w:rStyle w:val="Hyperlink"/></w:rPr><w:t>DAFTAR ISI</w:t></w:r>
                    <w:r><w:rPr><w:webHidden/></w:rPr><w:tab/></w:r>
                    <w:r><w:rPr><w:webHidden/></w:rPr><w:t>ii</w:t></w:r>
                  </w:hyperlink>
                </w:p>
                <w:p>
                  <w:pPr><w:pStyle w:val="TableofFigures"/></w:pPr>
                  <w:hyperlink w:anchor="_2.2_Tabel">
                    <w:r><w:rPr><w:rStyle w:val="Hyperlink"/></w:rPr><w:t>Tabel 2.1</w:t></w:r>
                    <w:r><w:rPr><w:webHidden/></w:rPr><w:tab/></w:r>
                    <w:r><w:rPr><w:webHidden/></w:rPr><w:t>1</w:t></w:r>
                  </w:hyperlink>
                </w:p>
                <w:p>
                  <w:pPr>
                    <w:sectPr>
                      <w:footerReference w:type="default" r:id="rIdF1"/>
                      <w:pgSz w:w="11906" w:h="16838"/>
                      <w:pgNumType w:fmt="lowerRoman" w:start="1"/>
                    </w:sectPr>
                  </w:pPr>
                </w:p>
                <w:p>
                  <w:r><w:t>BAB I</w:t></w:r>
                  <w:hyperlink r:id="rIdExt">
                    <w:r><w:rPr><w:rStyle w:val="Hyperlink"/></w:rPr><w:t> https://example.org</w:t></w:r>
                  </w:hyperlink>
                </w:p>
                <w:p>
                  <w:pPr>
                    <w:sectPr>
                      <w:pgSz w:w="11906" w:h="16838"/>
                      <w:pgNumType w:start="1"/>
                    </w:sectPr>
                  </w:pPr>
                </w:p>
                <w:tbl>
                  <w:tr>
                    <w:tc><w:tcPr><w:shd w:val="clear" w:color="auto" w:fill="2E74B5"/></w:tcPr><w:p><w:r><w:t>Field</w:t></w:r></w:p></w:tc>
                    <w:tc><w:tcPr><w:shd w:val="clear" w:color="auto" w:fill="FFFFFF"/></w:tcPr><w:p><w:r><w:t>Tipe</w:t></w:r></w:p></w:tc>
                  </w:tr>
                </w:tbl>
                <w:p>
                  <w:pPr>
                    <w:ind w:left="720" w:hanging="720"/>
                  </w:pPr>
                  <w:r><w:t>Cepeda, J. (2025). Referensi daftar pustaka.</w:t></w:r>
                </w:p>
                <w:sectPr>
                  <w:pgSz w:w="16838" w:h="11906" w:orient="landscape"/>
                </w:sectPr>
              </w:body>
            </w:document>
        """.trimIndent()

        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            fun put(name: String, data: ByteArray) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(data)
                zos.closeEntry()
            }
            put("word/document.xml", docXml.toByteArray(StandardCharsets.UTF_8))
            put("word/_rels/document.xml.rels", relsXml.toByteArray(StandardCharsets.UTF_8))
            put("word/styles.xml", stylesXml.toByteArray(StandardCharsets.UTF_8))
            put("word/footer1.xml", footerXml.toByteArray(StandardCharsets.UTF_8))
            put("word/media/logo.png", byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47))
        }

        val parsed = DocxParser.parse("proposal_fidelity.docx", out.toByteArray())

        // 1. Anchored cover logo centers via wp:positionH align=center and keeps vertical posOffset
        val logo = parsed.blocks.filterIsInstance<WordBlock.Image>().single()
        assertEquals(TextAlignMode.CENTER, logo.alignment)
        assertEquals(41.7f, logo.spaceBeforePt, 0.2f)

        // 2. TOC & TableofFigures suppress blue/underline Hyperlink style; external hyperlink preserves it
        val paras = parsed.blocks.filterIsInstance<WordBlock.Paragraph>()
        val tocPara = paras.first { it.plainText.startsWith("DAFTAR ISI") }
        assertNull(tocPara.runs[0].colorHex)
        assertFalse(tocPara.runs[0].underline)
        assertTrue(tocPara.runs[0].bold)

        val tofPara = paras.first { it.plainText.startsWith("Tabel 2.1") }
        assertNull(tofPara.runs[0].colorHex)
        assertFalse(tofPara.runs[0].underline)
        assertEquals(24f, tofPara.indentLeftPt, 0.1f)
        assertEquals(24f, tofPara.hangingIndentPt, 0.1f)

        val bab1Para = paras.first { it.plainText.startsWith("BAB I") }
        val extRun = bab1Para.runs.first { it.text.contains("https://example.org") }
        assertEquals("#0563C1", extRun.colorHex)
        assertTrue(extRun.underline)

        // 3. Multi-section page numbering (i, ii -> restart 1 -> continue 2 in landscape)
        val slices = splitWordBlocksIntoPages(parsed.blocks)
        val pageSpecs = parsed.resolvePageSpecs(slices.map { it.startBlockIndex })
        assertEquals(4, pageSpecs.size)
        assertEquals("i", pageSpecs[0].formattedPageNumber)
        assertEquals("ii", pageSpecs[1].formattedPageNumber)
        assertEquals("1", pageSpecs[2].formattedPageNumber)
        assertEquals("2", pageSpecs[3].formattedPageNumber)
        // Page 4 (section 2) inherits footer1 and uses landscape dimensions
        assertTrue(pageSpecs[3].pageSettings.pageWidthPt > pageSpecs[3].pageSettings.pageHeightPt)
        assertEquals("{{PAGE_NUMBER}}", (pageSpecs[3].footerBlocks[0] as WordBlock.Paragraph).plainText)
        assertEquals("iv", PageNumberFormat.LOWER_ROMAN.format(4))

        // 4. Table cell shading parses non-white fill (#2E74B5) and ignores #FFFFFF
        val tbl = parsed.blocks.filterIsInstance<WordBlock.Table>().single()
        assertEquals(listOf(listOf("#2E74B5", null)), tbl.cellShadingHex)

        // 5. Bibliography paragraph keeps hanging indent
        val bibPara = paras.first { it.plainText.startsWith("Cepeda") }
        assertEquals(36f, bibPara.indentLeftPt, 0.1f)
        assertEquals(36f, bibPara.hangingIndentPt, 0.1f)
    }

    @Test
    fun docxParser_respectsTitlePgSuppressingFirstPageFooter() {
        val relsXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rIdF1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/footer" Target="footer1.xml"/>
            </Relationships>
        """.trimIndent()
        val footerXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <w:ftr xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:p><w:r><w:t>{{PAGE_NUMBER}}</w:t></w:r></w:p>
            </w:ftr>
        """.trimIndent()
        val docXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
                        xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
              <w:body>
                <w:p><w:r><w:t>Sampul</w:t></w:r></w:p>
                <w:p><w:r><w:br w:type="page"/></w:r></w:p>
                <w:p><w:r><w:t>Halaman Dua</w:t></w:r></w:p>
                <w:sectPr>
                  <w:footerReference w:type="default" r:id="rIdF1"/>
                  <w:titlePg/>
                  <w:pgNumType w:fmt="lowerRoman" w:start="1"/>
                </w:sectPr>
              </w:body>
            </w:document>
        """.trimIndent()
        val parsed = DocxParser.parse(
            "titlepg.docx",
            buildZip(
                mapOf(
                    "word/document.xml" to docXml,
                    "word/_rels/document.xml.rels" to relsXml,
                    "word/footer1.xml" to footerXml
                )
            )
        )
        val slices = splitWordBlocksIntoPages(parsed.blocks)
        val specs = parsed.resolvePageSpecs(slices.map { it.startBlockIndex })
        assertEquals(2, specs.size)
        assertTrue(specs[0].footerBlocks.isEmpty())
        assertEquals(1, specs[1].footerBlocks.size)
        assertEquals("ii", specs[1].formattedPageNumber)
    }

    @Test
    fun docxWriter_roundTripsParagraphsListsTablesImagesAndMargins() {
        val original = com.example.docopen.model.ParsedDocument.Word(
            fileName = "hasil.docx",
            documentType = DocumentType.DOCX,
            fileSizeBytes = 0L,
            blocks = listOf(
                WordBlock.Paragraph(
                    runs = listOf(com.example.docopen.model.TextRun("Judul Dokumen", bold = true)),
                    headingLevel = 1,
                    alignment = TextAlignMode.CENTER
                ),
                WordBlock.Paragraph(
                    runs = listOf(
                        com.example.docopen.model.TextRun("Teks "),
                        com.example.docopen.model.TextRun("miring", italic = true, underline = true, colorHex = "#1E40AF")
                    ),
                    listPrefix = "• "
                ),
                WordBlock.PageBreak,
                WordBlock.Table(
                    rows = listOf(
                        listOf(
                            listOf(WordBlock.Paragraph(listOf(com.example.docopen.model.TextRun("Kolom 1", bold = true)))),
                            listOf(WordBlock.Paragraph(listOf(com.example.docopen.model.TextRun("Kolom 2", bold = true))))
                        ),
                        listOf(
                            listOf(WordBlock.Paragraph(listOf(com.example.docopen.model.TextRun("Isi A")))),
                            listOf(WordBlock.Paragraph(listOf(com.example.docopen.model.TextRun("Isi B"))))
                        )
                    ),
                    hasBorders = true
                ),
                WordBlock.Image(
                    mediaId = "img1",
                    widthFraction = 0.5f,
                    aspectRatio = 2.0f,
                    alignment = TextAlignMode.CENTER
                )
            ),
            media = mapOf("img1" to byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)),
            pageSettings = com.example.docopen.model.WordPageSettings(
                pageWidthPt = 595f,
                pageHeightPt = 842f,
                marginLeftPt = 80f,
                defaultFontFamily = DocFontFamily.SERIF,
                defaultFontSizePt = 12f
            )
        )

        val docxBytes = com.example.docopen.converter.DocxWriter.writeToBytes(original)
        assertEquals(DocumentType.DOCX, DocumentLoader.detectTypeFromBytes(docxBytes, null))

        val reparsed = DocxParser.parse("hasil.docx", docxBytes)
        assertEquals(80f, reparsed.pageSettings.marginLeftPt, 0.5f)
        assertEquals(DocFontFamily.SERIF, reparsed.pageSettings.defaultFontFamily)

        val h1 = reparsed.blocks[0] as WordBlock.Paragraph
        assertEquals(1, h1.headingLevel)
        assertEquals(TextAlignMode.CENTER, h1.alignment)
        assertEquals("Judul Dokumen", h1.plainText)

        val bullet = reparsed.blocks[1] as WordBlock.Paragraph
        assertEquals("• ", bullet.listPrefix)
        assertTrue(bullet.runs[1].italic)
        assertTrue(bullet.runs[1].underline)
        assertEquals("#1E40AF", bullet.runs[1].colorHex)

        assertTrue(reparsed.blocks[2] is WordBlock.PageBreak)

        val table = reparsed.blocks[3] as WordBlock.Table
        assertEquals("Isi B", table.rows[1][1][0].plainText)

        val img = reparsed.blocks[4] as WordBlock.Image
        assertTrue(reparsed.media.containsKey(img.mediaId))
    }

    @Test
    fun pdfToDocxConverter_extractsPagesHeadingsAndProducesValidDocx() {
        val page1Lines = listOf(
            com.example.docopen.converter.PdfToDocxConverter.ExtractedLine(
                runs = listOf(com.example.docopen.model.TextRun("Laporan Uji Konversi", bold = true, fontSizeSp = 18f)),
                minX = 210f,
                maxX = 385f,
                baselineY = 80f,
                fontSizePt = 18f,
                plainText = "Laporan Uji Konversi"
            ),
            com.example.docopen.converter.PdfToDocxConverter.ExtractedLine(
                runs = listOf(com.example.docopen.model.TextRun("Paragraf pertama dari dokumen PDF.", fontSizeSp = 11f)),
                minX = 60f,
                maxX = 290f,
                baselineY = 120f,
                fontSizePt = 11f,
                plainText = "Paragraf pertama dari dokumen PDF."
            ),
            com.example.docopen.converter.PdfToDocxConverter.ExtractedLine(
                runs = listOf(com.example.docopen.model.TextRun("• Poin penting satu", fontSizeSp = 11f)),
                minX = 72f,
                maxX = 210f,
                baselineY = 148f,
                fontSizePt = 11f,
                plainText = "• Poin penting satu"
            )
        )
        val page2Lines = listOf(
            com.example.docopen.converter.PdfToDocxConverter.ExtractedLine(
                runs = listOf(com.example.docopen.model.TextRun("Isi halaman kedua.", fontSizeSp = 11f)),
                minX = 60f,
                maxX = 180f,
                baselineY = 80f,
                fontSizePt = 11f,
                plainText = "Isi halaman kedua."
            )
        )

        val wordDoc = com.example.docopen.converter.PdfToDocxConverter.buildWordFromExtractedPages(
            outputFileName = "uji_pdf.docx",
            pagesLines = listOf(page1Lines, page2Lines),
            pageWidthPt = 595f,
            pageHeightPt = 842f
        )
        val docxBytes = com.example.docopen.converter.DocxWriter.writeToBytes(wordDoc)
        assertEquals(DocumentType.DOCX, DocumentLoader.detectTypeFromBytes(docxBytes, null))

        val reparsed = DocxParser.parse(wordDoc.fileName, docxBytes)
        val paragraphs = reparsed.blocks.filterIsInstance<WordBlock.Paragraph>()
        assertEquals(1, paragraphs[0].headingLevel)
        assertEquals(TextAlignMode.CENTER, paragraphs[0].alignment)
        assertEquals("Laporan Uji Konversi", paragraphs[0].plainText)
        assertEquals("Paragraf pertama dari dokumen PDF.", paragraphs[1].plainText)
        assertEquals("• ", paragraphs[2].listPrefix)
        assertEquals("Poin penting satu", paragraphs[2].plainText)
        assertTrue(reparsed.blocks.any { it is WordBlock.PageBreak })
        assertTrue(paragraphs.any { it.plainText == "Isi halaman kedua." })
    }

    private fun buildZip(entries: Map<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            for ((name, content) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray(StandardCharsets.UTF_8))
                zos.closeEntry()
            }
        }
        return out.toByteArray()
    }

    /**
     * Builds a minimal valid OLE2 Compound Binary File with 512-byte sectors (no MiniFAT needed).
     */
    private fun buildOle2(streams: Map<String, ByteArray>): ByteArray {
        val sectorSize = 512
        val paddedStreams = streams.mapValues { (_, bytes) ->
            // Ensure >= 4096 bytes or keep regular sectors (miniStreamCutoff set to 0 in header!)
            val sectors = ((bytes.size + sectorSize - 1) / sectorSize).coerceAtLeast(1)
            val padded = ByteArray(sectors * sectorSize)
            System.arraycopy(bytes, 0, padded, 0, bytes.size)
            Triple(bytes.size, sectors, padded)
        }

        // Layout:
        // Sector 0: Directory sector (up to 4 entries * 128 bytes = 512)
        // Sector 1..N: Stream sectors
        // Last Sector(s): FAT sector(s)
        var nextSec = 1
        val streamStartSectors = LinkedHashMap<String, Int>()
        val streamSectorCounts = LinkedHashMap<String, Int>()
        for ((name, info) in paddedStreams) {
            streamStartSectors[name] = nextSec
            streamSectorCounts[name] = info.second
            nextSec += info.second
        }
        val fatSector = nextSec
        val totalDataAndDirSectors = nextSec
        val totalSectors = totalDataAndDirSectors + 1 // +1 FAT sector

        val fileBytes = ByteArray((totalSectors + 1) * sectorSize) // +1 for 512-byte header
        val buf = ByteBuffer.wrap(fileBytes).order(ByteOrder.LITTLE_ENDIAN)

        // Header
        val sig = byteArrayOf(
            0xD0.toByte(), 0xCF.toByte(), 0x11.toByte(), 0xE0.toByte(),
            0xA1.toByte(), 0xB1.toByte(), 0x1A.toByte(), 0xE1.toByte()
        )
        System.arraycopy(sig, 0, fileBytes, 0, 8)
        buf.putShort(0x18, 0x003E.toShort())
        buf.putShort(0x1A, 0x0003.toShort())
        buf.putShort(0x1C, 0xFFFE.toShort())
        buf.putShort(0x1E, 9.toShort()) // 512 byte sectors
        buf.putShort(0x20, 6.toShort())
        buf.putInt(0x2C, 1)             // 1 FAT sector
        buf.putInt(0x30, 0)             // Directory at sector 0
        buf.putInt(0x38, 0)             // MiniStream cutoff = 0 -> always use normal FAT!
        buf.putInt(0x3C, -2)            // No MiniFAT
        buf.putInt(0x40, 0)
        buf.putInt(0x44, -2)            // No extra DIFAT
        buf.putInt(0x48, 0)
        for (i in 0 until 109) buf.putInt(0x4C + i * 4, -1)
        buf.putInt(0x4C, fatSector)

        // Directory (Sector 0 -> offset 512)
        val dirBase = sectorSize
        fun writeDirEntry(slot: Int, name: String, objType: Int, startSec: Int, size: Int) {
            val base = dirBase + slot * 128
            val utf16 = name.toByteArray(StandardCharsets.UTF_16LE)
            System.arraycopy(utf16, 0, fileBytes, base, utf16.size)
            buf.putShort(base + 0x40, (utf16.size + 2).toShort())
            fileBytes[base + 0x42] = objType.toByte()
            buf.putInt(base + 0x74, startSec)
            buf.putInt(base + 0x78, size)
        }
        writeDirEntry(0, "Root Entry", 5, -2, 0)
        var slot = 1
        for ((name, info) in paddedStreams) {
            val startSec = streamStartSectors.getValue(name)
            writeDirEntry(slot++, name, 2, startSec, info.first)
            System.arraycopy(info.third, 0, fileBytes, (startSec + 1) * sectorSize, info.third.size)
        }

        // FAT (at fatSector -> offset (fatSector + 1) * 512)
        val fatBase = (fatSector + 1) * sectorSize
        for (i in 0 until 128) buf.putInt(fatBase + i * 4, -1)
        buf.putInt(fatBase + 0 * 4, -2) // Directory chain ends at 0
        for ((name, info) in paddedStreams) {
            val startSec = streamStartSectors.getValue(name)
            val count = info.second
            for (k in 0 until count) {
                val sec = startSec + k
                val next = if (k == count - 1) -2 else sec + 1
                buf.putInt(fatBase + sec * 4, next)
            }
        }
        buf.putInt(fatBase + fatSector * 4, -3) // FATSECT

        return fileBytes
    }
}
