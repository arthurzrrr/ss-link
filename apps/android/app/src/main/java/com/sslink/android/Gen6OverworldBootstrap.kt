package com.sslink.android

/**
 * Validates a supported European Pokémon X/Y executable before installing the
 * original game's main-loop call hook. No game memory is patched by prepare().
 */
internal data class Gen6OverworldRuntime(
    val functions: Gen6GameFunctions,
    val callPlace: Arm32CallPlace,
    val caller: Arm32GameCaller,
    val ownMemory: Arm32OwnMemory
) {
    /** Call once per emulated frame until the guest-owned page is available. */
    fun afterFrame(): Boolean = ownMemory.ready()
}

internal object Gen6OverworldBootstrap {
    private const val PROGRAM_START = 0x00100000L
    private const val LOOP_SITE = 0x00106730L
    private const val LOOP_TARGET = 0x0015F860L
    private const val MAX_PROGRAM_SCAN = 16 * 1024 * 1024

    /** Returns null unless the ROM and live executable match the known EU X/Y layout. */
    fun prepare(tails: ThreeDsProgramLayout.Tails): Gen6OverworldRuntime? {
        if (!supports(tails.gameCode)) return null
        val block = tails.code.start
        if (block <= PROGRAM_START || block > 0xffffffffL) return null
        val scanLength = block - PROGRAM_START
        if (scanLength <= 0L || scanLength > MAX_PROGRAM_SCAN || scanLength % 4L != 0L) return null
        if (tails.code.size <= 0L || tails.code.size > 0xffffffffL - block) return null

        val executable = AzaharGameMemory.read(PROGRAM_START, scanLength.toInt()) ?: return null
        val functions = Gen6GameFunctionFinder.find(executable, PROGRAM_START) ?: return null
        val functionAddresses = listOf(
            functions.create, functions.remove, functions.place, functions.turn,
            functions.tread, functions.shade, functions.shadow, functions.animate,
            functions.controlMemory
        )
        if (functionAddresses.any { it < PROGRAM_START || it >= block || it % 4L != 0L }) return null

        val originalLoopCall = runCatching {
            Arm32Assembler.callTo(LOOP_SITE, LOOP_TARGET)
        }.getOrNull() ?: return null
        val liveLoopCall = AzaharGameMemory.read(LOOP_SITE, 4) ?: return null
        if (!liveLoopCall.contentEquals(originalLoopCall)) return null

        val place = Arm32CallPlace(LOOP_SITE, LOOP_TARGET, block)
        val caller = runCatching { Arm32GameCaller(place) }.getOrNull() ?: return null
        if (caller.requiredBlockSize > tails.code.size) return null
        if (AzaharGameMemory.read(block, caller.requiredBlockSize) == null) return null
        val ownMemory = runCatching {
            Arm32OwnMemory(place, functions.controlMemory)
        }.getOrNull() ?: return null

        return Gen6OverworldRuntime(functions, place, caller, ownMemory)
    }

    internal fun supports(gameCode: String): Boolean =
        gameCode == "EKJA" || gameCode == "EK2A"
}
