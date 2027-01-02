package com.sslink.android

/**
 * Finds ARM-state functions by instruction fingerprints, matching the original 3DS engine.
 * A fingerprint must contain at least one fully specified instruction.
 */
internal object Arm32Fingerprint {
    data class Part(val mask: Long, val value: Long)

    fun parse(pattern: String): List<Part> {
        val parts = pattern.trim().split(Regex("\\s+")).map { token ->
            require(token.matches(Regex("[0-9a-fA-F.]{8}"))) { "Invalid ARM fingerprint token: $token" }
            val maskText = token.map { if (it == '.') '0' else 'f' }.joinToString("")
            val valueText = token.map { if (it == '.') '0' else it.lowercaseChar() }.joinToString("")
            Part(maskText.toLong(16), valueText.toLong(16))
        }
        require(parts.any { it.mask == 0xffffffffL }) { "Fingerprint needs one exact instruction" }
        return parts
    }

    /** Returns the sole matching address, or null for no match or ambiguous matches. */
    fun find(bytes: ByteArray, baseAddress: Long, pattern: List<Part>): Long? {
        if (baseAddress < 0 || baseAddress > 0xffffffffL || baseAddress % 4L != 0L) return null
        if (bytes.size < pattern.size * 4 || bytes.size % 4 != 0) return null
        val exactIndex = pattern.indexOfFirst { it.mask == 0xffffffffL }
        val exactValue = pattern[exactIndex].value
        var found: Long? = null
        val words = bytes.size / 4
        for (index in exactIndex until words - (pattern.size - exactIndex) + 1) {
            if (readU32(bytes, index * 4) != exactValue) continue
            val start = index - exactIndex
            if (start < 0 || start + pattern.size > words) continue
            val matches = pattern.indices.all { n ->
                val actual = readU32(bytes, (start + n) * 4)
                (actual and pattern[n].mask) == pattern[n].value
            }
            if (!matches) continue
            val address = baseAddress + start * 4L
            if (found != null) return null
            found = address
        }
        return found
    }

    /** Resolves an ARM B/BL target, including the original engine's literal indirect-jump form. */
    fun callTarget(bytes: ByteArray, baseAddress: Long, address: Long): Long? {
        val offset = address - baseAddress
        if (offset < 0 || offset > bytes.size - 4L || offset % 4L != 0L) return null
        val word = readU32(bytes, offset.toInt())
        if (((word ushr 25) and 7L) != 5L || (word ushr 28) == 15L) return null
        val direct = address + 8L + ((word.toInt() shl 8) shr 6)
        val indirectOffset = direct - baseAddress
        if (indirectOffset >= 0 && indirectOffset <= bytes.size - 8L && indirectOffset % 4L == 0L &&
            readU32(bytes, indirectOffset.toInt()) == 0xe51ff004L
        ) {
            return readU32(bytes, indirectOffset.toInt() + 4).takeIf { it != 0L }
        }
        return direct.takeIf { it in 0..0xffffffffL }
    }

    private fun readU32(bytes: ByteArray, offset: Int): Long =
        (bytes[offset].toLong() and 0xffL) or
            ((bytes[offset + 1].toLong() and 0xffL) shl 8) or
            ((bytes[offset + 2].toLong() and 0xffL) shl 16) or
            ((bytes[offset + 3].toLong() and 0xffL) shl 24)
}
