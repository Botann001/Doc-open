package com.example.docopen.parser

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.example.docopen.model.DocumentType
import com.example.docopen.model.ParsedDocument
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.util.zip.ZipInputStream

data class ResolvedUriMeta(
    val displayName: String,
    val sizeBytes: Long,
    val mimeType: String?
)

object DocumentLoader {

    private const val MAX_IN_MEMORY_OFFICE_BYTES = 48 * 1024 * 1024 // 48 MB

    fun queryMeta(context: Context, uri: Uri): ResolvedUriMeta {
        if (uri.scheme == ContentResolver.SCHEME_FILE) {
            val file = uri.path?.let { File(it) }
            if (file != null && file.exists()) {
                return ResolvedUriMeta(file.name, file.length(), null)
            }
        }
        var name: String? = null
        var size: Long = -1L
        val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull()
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (nameIdx >= 0) name = cursor.getString(nameIdx)
                        if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) size = cursor.getLong(sizeIdx)
                    }
                }
        }
        val finalName = name?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: "Dokumen"
        return ResolvedUriMeta(finalName, size.coerceAtLeast(0L), mime)
    }

    suspend fun loadFromUri(context: Context, uri: Uri): ParsedDocument = withContext(Dispatchers.IO) {
        val meta = queryMeta(context, uri)
        val hintType = detectTypeHint(meta.displayName, meta.mimeType)

        if (hintType == DocumentType.PDF) {
            val cachedPdf = copyToPdfCache(context, uri, meta.displayName)
            return@withContext ParsedDocument.Pdf(
                fileName = meta.displayName,
                documentType = DocumentType.PDF,
                fileSizeBytes = cachedPdf.length(),
                localFile = cachedPdf
            )
        }

        val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
            readBytesBounded(input, MAX_IN_MEMORY_OFFICE_BYTES)
        } ?: throw IllegalStateException("Tidak dapat membuka file: ${meta.displayName}")

        val resolvedType = detectTypeFromBytes(bytes, hintType)
            ?: throw IllegalArgumentException("Format file tidak dikenali: ${meta.displayName}")

        if (resolvedType == DocumentType.PDF) {
            val cachedPdf = writePdfCacheBytes(context, meta.displayName, bytes)
            return@withContext ParsedDocument.Pdf(
                fileName = meta.displayName,
                documentType = DocumentType.PDF,
                fileSizeBytes = cachedPdf.length(),
                localFile = cachedPdf
            )
        }

        parseBytes(meta.displayName, resolvedType, bytes)
    }

    suspend fun loadFromFile(context: Context, file: File): ParsedDocument = withContext(Dispatchers.IO) {
        if (!file.isFile) {
            throw FileNotFoundException("File dokumen tidak ditemukan: ${file.name}")
        }
        val hintType = detectTypeHint(file.name, null)
        if (hintType == DocumentType.PDF) {
            validatePdfFile(file)
            return@withContext ParsedDocument.Pdf(
                fileName = file.name,
                documentType = DocumentType.PDF,
                fileSizeBytes = file.length(),
                localFile = file
            )
        }
        val bytes = file.inputStream().use { readBytesBounded(it, MAX_IN_MEMORY_OFFICE_BYTES) }
        val resolvedType = detectTypeFromBytes(bytes, hintType)
            ?: throw IllegalArgumentException("Format file tidak dikenali: ${file.name}")
        if (resolvedType == DocumentType.PDF) {
            validatePdfFile(file)
            return@withContext ParsedDocument.Pdf(
                fileName = file.name,
                documentType = DocumentType.PDF,
                fileSizeBytes = file.length(),
                localFile = file
            )
        }
        parseBytes(file.name, resolvedType, bytes)
    }

    internal fun validatePdfFile(file: File) {
        if (!file.isFile) {
            throw FileNotFoundException("File PDF tidak ditemukan: ${file.name}")
        }
        if (file.length() == 0L) {
            throw IllegalStateException("File PDF kosong: ${file.name}")
        }
    }

    fun parseBytes(fileName: String, type: DocumentType, bytes: ByteArray): ParsedDocument {
        return when (type) {
            DocumentType.TXT -> TxtParser.parse(fileName, bytes, DocumentType.TXT)
            DocumentType.DOCX -> DocxParser.parse(fileName, bytes)
            DocumentType.DOC -> {
                if (isZipSignature(bytes)) DocxParser.parse(fileName, bytes)
                else DocBinaryParser.parse(fileName, bytes)
            }
            DocumentType.XLSX -> XlsxParser.parse(fileName, bytes)
            DocumentType.XLS -> {
                if (isZipSignature(bytes)) XlsxParser.parse(fileName, bytes)
                else XlsBinaryParser.parse(fileName, bytes)
            }
            DocumentType.PPTX -> PptxParser.parse(fileName, bytes)
            DocumentType.PPT -> {
                if (isZipSignature(bytes)) PptxParser.parse(fileName, bytes)
                else PptBinaryParser.parse(fileName, bytes)
            }
            DocumentType.ODT, DocumentType.RTF, DocumentType.ODS, DocumentType.ODP ->
                throw IllegalArgumentException("Format ${type.label} membutuhkan mesin LibreOfficeKit")
            DocumentType.PDF -> throw IllegalArgumentException("Gunakan loadFromUri/loadFromFile untuk PDF")
        }
    }

    /**
     * Mendeteksi tipe dokumen dari stream/file kecil (header 16 KB pertama + hint ekstensi/MIME)
     * tanpa perlu memuat file besar ke RAM.
     */
    fun detectTypeFromFile(file: File, displayName: String? = null, mimeType: String? = null): DocumentType? {
        if (!file.isFile) {
            throw FileNotFoundException("File dokumen tidak ditemukan: ${displayName ?: file.name}")
        }
        val hint = detectTypeHint(displayName ?: file.name, mimeType)
        val header = runCatching {
            file.inputStream().use { ins ->
                val buf = ByteArray(16 * 1024)
                val r = ins.read(buf)
                if (r > 0) buf.copyOf(r) else ByteArray(0)
            }
        }.getOrDefault(ByteArray(0))
        if (header.size >= 5 &&
            header[0] == '%'.code.toByte() &&
            header[1] == 'P'.code.toByte() &&
            header[2] == 'D'.code.toByte() &&
            header[3] == 'F'.code.toByte()
        ) {
            return DocumentType.PDF
        }
        if (header.size >= 5 && String(header, 0, 5, Charsets.US_ASCII) == "{\\rtf") {
            return DocumentType.RTF
        }
        if (isZipSignature(header)) {
            val zipType = sniffZipFromFile(file)
            if (zipType != null) return zipType
        }
        if (hint != null) return hint
        if (Ole2Reader.isOle2(header)) {
            val full = runCatching { file.inputStream().use { readBytesBounded(it, MAX_IN_MEMORY_OFFICE_BYTES) } }.getOrNull()
            if (full != null) {
                sniffOle2Type(full)?.let { return it }
            }
        }
        return if (looksLikePlainText(header)) DocumentType.TXT else null
    }

    private fun sniffZipFromFile(file: File): DocumentType? {
        return runCatching {
            java.util.zip.ZipFile(file).use { zf ->
                when {
                    zf.getEntry("word/document.xml") != null -> DocumentType.DOCX
                    zf.getEntry("xl/workbook.xml") != null -> DocumentType.XLSX
                    zf.getEntry("ppt/presentation.xml") != null -> DocumentType.PPTX
                    zf.getEntry("mimetype") != null -> {
                        val mime = zf.getInputStream(zf.getEntry("mimetype")).bufferedReader().readText().trim()
                        when {
                            mime.contains("opendocument.text") -> DocumentType.ODT
                            mime.contains("opendocument.spreadsheet") -> DocumentType.ODS
                            mime.contains("opendocument.presentation") -> DocumentType.ODP
                            else -> null
                        }
                    }
                    else -> null
                }
            }
        }.getOrNull()
    }

    fun detectTypeHint(fileName: String?, mimeType: String?): DocumentType? {
        val ext = fileName?.substringAfterLast('.', "")?.takeIf { it.isNotBlank() && it != fileName }
        return DocumentType.fromExtension(ext) ?: DocumentType.fromMimeType(mimeType)
    }

    internal fun detectTypeFromBytes(bytes: ByteArray, hint: DocumentType?): DocumentType? {
        if (bytes.size >= 5 &&
            bytes[0] == '%'.code.toByte() &&
            bytes[1] == 'P'.code.toByte() &&
            bytes[2] == 'D'.code.toByte() &&
            bytes[3] == 'F'.code.toByte()
        ) {
            return DocumentType.PDF
        }
        if (isZipSignature(bytes)) {
            val zipDetected = sniffOoxmlFromZip(bytes)
            if (zipDetected != null) return zipDetected
        }
        if (Ole2Reader.isOle2(bytes)) {
            val oleDetected = sniffOle2Type(bytes)
            if (oleDetected != null) return oleDetected
        }
        return hint ?: if (looksLikePlainText(bytes)) DocumentType.TXT else null
    }

    private fun sniffOoxmlFromZip(bytes: ByteArray): DocumentType? {
        return runCatching {
            ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    val n = entry.name.lowercase()
                    when {
                        n == "word/document.xml" -> return@runCatching DocumentType.DOCX
                        n == "xl/workbook.xml" -> return@runCatching DocumentType.XLSX
                        n == "ppt/presentation.xml" -> return@runCatching DocumentType.PPTX
                    }
                    zis.closeEntry()
                }
            }
            null
        }.getOrNull()
    }

    private fun sniffOle2Type(bytes: ByteArray): DocumentType? {
        return runCatching {
            val ole = Ole2Reader(bytes)
            when {
                ole.hasStream("WordDocument") -> DocumentType.DOC
                ole.hasStream("Workbook") || ole.hasStream("Book") -> DocumentType.XLS
                ole.hasStream("PowerPoint Document") -> DocumentType.PPT
                else -> null
            }
        }.getOrNull()
    }

    private fun isZipSignature(bytes: ByteArray): Boolean =
        bytes.size >= 4 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte()

    private fun looksLikePlainText(bytes: ByteArray): Boolean {
        val sample = bytes.size.coerceAtMost(2048)
        var nonPrintable = 0
        for (i in 0 until sample) {
            val b = bytes[i].toInt() and 0xFF
            if (b == 0) return false
            if (b < 0x09 || (b in 0x0E..0x1F && b != 0x1B)) nonPrintable++
        }
        return sample == 0 || nonPrintable * 20 < sample
    }

    private const val PDF_CACHE_KEEP = 5

    /** Folder cache PDF; file lama selain [PDF_CACHE_KEEP] terbaru dibersihkan setiap kali dipakai. */
    private fun pdfCacheDir(context: Context): File {
        val dir = File(context.cacheDir, "pdf_viewer_cache").apply { mkdirs() }
        dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(PDF_CACHE_KEEP)?.forEach { it.delete() }
        return dir
    }

    private fun copyToPdfCache(context: Context, uri: Uri, name: String): File {
        val dir = pdfCacheDir(context)
        val safeName = name.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val outFile = File(dir, "${System.currentTimeMillis()}_$safeName.pdf")
        context.contentResolver.openInputStream(uri)?.use { input ->
            outFile.outputStream().use { output -> input.copyTo(output) }
        } ?: throw IllegalStateException("Gagal membaca file PDF")
        return outFile
    }

    private fun writePdfCacheBytes(context: Context, name: String, bytes: ByteArray): File {
        val dir = pdfCacheDir(context)
        val safeName = name.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val outFile = File(dir, "${System.currentTimeMillis()}_$safeName.pdf")
        outFile.writeBytes(bytes)
        return outFile
    }

    private fun readBytesBounded(input: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val read = input.read(buf)
            if (read <= 0) break
            total += read
            if (total > maxBytes) {
                throw IllegalArgumentException("Ukuran file melebihi batas 48 MB")
            }
            out.write(buf, 0, read)
        }
        return out.toByteArray()
    }
}
