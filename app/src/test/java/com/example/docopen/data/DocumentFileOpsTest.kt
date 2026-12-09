package com.example.docopen.data

import com.example.docopen.model.DocumentType
import com.example.docopen.parser.DocumentLoader
import com.example.docopen.parser.TxtParser
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class DocumentFileOpsTest {

    @Test
    fun ensureExt_replacesExtensionAndHandlesBlankBase() {
        assertEquals("laporan.docx", DocumentFileOps.ensureExt("laporan.doc", "docx"))
        assertEquals("a.b.pdf", DocumentFileOps.ensureExt("a.b.docx", "pdf"))
        assertEquals("Dokumen.txt", DocumentFileOps.ensureExt(".hidden", "txt"))
    }

    @Test
    fun uniqueTargetFile_sanitizesAndAvoidsOverwrite() {
        val dir = Files.createTempDirectory("ops").toFile()
        try {
            val first = DocumentFileOps.uniqueTargetFile(dir, "a/b:c.docx")
            assertEquals("a_b_c.docx", first.name)
            first.writeText("x")
            val second = DocumentFileOps.uniqueTargetFile(dir, "a/b:c.docx")
            assertNotEquals(first.name, second.name)
            assertTrue(second.name.endsWith(".docx"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun pruneOldest_keepsOnlyNewestFiles() {
        val dir = Files.createTempDirectory("prune").toFile()
        try {
            repeat(5) { i ->
                File(dir, "f$i").apply {
                    writeText("x")
                    setLastModified(1_000_000L + i * 1000L)
                }
            }
            DocumentFileOps.pruneOldest(dir, 2)
            assertEquals(setOf("f3", "f4"), dir.listFiles()!!.map { it.name }.toSet())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun encodeText_utf8RoundTripsThroughTxtParser() {
        val (bytes, enc) = DocumentFileOps.encodeText("halo\nduní", "UTF-8")
        assertEquals("UTF-8", enc)
        assertEquals(listOf("halo", "duní"), TxtParser.parse("a.txt", bytes).lines)
    }

    @Test
    fun encodeText_utf16GetsBomSoItIsRecognizedAgain() {
        val (bytes, enc) = DocumentFileOps.encodeText("hai", "UTF-16LE")
        assertEquals("UTF-16LE", enc)
        assertArrayEquals(byteArrayOf(0xFF.toByte(), 0xFE.toByte()), bytes.copyOfRange(0, 2))
        val parsed = TxtParser.parse("a.txt", bytes)
        assertEquals("UTF-16LE", parsed.encodingName)
        assertEquals(listOf("hai"), parsed.lines)
    }

    @Test
    fun encodeText_fallsBackToUtf8WhenCharsetCannotRepresentText() {
        val (bytes, enc) = DocumentFileOps.encodeText("emoji \uD83D\uDE00", "ISO-8859-1")
        assertEquals("UTF-8", enc)
        assertEquals("emoji \uD83D\uDE00", String(bytes, Charsets.UTF_8))
    }

    @Test
    fun encodeText_keepsLatin1WhenPossible() {
        val (bytes, enc) = DocumentFileOps.encodeText("caf\u00e9", "ISO-8859-1")
        assertEquals("ISO-8859-1", enc)
        assertArrayEquals(byteArrayOf('c'.code.toByte(), 'a'.code.toByte(), 'f'.code.toByte(), 0xE9.toByte()), bytes)
    }

    @Test
    fun documentLoader_detectsTypeByExtensionAndMagicBytes() {
        assertEquals(DocumentType.DOCX, DocumentLoader.detectTypeHint("a.DOCX", null))
        assertEquals(DocumentType.TXT, DocumentLoader.detectTypeHint("noext", "text/csv"))
        assertNull(DocumentLoader.detectTypeHint("a.bin", "application/octet-stream"))
        assertEquals(
            DocumentType.PDF,
            DocumentLoader.detectTypeFromBytes("%PDF-1.7".toByteArray(), DocumentType.TXT)
        )
        assertNull(DocumentLoader.detectTypeFromBytes(byteArrayOf(0, 1, 2, 3, 4, 5), null))
    }

    @Test
    fun recentDocumentsStore_deduplicatesEphemeralWhatsappAndTelegramEntries() {
        val items = listOf(
            RecentDocument(
                uriString = "content://com.whatsapp.provider.media/item/uuid-new",
                fileName = "Rekap Wisudawan REV.doc",
                documentType = DocumentType.DOC,
                fileSizeBytes = 765952L,
                lastOpenedMillis = 3000L,
                isFavorite = false
            ),
            RecentDocument(
                uriString = "content://com.whatsapp.provider.media/item/uuid-old",
                fileName = "Rekap Wisudawan REV.doc",
                documentType = DocumentType.DOC,
                fileSizeBytes = 765952L,
                lastOpenedMillis = 1000L,
                isFavorite = true
            ),
            RecentDocument(
                uriString = "content://com.android.providers.media.documents/document/document%3A100",
                fileName = "PROPOSAL SKRIPSI revisi.docx",
                documentType = DocumentType.DOCX,
                fileSizeBytes = 2634473L,
                lastOpenedMillis = 2000L,
                isFavorite = false
            )
        )
        val deduped = RecentDocumentsStore.deduplicateRecents(items)
        assertEquals(2, deduped.size)
        assertEquals("Rekap Wisudawan REV.doc", deduped[0].fileName)
        assertTrue(deduped[0].isFavorite)
        assertEquals("PROPOSAL SKRIPSI revisi.docx", deduped[1].fileName)
    }

    @Test
    fun wordEditor_updateRunsPreservingSpansKeepsInlineFormatting() {
        val runs = listOf(
            com.example.docopen.model.TextRun("Contoh file "),
            com.example.docopen.model.TextRun("DOCX", bold = true),
            com.example.docopen.model.TextRun(" otomatis.")
        )
        val updated = com.example.docopen.ui.viewer.updateRunsPreservingSpans(
            runs,
            "Contoh file DOCX sangat otomatis."
        )
        assertEquals("Contoh file DOCX sangat otomatis.", updated.joinToString("") { it.text })
        val boldSegment = updated.firstOrNull { it.bold }
        assertEquals("DOCX", boldSegment?.text?.trim())
    }
}
