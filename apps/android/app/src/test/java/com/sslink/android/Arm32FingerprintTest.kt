package com.sslink.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class Arm32FingerprintTest {
    @Test
    fun findsUniqueFingerprintAtItsVirtualAddress() {
        val bytes = words(0xe92d41f0L, 0xe1a04000L, 0xe2847b06L, 0xe1a00000L)
        val address = Arm32Fingerprint.find(
            bytes, 0x00100000L,
            Arm32Fingerprint.parse("e92d41f0 e1a04000 e2847b06")
        )
        assertEquals(0x00100000L, address)
    }

    @Test
    fun rejectsAmbiguousFingerprint() {
        val bytes = words(0xe92d41f0L, 0xe1a04000L, 0xe2847b06L, 0xe92d41f0L, 0xe1a04000L, 0xe2847b06L)
        assertNull(Arm32Fingerprint.find(bytes, 0x00100000L, Arm32Fingerprint.parse("e92d41f0 e1a04000 e2847b06")))
    }

    @Test
    fun supportsMaskedInstructionBytes() {
        val bytes = words(0xeb123456L, 0xe1a04000L)
        assertEquals(
            0x00100000L,
            Arm32Fingerprint.find(bytes, 0x00100000L, Arm32Fingerprint.parse("eb...... e1a04000"))
        )
    }

    @Test
    fun resolvesBackwardArmBranch() {
        // At 0x1008, an ARM branch with imm24=-4 targets 0x1000.
        val bytes = words(0xe1a00000L, 0xe1a00000L, 0xeafffffcL)
        assertEquals(0x1000L, Arm32Fingerprint.callTarget(bytes, 0x1000L, 0x1008L))
    }

    @Test
    fun rejectsThumbOrUnconditionalBranchEncoding() {
        val bytes = words(0xfa000000L)
        assertNull(Arm32Fingerprint.callTarget(bytes, 0x1000L, 0x1000L))
    }

    private fun words(vararg values: Long): ByteArray {
        val result = ByteArray(values.size * 4)
        values.forEachIndexed { index, value ->
            for (byte in 0..3) result[index * 4 + byte] = (value ushr (byte * 8)).toByte()
        }
        return result
    }
}
