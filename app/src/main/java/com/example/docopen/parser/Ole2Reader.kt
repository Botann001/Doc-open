package com.example.docopen.parser

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/**
 * Pure Kotlin reader for OLE2 Compound Binary Files (`.doc`, `.xls`, `.ppt`).
 * Parses DIFAT, FAT, Directory entries, MiniFAT, and MiniStream without AWT/POI dependencies.
 */
class Ole2Reader(private val data: ByteArray) {

    private data class DirEntry(
        val name: String,
        val objectType: Int, // 1=storage, 2=stream, 5=root
        val startSector: Int,
        val size: Long
    )

    private val sectorSize: Int
    private val miniSectorSize: Int
    private val miniStreamCutoff: Int
    private val fat: IntArray
    private val miniFat: IntArray
    private val entries: List<DirEntry>
    private val rootMiniStream: ByteArray

    init {
        require(data.size >= 512) { "File terlalu kecil untuk format OLE2" }
        val signature = byteArrayOf(
            0xD0.toByte(), 0xCF.toByte(), 0x11.toByte(), 0xE0.toByte(),
            0xA1.toByte(), 0xB1.toByte(), 0x1A.toByte(), 0xE1.toByte()
        )
        for (i in signature.indices) {
            require(data[i] == signature[i]) { "Header file bukan format OLE2 yang valid" }
        }

        val buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        val sectorShift = buf.getShort(0x1E).toInt() and 0xFFFF
        val miniSectorShift = buf.getShort(0x20).toInt() and 0xFFFF
        sectorSize = 1 shl sectorShift
        miniSectorSize = 1 shl miniSectorShift
        require(sectorSize == 512 || sectorSize == 4096) { "Ukuran sektor OLE2 tidak didukung: $sectorSize" }

        val numFatSectors = buf.getInt(0x2C)
        val firstDirSector = buf.getInt(0x30)
        miniStreamCutoff = buf.getInt(0x38)
        val firstMiniFatSector = buf.getInt(0x3C)
        val numMiniFatSectors = buf.getInt(0x40)
        val firstDifatSector = buf.getInt(0x44)
        val numDifatSectors = buf.getInt(0x48)

        val difatSectors = ArrayList<Int>(numFatSectors.coerceAtLeast(0))
        for (i in 0 until 109) {
            val sec = buf.getInt(0x4C + i * 4)
            if (sec >= 0) difatSectors.add(sec)
        }
        var currentDifatSec = firstDifatSector
        var difatLoops = 0
        while (currentDifatSec >= 0 && difatLoops < numDifatSectors + 4) {
            val off = sectorOffset(currentDifatSec)
            if (off < 0 || off + sectorSize > data.size) break
            val intsPerSec = (sectorSize / 4) - 1
            for (i in 0 until intsPerSec) {
                val sec = buf.getInt(off + i * 4)
                if (sec >= 0) difatSectors.add(sec)
            }
            currentDifatSec = buf.getInt(off + intsPerSec * 4)
            difatLoops++
        }

        val fatList = ArrayList<Int>()
        for (fatSec in difatSectors.take(numFatSectors.coerceAtLeast(difatSectors.size))) {
            val off = sectorOffset(fatSec)
            if (off < 0 || off + sectorSize > data.size) continue
            for (i in 0 until sectorSize / 4) {
                fatList.add(buf.getInt(off + i * 4))
            }
        }
        fat = fatList.toIntArray()

        val dirBytes = readFatChain(firstDirSector)
        entries = parseDirectory(dirBytes)

        val miniFatBytes = if (firstMiniFatSector >= 0 && numMiniFatSectors > 0) {
            readFatChain(firstMiniFatSector)
        } else {
            ByteArray(0)
        }
        val mfBuf = ByteBuffer.wrap(miniFatBytes).order(ByteOrder.LITTLE_ENDIAN)
        miniFat = IntArray(miniFatBytes.size / 4) { idx -> mfBuf.getInt(idx * 4) }

        val rootEntry = entries.firstOrNull { it.objectType == 5 }
        rootMiniStream = if (rootEntry != null && rootEntry.startSector >= 0 && rootEntry.size > 0) {
            readFatChain(rootEntry.startSector, rootEntry.size)
        } else {
            ByteArray(0)
        }
    }

