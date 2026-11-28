package com.example.docopen.parser

import com.example.docopen.model.DocumentType
import com.example.docopen.model.ParsedDocument
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

object TxtParser {
    private const val MAX_DISPLAY_BYTES = 4 * 1024 * 1024 // 4 MB guard for smooth UI

    fun parse(fileName: String, bytes: ByteArray, documentType: DocumentType = DocumentType.TXT): ParsedDocument.Text {
        val (charset, offset) = detectCharsetAndBomOffset(bytes)
        val truncated = bytes.size - offset > MAX_DISPLAY_BYTES
        val usableLen = (bytes.size - offset).coerceAtMost(MAX_DISPLAY_BYTES)
        val content = String(bytes, offset, usableLen, charset)
        val lines = content
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .split('\n')

        return ParsedDocument.Text(
            fileName = fileName,
            documentType = documentType,
            fileSizeBytes = bytes.size.toLong(),
            lines = lines,
            encodingName = charset.name(),
            isTruncated = truncated
        )
    }

    private fun detectCharsetAndBomOffset(bytes: ByteArray): Pair<Charset, Int> {
        if (bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte()
        ) {
            return StandardCharsets.UTF_8 to 3
        }
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            return StandardCharsets.UTF_16LE to 2
        }
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return StandardCharsets.UTF_16BE to 2
        }
        return if (isLikelyValidUtf8(bytes)) {
            StandardCharsets.UTF_8 to 0
        } else {
            StandardCharsets.ISO_8859_1 to 0
        }
    }

    private fun isLikelyValidUtf8(bytes: ByteArray): Boolean {
        var i = 0
        val limit = bytes.size.coerceAtMost(8192)
        while (i < limit) {
            val b = bytes[i].toInt() and 0xFF
            val following = when {
                b <= 0x7F -> 0
                b in 0xC2..0xDF -> 1
                b in 0xE0..0xEF -> 2
                b in 0xF0..0xF4 -> 3
                else -> return false
            }
            if (i + following >= limit) break
            for (j in 1..following) {
                val next = bytes[i + j].toInt() and 0xFF
                if (next and 0xC0 != 0x80) return false
            }
            i += following + 1
        }
        return true
    }
}
