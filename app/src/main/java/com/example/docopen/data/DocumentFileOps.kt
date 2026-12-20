package com.example.docopen.data

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

/**
 * Helper file I/O yang dipakai ViewModel untuk menyimpan, mencadangkan, dan
 * menamai file hasil. Bagian yang tidak butuh Context dibuat murni agar mudah diuji.
 */
object DocumentFileOps {

    private const val MAX_BACKUPS = 10
    private const val MAX_CONVERTED = 15
    private const val MAX_RECENT_CACHE = 20
    private const val MAX_RECENT_CACHE_FILE_BYTES = 48L * 1024L * 1024L

    /** Menimpa file/URI sumber. Mengembalikan true bila berhasil menulis. */
    fun writeToExistingTarget(
        context: Context,
        sourceUri: Uri?,
        sourceFile: File?,
        bytes: ByteArray
    ): Boolean {
        if (sourceFile != null && sourceFile.canWrite()) {
            return runCatching {
                FileOutputStream(sourceFile, false).use { it.write(bytes) }
                true
            }.getOrDefault(false)
        }
        if (sourceUri != null) {
            return runCatching {
                context.contentResolver.openOutputStream(sourceUri, "wt")?.use { out ->
                    out.write(bytes)
                } ?: return@runCatching false
                true
            }.getOrDefault(false)
        }
        return false
    }

    /**
     * Menyalin isi asli sumber ke `filesDir/backups` sebelum ditimpa.
     * Hanya [MAX_BACKUPS] cadangan terbaru yang disimpan. Mengembalikan true bila berhasil.
     */
    fun backupOriginal(context: Context, sourceUri: Uri?, sourceFile: File?, displayName: String): Boolean {
        val dir = File(context.filesDir, "backups").apply { mkdirs() }
        val target = File(dir, "${System.currentTimeMillis()}_${sanitizeFileName(displayName)}")
        val ok = runCatching {
            when {
                sourceFile != null && sourceFile.exists() ->
                    sourceFile.inputStream().use { input ->
                        target.outputStream().use { input.copyTo(it) }
                    }
                sourceUri != null ->
                    (context.contentResolver.openInputStream(sourceUri) ?: return@runCatching false).use { input ->
                        target.outputStream().use { input.copyTo(it) }
                    }
                else -> return@runCatching false
            }
            true
        }.getOrDefault(false)
        if (!ok) {
            target.delete()
            return false
        }
        pruneOldest(dir, MAX_BACKUPS)
        return true
    }

    fun convertedDir(context: Context): File {
        val dir = File(context.filesDir, "converted").apply { mkdirs() }
        pruneOldest(dir, MAX_CONVERTED)
        return dir
    }

    /**
     * Menyalin isi URI sementara (mis. WhatsApp/Telegram ACTION_VIEW) ke `filesDir/recent_cache`
     * dengan nama deterministik `<size>_<safeName>` agar tetap bisa dibuka ulang dari Dokumen Terbaru
     * tanpa duplikasi entri.
     */
    fun cacheEphemeralCopy(context: Context, sourceUri: Uri, displayName: String): File? {
        val dir = File(context.filesDir, "recent_cache").apply { mkdirs() }
        val safeName = sanitizeFileName(displayName).ifBlank { "Dokumen" }
        val tempFile = File(dir, "tmp_${System.currentTimeMillis()}_$safeName")
        val totalCopied = runCatching {
            val input = context.contentResolver.openInputStream(sourceUri) ?: return@runCatching -1L
            input.use { ins ->
                tempFile.outputStream().use { outs ->
                    val buf = ByteArray(16 * 1024)
                    var copied = 0L
                    while (true) {
                        val r = ins.read(buf)
                        if (r <= 0) break
                        copied += r
                        if (copied > MAX_RECENT_CACHE_FILE_BYTES) return@runCatching -1L
                        outs.write(buf, 0, r)
                    }
                    copied
                }
            }
        }.getOrDefault(-1L)

        if (totalCopied < 0L) {
            tempFile.delete()
            return null
        }

        val finalFile = File(dir, "${totalCopied}_$safeName")
        if (finalFile.exists() && finalFile != tempFile) {
            finalFile.delete()
        }
        val moved = tempFile.renameTo(finalFile)
        val result = if (moved) finalFile else tempFile
        result.setLastModified(System.currentTimeMillis())
        pruneOldest(dir, MAX_RECENT_CACHE)
        return result
    }

