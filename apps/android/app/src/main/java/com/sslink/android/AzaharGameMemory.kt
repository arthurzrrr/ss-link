package com.sslink.android

/**
 * Safe Kotlin facade for Azahar's ss-link virtual-memory exports.
 *
 * Addresses are 32-bit virtual addresses from the running 3DS process,
 * not offsets into Libretro SYSTEM_RAM.
 */
data class GameMemoryRegion(
    val base: Long,
    val size: Long
) {
    val endExclusive: Long
        get() = base + size

    fun contains(address: Long, length: Int): Boolean {
        if (length <= 0 || address < base || address >= endExclusive) return false
        return length.toLong() <= endExclusive - address
    }
}

object AzaharGameMemory {
    private const val ADDRESS_SPACE_SIZE = 0x1_0000_0000L
    private const val MAX_READ_WRITE_BYTES = 16 * 1024 * 1024

    @Volatile
    private var cachedRegions: List<GameMemoryRegion>? = null

    /** Invalidate when a ROM/core is started or stopped. */
    fun invalidate() {
        synchronized(this) { cachedRegions = null }
    }

    /** Returns a cached, validated map; querying the native core every frame is unnecessary. */
    fun regions(maxRegions: Int = 512): List<GameMemoryRegion> {
        if (maxRegions <= 0) return emptyList()
        cachedRegions?.let { return it }
        synchronized(this) {
            cachedRegions?.let { return it }
            val raw = NativeCore.nativeGetGameMemoryRegions(512)
            val result = ArrayList<GameMemoryRegion>(raw.size / 2)
            var index = 0
            while (index + 1 < raw.size) {
                val base = raw[index]
                val size = raw[index + 1]
                if (base >= 0 && size > 0 &&
                    base < ADDRESS_SPACE_SIZE &&
                    size <= ADDRESS_SPACE_SIZE - base
                ) {
                    result.add(GameMemoryRegion(base, size))
                }
                index += 2
            }
            return result.sortedBy { it.base }.also { if (it.isNotEmpty()) cachedRegions = it }
        }
    }

    /** Reads only when the complete range belongs to one mapped game-memory region. */
    fun read(address: Long, length: Int): ByteArray? {
        if (length <= 0 || length > MAX_READ_WRITE_BYTES) return null
        if (regions().none { it.contains(address, length) }) return null
        return NativeCore.nativeReadGameMemory(address, length)
            .takeIf { it.size == length }
    }

    /** Writes only when the complete range belongs to one mapped game-memory region. */
    fun write(address: Long, bytes: ByteArray): Boolean {
        if (bytes.isEmpty() || bytes.size > MAX_READ_WRITE_BYTES) return false
        if (regions().none { it.contains(address, bytes.size) }) return false
        return NativeCore.nativeWriteGameMemory(address, bytes)
    }

    /**
     * Writes ARM-state instructions through Azahar's code-aware memory export.
     * The native export invalidates the JIT cache after the write.
     */
    fun writeCode(address: Long, instructions: ByteArray): Boolean {
        if (address < 0 || address > 0xffffffffL || address % 4L != 0L) return false
        if (instructions.isEmpty() || instructions.size % 4 != 0) return false
        if (instructions.size > MAX_READ_WRITE_BYTES) return false
        if (regions().none { it.contains(address, instructions.size) }) return false
        return NativeCore.nativeWriteGameMemory(address, instructions)
    }
}
