package com.sslink.android

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class Arm32AssemblerTest {
    @Test
    fun assemblesRegisterListsAndRegisterCalls() {
        val result = Arm32Assembler.assemble(
            """
            push {r4, r5, r6, lr}
            blx r12
            pop {r4, r5, r6, pc}
            """.trimIndent(),
            0x1000L
        )
        assertArrayEquals(words(0xe92d4070L, 0xe12fff3cL, 0xe8bd8070L), result.bytes)
    }

    @Test
    fun assemblesConditionalArithmeticAndBranches() {
        val result = Arm32Assembler.assemble(
            """
            cmp r4, r3
            beq done
            addlo r4, r4, #1
            movlo r0, #0
            done:
            bx lr
            """.trimIndent(),
            0x2000L
        )
        assertArrayEquals(
            words(0xe1540003L, 0x0a000001L, 0x32844001L, 0x33a00000L, 0xe12fff1eL),
            result.bytes
        )
        assertEquals(0x2010L, result.labels["done"])
    }

    @Test
    fun assemblesLiteralPoolsAndMemoryOffsets() {
        val result = Arm32Assembler.assemble(
            """
            ldr r12, =slots
            ldrh r6, [r12, #4]
            str r1, [r0, #4]
            .pool
            """.trimIndent(),
            0x3000L,
            mapOf("slots" to 0x12345678L)
        )
        assertArrayEquals(words(0xe59fc004L, 0xe1dc60b4L, 0xe5801004L, 0x12345678L), result.bytes)
    }

    @Test
    fun emitsArmBranchAndRejectsOutOfRangeBranch() {
        assertArrayEquals(words(0xeb000000L), Arm32Assembler.callTo(0x4000L, 0x4008L))
        assertThrows(IllegalArgumentException::class.java) {
            Arm32Assembler.callTo(0x4000L, 0x9000000L)
        }
    }

    @Test
    fun rejectsUnsupportedInstructionInsteadOfGuessing() {
        assertThrows(IllegalStateException::class.java) {
            Arm32Assembler.assemble("vadd.f32 s0, s1, s2", 0x5000L)
        }
    }

    private fun words(vararg values: Long): ByteArray {
        val result = ByteArray(values.size * 4)
        values.forEachIndexed { index, value ->
            for (byte in 0..3) result[index * 4 + byte] = (value ushr (byte * 8)).toByte()
        }
        return result
    }
}
