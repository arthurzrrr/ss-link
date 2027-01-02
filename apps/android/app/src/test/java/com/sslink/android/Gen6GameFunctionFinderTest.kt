package com.sslink.android

import org.junit.Assert.*
import org.junit.Test

class Gen6GameFunctionFinderTest {
    private val patterns = listOf(
        "e92d41f0 e1a04000 e2847b06",
        "e92d40f0 e1a04000 e3a01001 e59008ac",
        "e92d4010 e1a04000 ec910a08 e28000e8",
        "e92d4070 e1a04000 e1a05001 e2841028",
        "e92d40f0 e1a04000 e3e00000 ed2d8b02 e24dd084",
        "e52d4004 e59018ac e2802b02",
        "e92d4010 e1a04000 e59f3080 e59418ac",
        "e92d4070 e3520008 e1a04000",
        "e92d0011 e59d0008 e59d400c ef000001 e59d2000 e5821000 e28dd004 e49d4004 e12fff1e"
    )

    private fun bytesFor(pattern: String): ByteArray {
        val words = pattern.split(" ").map { token ->
            token.replace('.', '0').toLong(16)
        }
        return ByteArray(words.size * 4).also { bytes ->
            words.forEachIndexed { index, word ->
                for (b in 0..3) bytes[index * 4 + b] = (word ushr (b * 8)).toByte()
            }
        }
    }

    @Test fun findsEverySupportedGen6FunctionUniquely() {
        val program = ByteArray(0x4000)
        val expected = mutableListOf<Long>()
        var offset = 0x100
        patterns.forEach { pattern ->
            val bytes = bytesFor(pattern)
            bytes.copyInto(program, offset)
            expected.add(Gen6GameFunctionFinder.PROGRAM_START + offset)
            offset += 0x300
        }
        val found = Gen6GameFunctionFinder.find(program)!!
        assertEquals(expected[0], found.create)
        assertEquals(expected[1], found.remove)
        assertEquals(expected[2], found.place)
        assertEquals(expected[3], found.turn)
        assertEquals(expected[4], found.tread)
        assertEquals(expected[5], found.shade)
        assertEquals(expected[6], found.shadow)
        assertEquals(expected[7], found.animate)
        assertEquals(expected[8], found.controlMemory)
    }

    @Test fun refusesIncompleteOrAmbiguousProgram() {
        val program = ByteArray(0x4000)
        assertNull(Gen6GameFunctionFinder.find(program))
        val duplicate = ByteArray(0x4000)
        val first = bytesFor(patterns.first())
        first.copyInto(duplicate, 0x100)
        first.copyInto(duplicate, 0x200)
        assertNull(Gen6GameFunctionFinder.find(duplicate))
    }

    @Test fun rejectsUnexpectedProgramBase() {
        assertNull(Gen6GameFunctionFinder.find(ByteArray(0x4000), 0x200000L))
    }
}
