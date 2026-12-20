package com.example.docopen.data

import android.content.Context
import android.net.Uri
import com.example.docopen.model.DocumentType
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/**
 * Representasi satu tab dokumen terbuka beserta lokasi salinan pemulihan privatnya
 * (`filesDir/recovery/<id>/document.<ext>`), terinspirasi dari arsitektur TabManager + RecoveryStore Libreon.
 */
data class OpenDocumentTab(
    val id: String,
    val displayName: String,
    val documentType: DocumentType,
    val sourceUriString: String? = null,
    val sourceFilePath: String? = null,
    val recoveryFilePath: String,
    val fileSizeBytes: Long = 0L,
    val isDirty: Boolean = false,
    val lastActiveMillis: Long = System.currentTimeMillis()
) {
    val recoveryFile: File get() = File(recoveryFilePath)

    fun matchesSource(uriString: String?, filePath: String?): Boolean {
        if (!uriString.isNullOrBlank() && sourceUriString == uriString) return true
        if (!filePath.isNullOrBlank() && sourceFilePath == filePath) return true
        return false
    }
}

/**
 * Menyimpan daftar tab dokumen terbuka & file pemulihan di penyimpanan privat aplikasi
 * agar perubahan yang belum disimpan tetap aman bila aplikasi ditutup atau restart.
 */
class DocumentTabStore(private val rootDir: File) {

    constructor(context: Context) : this(context.filesDir)

    private val ioLock = Any()
    private val protectedTabIds = mutableSetOf<String>()
    private val indexFile: File = File(rootDir, "open_tabs.json")
    private val recoveryRoot: File = File(rootDir, "recovery")

    fun loadTabs(): List<OpenDocumentTab> = synchronized(ioLock) {
        if (!indexFile.isFile) return emptyList()
        val raw = runCatching { indexFile.readText(Charsets.UTF_8) }.getOrNull() ?: return emptyList()
        return deserializeTabs(raw).filter { it.recoveryFile.isFile }
    }

    fun saveTabs(tabs: List<OpenDocumentTab>) = synchronized(ioLock) {
        val trimmed = tabs.take(MAX_OPEN_TABS)
        val json = serializeTabs(trimmed)
        runCatching {
            rootDir.mkdirs()
            val tmp = File.createTempFile("open_tabs_", ".tmp", rootDir)
            try {
                FileOutputStream(tmp, false).use { fos ->
                    fos.write(json.toByteArray(Charsets.UTF_8))
                    fos.fd.sync()
                }
                if (!tmp.renameTo(indexFile)) {
                    tmp.copyTo(indexFile, overwrite = true)
                    tmp.delete()
                }
            } finally {
                if (tmp.exists()) tmp.delete()
            }
        }
    }

    fun newTabId(): String = UUID.randomUUID().toString().replace("-", "").take(12)

    /** Mengalokasikan ID tab dan menandainya sedang aktif dibuat agar tidak ikut terhapus oleh pruning. */
    fun reserveTabId(): String = synchronized(ioLock) {
        val id = newTabId()
        protectedTabIds.add(id)
        id
    }

    fun releaseTabId(tabId: String) = synchronized(ioLock) {
        protectedTabIds.remove(tabId)
    }

    fun recoveryDirFor(tabId: String): File = File(recoveryRoot, tabId).apply { mkdirs() }

    fun recoveryFileFor(tabId: String, extension: String): File {
        val cleanExt = extension.lowercase().replace(Regex("[^a-z0-9]"), "").ifBlank { "bin" }
        return File(recoveryDirFor(tabId), "document.$cleanExt")
    }

    fun deleteRecoveryFor(tabId: String) = synchronized(ioLock) {
        runCatching { File(recoveryRoot, tabId).deleteRecursively() }
    }

