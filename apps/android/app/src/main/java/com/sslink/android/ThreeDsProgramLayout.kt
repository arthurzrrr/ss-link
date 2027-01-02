package com.sslink.android

import java.io.File
import java.io.RandomAccessFile

/**
 * Reads the 3DS NCSD/NCCH ExHeader layout used by the original ss-link engine.
 *
 * Returned addresses are guest virtual addresses, not offsets in the ROM file.
 * This parser only identifies the unused tails; callers must still verify that
 * the complete ranges are mapped in the live guest process before writing.
 */
internal object ThreeDsProgramLayout {
    private const val UNIT = 0x200L
    private const val PAGE = 0x1000L
    private const val NCSD_MAGIC_OFFSET = 0x100
    private const val NCSD_GAME_PARTITION_OFFSET = 0x120
    private const val NCCH_MAGIC_OFFSET = 0x100
    private const val HEADER_SIZE = 0x408

    private data class Part(val address: Long, val pages: Long, val size: Long)

    data class Tail(val start: Long, val endExclusive: Long) {
        val size: Long get() = endExclusive - start
        val isEmpty: Boolean get() = size == 0L
    }

    data class Tails(val code: Tail, val data: Tail, val gameCode: String)

    /** Reads the NCSD partition and NCCH header from a copied ROM file without loading the whole ROM. */
    fun read(file: File): Tails? {
        if (!file.isFile || file.length() < 0x200L) return null
        return runCatching {
            RandomAccessFile(file, "r").use { rom ->
                val ncsd = ByteArray(0x200)
                rom.seek(0L)
                rom.readFully(ncsd)
                if (!hasMagic(ncsd, NCSD_MAGIC_OFFSET, "NCSD")) return@use null
                val partitionUnits = u32(ncsd, NCSD_GAME_PARTITION_OFFSET) ?: return@use null
                if (partitionUnits == 0L || partitionUnits > Long.MAX_VALUE / UNIT) return@use null
                val partitionAt = partitionUnits * UNIT
                if (partitionAt > rom.length() - HEADER_SIZE) return@use null
                val ncch = ByteArray(HEADER_SIZE)
                rom.seek(partitionAt)
                rom.readFully(ncch)
                parse(ncsd, ncch)
            }
        }.getOrNull()
    }

    /** Both inputs are exact header slices read from the ROM. */
    fun parse(ncsd: ByteArray, ncch: ByteArray): Tails? {
        if (ncsd.size < 0x200 || ncch.size < HEADER_SIZE) return null
        if (!hasMagic(ncsd, NCSD_MAGIC_OFFSET, "NCSD")) return null
        if (!hasMagic(ncch, NCCH_MAGIC_OFFSET, "NCCH")) return null

        val partitionUnits = u32(ncsd, NCSD_GAME_PARTITION_OFFSET) ?: return null
        if (partitionUnits == 0L || partitionUnits > Long.MAX_VALUE / UNIT) return null

        val productCode = String(ncch, 0x150, 16, Charsets.US_ASCII).trimEnd('\u0000', ' ')
        if (!productCode.startsWith("CTR-P-") || productCode.length < 10) return null
        val gameCode = productCode.takeLast(4)
        val code = part(ncch, 0x210) ?: return null
        val data = part(ncch, 0x230) ?: return null
        val zeroFill = u32(ncch, 0x23c) ?: return null
        val codeTail = tail(code.address, code.size) ?: return null
        val dataEnd = safeAdd(data.address, data.size) ?: return null
        val dataWithZeroFill = safeAdd(dataEnd, zeroFill) ?: return null
        val dataTail = tail(dataWithZeroFill, 0L) ?: return null

        if (codeTail.endExclusive > 0x1_0000_0000L ||
            dataTail.endExclusive > 0x1_0000_0000L
        ) return null
        if (codeTail.start > codeTail.endExclusive || dataTail.start > dataTail.endExclusive) return null
        return Tails(codeTail, dataTail, gameCode)
    }

    private fun part(bytes: ByteArray, offset: Int): Part? {
        val address = u32(bytes, offset) ?: return null
        val pages = u32(bytes, offset + 4) ?: return null
        val size = u32(bytes, offset + 8) ?: return null
        if (address == 0L || address % PAGE != 0L || pages == 0L || size == 0L) return null
        if (pages > Long.MAX_VALUE / PAGE || size > pages * PAGE) return null
        if (safeAdd(address, size) == null) return null
        return Part(address, pages, size)
    }

    private fun tail(address: Long, size: Long): Tail? {
        val end = safeAdd(address, size) ?: return null
        val startAligned = alignUp(end, 4L) ?: return null
        val endAligned = alignUp(end, PAGE) ?: return null
        if (startAligned < 0L || endAligned < 0L || startAligned > endAligned) return null
        return Tail(startAligned, endAligned)
    }

    private fun alignUp(value: Long, alignment: Long): Long {
        if (value < 0L || alignment <= 0L) return -1L
        val remainder = value % alignment
        return if (remainder == 0L) value else safeAdd(value, alignment - remainder) ?: -1L
    }

    private fun safeAdd(a: Long, b: Long): Long? =
        if (a < 0L || b < 0L || a > Long.MAX_VALUE - b) null else a + b

    private fun hasMagic(bytes: ByteArray, offset: Int, magic: String): Boolean =
        offset >= 0 && offset + magic.length <= bytes.size &&
            magic.indices.all { bytes[offset + it].toInt().toChar() == magic[it] }

    private fun u32(bytes: ByteArray, offset: Int): Long? {
        if (offset < 0 || offset > bytes.size - 4) return null
        return (bytes[offset].toLong() and 0xffL) or
            ((bytes[offset + 1].toLong() and 0xffL) shl 8) or
            ((bytes[offset + 2].toLong() and 0xffL) shl 16) or
            ((bytes[offset + 3].toLong() and 0xffL) shl 24)
    }
}
