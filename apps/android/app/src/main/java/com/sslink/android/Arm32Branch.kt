package com.sslink.android

/**
 * Encodes ARM-state B/BL instructions used by the Gen-6 guest-code hook layer.
 *
 * ARM branches are relative to the instruction address + 8 and have a signed
 * 24-bit word displacement. Thumb code is deliberately not supported here.
 */
internal object Arm32Branch {
    private const val WORD_BYTES = 4L
    private const val MIN_WORD_OFFSET = -0x800000L
    private const val MAX_WORD_OFFSET = 0x7fffffL

    fun branch(from: Long, to: Long, link: Boolean = false): ByteArray {
        require(from >= 0 && from <= 0xffffffffL) { "Source address is outside 32-bit memory" }
        require(to >= 0 && to <= 0xffffffffL) { "Target address is outside 32-bit memory" }
        require(from % WORD_BYTES == 0L && to % WORD_BYTES == 0L) {
            "ARM branch addresses must be 4-byte aligned"
        }

        val displacement = (to - (from + 8L)) / WORD_BYTES
        require(displacement in MIN_WORD_OFFSET..MAX_WORD_OFFSET) {
            "ARM branch target is out of range"
        }

        val opcode = (if (link) 0xeb000000L else 0xea000000L) or
            (displacement and 0x00ffffffL)
        return byteArrayOf(
            (opcode and 0xff).toByte(),
            ((opcode ushr 8) and 0xff).toByte(),
            ((opcode ushr 16) and 0xff).toByte(),
            ((opcode ushr 24) and 0xff).toByte()
        )
    }
}