    /**
     * Menyalin file lokal yang sudah diverifikasi ke `filesDir/recent_cache` tanpa membaca ulang
     * URI sementara (`content://`) dari aplikasi pengirim.
     */
    fun cacheEphemeralCopyFromFile(context: Context, sourceFile: File, displayName: String): File? {
        if (!sourceFile.isFile || sourceFile.length() > MAX_RECENT_CACHE_FILE_BYTES) return null
        val dir = File(context.filesDir, "recent_cache").apply { mkdirs() }
        val safeName = sanitizeFileName(displayName).ifBlank { "Dokumen" }
        val tempFile = File(dir, "tmp_${System.currentTimeMillis()}_$safeName")
        val totalCopied = runCatching {
            sourceFile.inputStream().use { ins ->
                tempFile.outputStream().use { outs ->
                    ins.copyTo(outs)
                }
            }
        }.getOrDefault(-1L)

        if (totalCopied < 0L) {
            tempFile.delete()
            return null
        }

        val finalFile = File(dir, "${totalCopied}_$safeName")
        if (finalFile.exists() && finalFile != tempFile) {
            finalFile.delete()
        }
        val moved = tempFile.renameTo(finalFile)
        val result = if (moved) finalFile else tempFile
        result.setLastModified(System.currentTimeMillis())
        pruneOldest(dir, MAX_RECENT_CACHE)
        return result
    }

    /** Mencari salinan cache lokal berdasarkan nama & ukuran bila URI sementara lama sudah kedaluwarsa. */
    fun findCachedCopy(context: Context, displayName: String, expectedSize: Long): File? {
        val dir = File(context.filesDir, "recent_cache")
        if (!dir.exists()) return null
        val safeName = sanitizeFileName(displayName)
        if (expectedSize > 0L) {
            val exact = File(dir, "${expectedSize}_$safeName")
            if (exact.exists()) return exact
        }
        return dir.listFiles()?.firstOrNull { it.name.endsWith("_$safeName") }
    }

    fun isEphemeralUriString(uriString: String): Boolean {
        val lower = uriString.lowercase()
        return lower.contains("whatsapp") ||
            lower.contains("telegram") ||
            lower.contains("/recent_cache/") ||
            lower.contains("/cache/") ||
            lower.endsWith("/files/ppt_sidang.pptx")
    }

    fun uniqueTargetFile(dir: File, fileName: String): File {
        val clean = fileName.replace(Regex("[^a-zA-Z0-9._ -]"), "_")
        val candidate = File(dir, clean)
        if (!candidate.exists()) return candidate
        val base = clean.substringBeforeLast('.')
        val ext = clean.substringAfterLast('.', "")
        return File(dir, "${base}_${System.currentTimeMillis()}.$ext")
    }

    fun ensureExt(name: String, newExt: String): String {
        val cleanBase = name.substringBeforeLast('.').ifBlank { "Dokumen" }
        return "$cleanBase.$newExt"
    }

    /** Menjaga hanya [keep] file terbaru di [dir]. */
    fun pruneOldest(dir: File, keep: Int) {
        dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(keep)?.forEach { it.delete() }
    }

    fun sanitizeFileName(name: String): String = name.replace(Regex("[^a-zA-Z0-9._-]"), "_")

    /**
     * Meng-encode teks dengan encoding asli dokumen. UTF-16 diberi BOM agar tetap
     * terbaca. Jika ada karakter yang tidak bisa direpresentasikan encoding asli
     * (misalnya ISO-8859-1), jatuh kembali ke UTF-8.
     */
    fun encodeText(text: String, encodingName: String): Pair<ByteArray, String> {
        val charset = runCatching { Charset.forName(encodingName) }.getOrDefault(StandardCharsets.UTF_8)
        if (!charset.newEncoder().canEncode(text)) {
            return text.toByteArray(StandardCharsets.UTF_8) to StandardCharsets.UTF_8.name()
        }
        val body = text.toByteArray(charset)
        val bom = when (charset) {
            StandardCharsets.UTF_16LE -> byteArrayOf(0xFF.toByte(), 0xFE.toByte())
            StandardCharsets.UTF_16BE -> byteArrayOf(0xFE.toByte(), 0xFF.toByte())
            else -> ByteArray(0)
        }
        return (bom + body) to charset.name()
    }
}
