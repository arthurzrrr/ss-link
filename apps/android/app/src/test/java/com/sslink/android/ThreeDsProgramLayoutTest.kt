package com.sslink.android

import org.junit.Assert.*
import org.junit.Test

class ThreeDsProgramLayoutTest {
    private fun putU32(bytes: ByteArray, at: Int, value: Long) {
        for (i in 0..3) bytes[at + i] = (value ushr (i * 8)).toByte()
    }

    private fun fixture(): Pair<ByteArray, ByteArray> {
        val ncsd = ByteArray(0x200)
        "NCSD".forEachIndexed { i, c -> ncsd[0x100 + i] = c.code.toByte() }
        putU32(ncsd, 0x120, 0x100L)

        val ncch = ByteArray(0x408)
        "NCCH".forEachIndexed { i, c -> ncch[0x100 + i] = c.code.toByte() }
        "CTR-P-EKJA".forEachIndexed { i, c -> ncch[0x150 + i] = c.code.toByte() }
        // Code: one 0x1000-byte page, with 0x900 bytes used.
        putU32(ncch, 0x210, 0x00100000L)
        putU32(ncch, 0x214, 1)
        putU32(ncch, 0x218, 0x900)
        // Data: two pages, with 0x1500 bytes used plus 0x100 bytes zero-fill.
        putU32(ncch, 0x230, 0x00200000L)
        putU32(ncch, 0x234, 2)
        putU32(ncch, 0x238, 0x1500)
        putU32(ncch, 0x23c, 0x100)
        return ncsd to ncch
    }

    @Test fun computesUnusedCodeAndDataTails() {
        val (ncsd, ncch) = fixture()
        val tails = ThreeDsProgramLayout.parse(ncsd, ncch)!!
        assertEquals(0x00100900L, tails.code.start)
        assertEquals(0x00101000L, tails.code.endExclusive)
        assertEquals(0x00201600L, tails.data.start)
        assertEquals(0x00202000L, tails.data.endExclusive)
        assertEquals("EKJA", tails.gameCode)
    }

    @Test fun rejectsWrongContainerAndPartitionMagic() {
        val (ncsd, ncch) = fixture()
        ncsd[0x100] = 0
        assertNull(ThreeDsProgramLayout.parse(ncsd, ncch))
        val (validNcsd, invalidNcch) = fixture()
        invalidNcch[0x100] = 0
        assertNull(ThreeDsProgramLayout.parse(validNcsd, invalidNcch))
    }

    @Test fun readsTheGameCodeFromTheNcchProductCode() {
        val (ncsd, ncch) = fixture()
        "CTR-P-EK2A".forEachIndexed { i, c -> ncch[0x150 + i] = c.code.toByte() }
        assertEquals("EK2A", ThreeDsProgramLayout.parse(ncsd, ncch)?.gameCode)
        "NOT-A-GAME".forEachIndexed { i, c -> ncch[0x150 + i] = c.code.toByte() }
        assertNull(ThreeDsProgramLayout.parse(ncsd, ncch))
    }

    @Test fun rejectsMisalignedOrImpossibleCodeRegion() {
        val (ncsd, ncch) = fixture()
        putU32(ncch, 0x210, 0x00100004L)
        assertNull(ThreeDsProgramLayout.parse(ncsd, ncch))
        val (ncsd2, ncch2) = fixture()
        putU32(ncch2, 0x218, 0x2000)
        assertNull(ThreeDsProgramLayout.parse(ncsd2, ncch2))
    }

    @Test fun rejectsOverflowingDataEnd() {
        val (ncsd, ncch) = fixture()
        putU32(ncch, 0x230, 0xfffff000L)
        putU32(ncch, 0x234, 1)
        putU32(ncch, 0x238, 0x1000)
        assertNull(ThreeDsProgramLayout.parse(ncsd, ncch))
    }
}
