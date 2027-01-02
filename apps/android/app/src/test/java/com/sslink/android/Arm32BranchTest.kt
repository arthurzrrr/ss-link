package com.sslink.android

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class Arm32BranchTest {
    @Test
    fun encodesBranchToNextInstruction() {
        assertArrayEquals(
            byteArrayOf(0x00, 0x00, 0x00, 0xea.toByte()),
            Arm32Branch.branch(0x1000, 0x1008)
        )
    }

    @Test
    fun encodesLinkedBranch() {
        assertArrayEquals(
            byteArrayOf(0x00, 0x00, 0x00, 0xeb.toByte()),
            Arm32Branch.branch(0x1000, 0x1008, link = true)
        )
    }

    @Test
    fun encodesNegativeDisplacement() {
        assertArrayEquals(
            byteArrayOf(0xfe.toByte(), 0xff.toByte(), 0xff.toByte(), 0xea.toByte()),
            Arm32Branch.branch(0x1008, 0x1000)
        )
    }

    @Test
    fun rejectsUnalignedAddresses() {
        assertThrows(IllegalArgumentException::class.java) {
            Arm32Branch.branch(0x1001, 0x1008)
        }
    }

    @Test
    fun rejectsOutOfRangeTarget() {
        assertThrows(IllegalArgumentException::class.java) {
            Arm32Branch.branch(0x1000, 0x02001008)
        }
    }
}
