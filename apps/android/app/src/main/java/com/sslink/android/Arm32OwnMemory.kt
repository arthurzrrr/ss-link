package com.sslink.android

/**
 * Reserves the same guest-owned 3DS memory page as the original Gen-6 engine.
 * The request is made through the game's own svcControlMemory wrapper.
 */
internal class Arm32OwnMemory(
    callPlace: Arm32CallPlace,
    private val controlMemoryFunction: Long
) {
    private val caller = Arm32GameCaller(callPlace)
    private var retryFrames = 0

    init {
        require(controlMemoryFunction in 0..0xffffffffL)
        require(caller.requiredBlockSize <= 0x1000) {
            "The guest call trampoline does not fit in the available program tail"
        }
    }

    /**
     * Must be checked every emulated frame: loading a save state can remove the
     * allocation. False means the page is not yet safe to use.
     */
    fun ready(): Boolean {
        val marker = AzaharGameMemory.read(MEMORY_AT, WORD)?.let { readU32(it, 0) }
        if (marker != null) retryFrames = 0
        if (marker == MEMORY_MARK) {
            return AzaharGameMemory.read(MEMORY_AT + MEMORY_SIZE - WORD, WORD) != null
        }

        if (marker != null) {
            val page = AzaharGameMemory.read(MEMORY_AT, MEMORY_SIZE) ?: return false
            if (page.any { it.toInt() != 0 }) return false
            return AzaharGameMemory.write(MEMORY_AT, u32Bytes(MEMORY_MARK))
        }

        if (retryFrames > 0) {
            retryFrames--
            return false
        }

        val requested = caller.start(
            function = controlMemoryFunction,
            args = listOf(
                caller.scratch,
                MEMORY_AT,
                0L,
                MEMORY_SIZE.toLong(),
                COMMIT,
                READ_WRITE
            )
        )
        if (requested) retryFrames = RETRY_AFTER_FRAMES
        return false
    }

    companion object {
        private const val WORD = 4
        private const val MEMORY_AT = 0x0f000000L
        private const val MEMORY_SIZE = 0x1000
        private const val MEMORY_MARK = 0x4d4f5353L // "SSOM"
        private const val COMMIT = 3L
        private const val READ_WRITE = 3L
        private const val RETRY_AFTER_FRAMES = 60

        private fun readU32(bytes: ByteArray, offset: Int): Long =
            (bytes[offset].toLong() and 0xffL) or
                ((bytes[offset + 1].toLong() and 0xffL) shl 8) or
                ((bytes[offset + 2].toLong() and 0xffL) shl 16) or
                ((bytes[offset + 3].toLong() and 0xffL) shl 24)

        private fun u32Bytes(value: Long): ByteArray =
            ByteArray(4) { index -> (value ushr (index * 8)).toByte() }
    }
}
