package com.sslink.android

internal data class Arm32HookSite(
    val address: Long,
    val game: ByteArray,
    val ours: ByteArray
)

internal data class Arm32HookBlock(
    val address: Long,
    val bytes: ByteArray
)

internal data class Arm32Hooks(
    val block: Arm32HookBlock,
    val sites: List<Arm32HookSite>
)

/**
 * Reconciles injected ARM hooks against the live guest process on every frame.
 * It never overwrites an unknown patch or a block that is not ours.
 */
internal class Arm32CodeHooks(
    private val dataMark: Long,
    private val dataOffset: Int,
    private val dataSize: Int
) {
    private data class KnownCode(val address: Long, val length: Int, val hooks: Arm32Hooks?)
    private var known: KnownCode? = null

    init {
        require(dataMark in 0..0xffffffffL)
        require(dataOffset >= 4 && dataSize >= 0)
    }

    fun look(base: Long, size: Int): State? {
        if (size < 4) return null
        val bytes = AzaharGameMemory.read(base, size) ?: return null
        val mark = readU32(bytes, 0)
        if (mark == dataMark) return State.OURS
        return if (bytes.any { it.toInt() != 0 }) State.TAKEN else State.FREE
    }

    enum class State { FREE, OURS, TAKEN }

    fun keep(
        codeAddress: Long?,
        codeLength: Int,
        find: (ByteArray) -> Arm32Hooks?,
        data: ByteArray
    ): Boolean {
        if (codeAddress == null || codeLength <= 0) {
            known = null
            return false
        }
        val old = known
        if (old?.address != codeAddress || old.length != codeLength) {
            val view = AzaharGameMemory.read(codeAddress, codeLength)
            known = if (view != null) KnownCode(codeAddress, codeLength, find(view)) else null
        }
        val hooks = known?.hooks ?: return false
        if (data.size > dataSize) return false
        if (!install(hooks)) return false
        val at = hooks.block.address + dataOffset
        val now = AzaharGameMemory.read(at, data.size) ?: return false
        return now.contentEquals(data) || AzaharGameMemory.write(at, data)
    }

    private fun install(hooks: Arm32Hooks): Boolean {
        if (hooks.sites.isEmpty() || hooks.block.bytes.size < dataOffset + dataSize) return false
        val currentSites = hooks.sites.map { AzaharGameMemory.read(it.address, it.game.size) ?: return false }
        val validSites = hooks.sites.indices.all { i ->
            val site = hooks.sites[i]
            val now = currentSites[i]
            now.contentEquals(site.game) || now.contentEquals(site.ours) ||
                jumpsInto(site.address, now, hooks.block)
        }
        if (!validSites) return false

        val state = look(hooks.block.address, hooks.block.bytes.size) ?: return false
        if (state == State.TAKEN) return false
        val codeStart = hooks.block.address + dataOffset + dataSize
        val expectedCode = hooks.block.bytes.copyOfRange(dataOffset + dataSize, hooks.block.bytes.size)
        val currentCode = if (state == State.OURS) {
            AzaharGameMemory.read(codeStart, expectedCode.size) ?: return false
        } else byteArrayOf()
        val codeReady = state == State.OURS && currentCode.contentEquals(expectedCode)
        if (codeReady && hooks.sites.indices.all { currentSites[it].contentEquals(hooks.sites[it].ours) }) return true

        if (!codeReady && !AzaharGameMemory.writeCode(hooks.block.address, hooks.block.bytes)) return false
        for (site in hooks.sites) {
            val current = AzaharGameMemory.read(site.address, site.game.size) ?: return false
            if (!current.contentEquals(site.ours) &&
                !AzaharGameMemory.writeCode(site.address, site.ours)
            ) return false
        }
        return true
    }

    private fun jumpsInto(at: Long, bytes: ByteArray, block: Arm32HookBlock): Boolean {
        if (bytes.size != 4) return false
        val word = readU32(bytes, 0)
        if (((word ushr 25) and 7L) != 5L) return false
        val signedOffset = (word shl 8).toInt() shr 6
        val target = at + 8L + signedOffset.toLong()
        return target >= block.address && target < block.address + block.bytes.size
    }

    private fun readU32(bytes: ByteArray, offset: Int): Long =
        (bytes[offset].toLong() and 0xff) or
            ((bytes[offset + 1].toLong() and 0xff) shl 8) or
            ((bytes[offset + 2].toLong() and 0xff) shl 16) or
            ((bytes[offset + 3].toLong() and 0xff) shl 24)
}