    fun pruneOrphanRecoveryDirs(activeTabIds: Set<String>) = synchronized(ioLock) {
        val dirs = recoveryRoot.listFiles() ?: return
        val keep = activeTabIds + protectedTabIds
        for (dir in dirs) {
            if (dir.isDirectory && dir.name !in keep) {
                runCatching { dir.deleteRecursively() }
            }
        }
    }

    companion object {
        const val MAX_OPEN_TABS = 12

        fun serializeTabs(tabs: List<OpenDocumentTab>): String {
            val arr = JSONArray()
            for (tab in tabs) {
                arr.put(
                    JSONObject().apply {
                        put("id", tab.id)
                        put("displayName", tab.displayName)
                        put("documentType", tab.documentType.name)
                        if (tab.sourceUriString != null) put("sourceUriString", tab.sourceUriString)
                        if (tab.sourceFilePath != null) put("sourceFilePath", tab.sourceFilePath)
                        put("recoveryFilePath", tab.recoveryFilePath)
                        put("fileSizeBytes", tab.fileSizeBytes)
                        put("isDirty", tab.isDirty)
                        put("lastActiveMillis", tab.lastActiveMillis)
                    }
                )
            }
            return arr.toString()
        }

        fun deserializeTabs(json: String): List<OpenDocumentTab> {
            val arr = runCatching { JSONArray(json) }.getOrNull() ?: return emptyList()
            val out = ArrayList<OpenDocumentTab>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id").takeIf { it.isNotBlank() } ?: continue
                val name = obj.optString("displayName").takeIf { it.isNotBlank() } ?: continue
                val typeName = obj.optString("documentType")
                val type = runCatching { DocumentType.valueOf(typeName) }.getOrNull() ?: continue
                val recoveryPath = obj.optString("recoveryFilePath").takeIf { it.isNotBlank() } ?: continue
                out.add(
                    OpenDocumentTab(
                        id = id,
                        displayName = name,
                        documentType = type,
                        sourceUriString = obj.optString("sourceUriString").takeIf { it.isNotBlank() },
                        sourceFilePath = obj.optString("sourceFilePath").takeIf { it.isNotBlank() },
                        recoveryFilePath = recoveryPath,
                        fileSizeBytes = obj.optLong("fileSizeBytes", 0L),
                        isDirty = obj.optBoolean("isDirty", false),
                        lastActiveMillis = obj.optLong("lastActiveMillis", System.currentTimeMillis())
                    )
                )
            }
            return out
        }

        /**
         * Menulis salinan file [sourceFile] ke lokasi asli (`targetUri` atau `targetLocalFile`) secara aman:
         * menulis penuh + verifikasi jumlah byte sebelum dianggap sukses.
         */
        fun writeFileSafelyToTarget(
            context: Context,
            sourceFile: File,
            targetUri: Uri?,
            targetLocalFile: File?
        ): Boolean {
            if (!sourceFile.isFile || sourceFile.length() == 0L) return false
            val expectedBytes = sourceFile.length()
            if (targetLocalFile != null && targetLocalFile.canWrite() && targetLocalFile != sourceFile) {
                return runCatching {
                    val tmp = File(targetLocalFile.parentFile, ".tmp_${System.currentTimeMillis()}_${targetLocalFile.name}")
                    sourceFile.inputStream().use { input ->
                        FileOutputStream(tmp, false).use { out ->
                            val copied = input.copyTo(out)
                            out.fd.sync()
                            if (copied != expectedBytes) return@runCatching false
                        }
                    }
                    if (!tmp.renameTo(targetLocalFile)) {
                        tmp.copyTo(targetLocalFile, overwrite = true)
                        tmp.delete()
                    }
                    true
                }.getOrDefault(false)
            }
            if (targetUri != null) {
                return runCatching {
                    val out = context.contentResolver.openOutputStream(targetUri, "wt") ?: return@runCatching false
                    val copied = sourceFile.inputStream().use { input ->
                        out.use { output -> input.copyTo(output) }
                    }
                    copied == expectedBytes
                }.getOrDefault(false)
            }
            return false
        }
    }
}
