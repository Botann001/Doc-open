package com.example.docopen.data

import com.example.docopen.model.DocumentType
import com.example.docopen.parser.DocumentLoader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DocumentTabStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun tabStore_persistsLoadsAndPrunesOrphanRecoveryDirs() {
        val root = tempFolder.newFolder("app_files")
        val store = DocumentTabStore(root)

        val tabId = store.newTabId()
        val recFile = store.recoveryFileFor(tabId, "docx")
        recFile.writeBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04))

        val orphanDir = store.recoveryDirFor("orphan123")
        File(orphanDir, "document.docx").writeText("stale")

        val tab = OpenDocumentTab(
            id = tabId,
            displayName = "Proposal.docx",
            documentType = DocumentType.DOCX,
            sourceUriString = "content://docs/1",
            sourceFilePath = null,
            recoveryFilePath = recFile.absolutePath,
            fileSizeBytes = recFile.length(),
            isDirty = true,
            lastActiveMillis = 123456L
        )
        store.saveTabs(listOf(tab))

        val loaded = store.loadTabs()
        assertEquals(1, loaded.size)
        assertEquals("Proposal.docx", loaded[0].displayName)
        assertEquals(DocumentType.DOCX, loaded[0].documentType)
        assertTrue(loaded[0].isDirty)
        assertTrue(loaded[0].matchesSource("content://docs/1", null))
        assertFalse(loaded[0].matchesSource("content://docs/2", null))

        store.pruneOrphanRecoveryDirs(loaded.map { it.id }.toSet())
        assertFalse(orphanDir.exists())
        assertTrue(recFile.exists())

        store.deleteRecoveryFor(tabId)
        assertFalse(recFile.exists())
        // File hilang => tidak dikembalikan oleh loadTabs()
        assertTrue(store.loadTabs().isEmpty())
    }

    @Test
    fun documentLoader_detectsOdtRtfAndOfficeFormatsFromFile() {
        val rtfFile = tempFolder.newFile("catatan.bin")
        rtfFile.writeText("{\\rtf1\\ansi Halo Dunia}", StandardCharsets.US_ASCII)
        assertEquals(DocumentType.RTF, DocumentLoader.detectTypeFromFile(rtfFile))
        assertTrue(DocumentType.RTF.isOfficeFormat)

        val odtFile = tempFolder.newFile("dokumen.bin")
        ZipOutputStream(FileOutputStream(odtFile)).use { zos ->
            zos.putNextEntry(ZipEntry("mimetype"))
            zos.write("application/vnd.oasis.opendocument.text".toByteArray(StandardCharsets.US_ASCII))
            zos.closeEntry()
        }
        assertEquals(DocumentType.ODT, DocumentLoader.detectTypeFromFile(odtFile))
        assertTrue(DocumentType.ODT.isOfficeFormat)
        assertFalse(DocumentType.PDF.isOfficeFormat)
    }

    @Test
    fun pruneOrphanRecoveryDirs_preservesReservedInFlightTabDir() {
        val root = tempFolder.newFolder("race_files")
        val store = DocumentTabStore(root)

        val inFlightId = store.reserveTabId()
        val inFlightFile = store.recoveryFileFor(inFlightId, "pdf")
        inFlightFile.writeBytes("%PDF-1.4\n%%EOF".toByteArray(StandardCharsets.US_ASCII))

        val orphanDir = store.recoveryDirFor("stale999")
        File(orphanDir, "document.pdf").writeText("old")

        // Sebelum inFlightId tersimpan ke open_tabs.json, pruning tidak boleh menghapusnya.
        store.pruneOrphanRecoveryDirs(emptySet())
        assertTrue(inFlightFile.isFile)
        assertFalse(orphanDir.exists())

        // Setelah dilepas dan tidak terdaftar di activeTabIds, folder boleh dibersihkan.
        store.releaseTabId(inFlightId)
        store.pruneOrphanRecoveryDirs(emptySet())
        assertFalse(inFlightFile.exists())
    }

    @Test
    fun saveTabs_concurrentWritesKeepValidJsonAndCleanTempFiles() {
        val root = tempFolder.newFolder("concurrent_files")
        val store = DocumentTabStore(root)
        val tabId = store.newTabId()
        val recFile = store.recoveryFileFor(tabId, "pdf")
        recFile.writeBytes("%PDF-1.4\n%%EOF".toByteArray(StandardCharsets.US_ASCII))

        val threads = 8
        val executor = Executors.newFixedThreadPool(threads)
        val start = CountDownLatch(1)
        val done = CountDownLatch(threads)
        try {
            repeat(threads) { idx ->
                executor.submit {
                    start.await()
                    repeat(15) { iter ->
                        store.saveTabs(
                            listOf(
                                OpenDocumentTab(
                                    id = tabId,
                                    displayName = "FTI_${idx}_$iter.pdf",
                                    documentType = DocumentType.PDF,
                                    recoveryFilePath = recFile.absolutePath,
                                    fileSizeBytes = recFile.length(),
                                    lastActiveMillis = System.currentTimeMillis()
                                )
                            )
                        )
                    }
                    done.countDown()
                }
            }
            start.countDown()
            assertTrue(done.await(15, TimeUnit.SECONDS))
        } finally {
            executor.shutdownNow()
        }

        val loaded = store.loadTabs()
        assertEquals(1, loaded.size)
        assertEquals(tabId, loaded[0].id)
        val leftovers = root.listFiles()?.filter { it.name.endsWith(".tmp") }.orEmpty()
        assertTrue("Leftover temp files: $leftovers", leftovers.isEmpty())
    }

    @Test(expected = FileNotFoundException::class)
    fun documentLoader_detectTypeFromFileRejectsMissingPdfInsteadOfUsingHint() {
        val missing = File(tempFolder.root, "FTI.pdf")
        DocumentLoader.detectTypeFromFile(missing, "FTI.pdf", "application/pdf")
    }

    @Test(expected = FileNotFoundException::class)
    fun documentLoader_validatePdfFileRejectsMissingFile() {
        val missing = File(tempFolder.root, "hilang.pdf")
        DocumentLoader.validatePdfFile(missing)
    }

    @Test(expected = IllegalStateException::class)
    fun documentLoader_validatePdfFileRejectsEmptyFile() {
        val empty = tempFolder.newFile("kosong.pdf")
        DocumentLoader.validatePdfFile(empty)
    }
}