    fun hasStream(name: String): Boolean =
        entries.any { it.objectType == 2 && it.name.equals(name, ignoreCase = true) }

    fun streamNames(): List<String> =
        entries.filter { it.objectType == 2 }.map { it.name }

    fun getStream(name: String): ByteArray? {
        val entry = entries.firstOrNull { it.objectType == 2 && it.name.equals(name, ignoreCase = true) }
            ?: return null
        if (entry.size <= 0L || entry.startSector < 0) return ByteArray(0)
        return if (entry.size < miniStreamCutoff && rootMiniStream.isNotEmpty()) {
            readMiniChain(entry.startSector, entry.size)
        } else {
            readFatChain(entry.startSector, entry.size)
        }
    }

    private fun sectorOffset(sector: Int): Int {
        if (sector < 0) return -1
        val offset = (sector.toLong() + 1L) * sectorSize.toLong()
        return if (offset > Int.MAX_VALUE) -1 else offset.toInt()
    }

    private fun readFatChain(startSector: Int, maxSize: Long = Long.MAX_VALUE): ByteArray {
        val out = ByteArrayOutputStream()
        var sec = startSector
        var visited = 0
        val maxSectors = (data.size / sectorSize) + 2
        while (sec >= 0 && sec < fat.size && visited < maxSectors && out.size() < maxSize) {
            val off = sectorOffset(sec)
            if (off < 0 || off + sectorSize > data.size) break
            val remaining = (maxSize - out.size()).coerceAtMost(sectorSize.toLong()).toInt()
            out.write(data, off, remaining)
            val next = fat[sec]
            if (next == sec || next == END_OF_CHAIN || next == FREE_SECT) break
            sec = next
            visited++
        }
        return out.toByteArray()
    }

    private fun readMiniChain(startSector: Int, size: Long): ByteArray {
        val out = ByteArrayOutputStream()
        var sec = startSector
        var visited = 0
        val maxSectors = (rootMiniStream.size / miniSectorSize) + 2
        while (sec >= 0 && sec < miniFat.size && visited < maxSectors && out.size() < size) {
            val off = sec * miniSectorSize
            if (off < 0 || off + miniSectorSize > rootMiniStream.size) break
            val remaining = (size - out.size()).coerceAtMost(miniSectorSize.toLong()).toInt()
            out.write(rootMiniStream, off, remaining)
            val next = miniFat[sec]
            if (next == sec || next == END_OF_CHAIN || next == FREE_SECT) break
            sec = next
            visited++
        }
        return out.toByteArray()
    }

    private fun parseDirectory(dirBytes: ByteArray): List<DirEntry> {
        val result = ArrayList<DirEntry>()
        val count = dirBytes.size / 128
        val buf = ByteBuffer.wrap(dirBytes).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until count) {
            val base = i * 128
            val nameLenBytes = buf.getShort(base + 0x40).toInt() and 0xFFFF
            val objType = dirBytes[base + 0x42].toInt() and 0xFF
            if (objType == 0) continue
            val usableBytes = (nameLenBytes - 2).coerceIn(0, 62)
            val name = String(dirBytes, base, usableBytes, StandardCharsets.UTF_16LE)
            val startSector = buf.getInt(base + 0x74)
            val sizeLow = buf.getInt(base + 0x78).toLong() and 0xFFFFFFFFL
            result.add(DirEntry(name, objType, startSector, sizeLow))
        }
        return result
    }

    companion object {
        private const val END_OF_CHAIN = -2 // 0xFFFFFFFE
        private const val FREE_SECT = -1    // 0xFFFFFFFF

        fun isOle2(bytes: ByteArray): Boolean {
            if (bytes.size < 8) return false
            return bytes[0] == 0xD0.toByte() &&
                bytes[1] == 0xCF.toByte() &&
                bytes[2] == 0x11.toByte() &&
                bytes[3] == 0xE0.toByte() &&
                bytes[4] == 0xA1.toByte() &&
                bytes[5] == 0xB1.toByte() &&
                bytes[6] == 0x1A.toByte() &&
                bytes[7] == 0xE1.toByte()
        }
    }
}
