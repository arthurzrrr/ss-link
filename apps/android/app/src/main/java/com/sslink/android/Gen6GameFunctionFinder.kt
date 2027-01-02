package com.sslink.android

/** Exact ARM fingerprints ported from pokemon-gen6/overworld/commands.ts and 3ds/own-memory.ts. */
internal data class Gen6GameFunctions(
    val create: Long,
    val remove: Long,
    val place: Long,
    val turn: Long,
    val tread: Long,
    val shade: Long,
    val shadow: Long,
    val animate: Long,
    val controlMemory: Long
)

internal object Gen6GameFunctionFinder {
    private val patterns = linkedMapOf(
        "create" to "e92d41f0 e1a04000 e2847b06",
        "remove" to "e92d40f0 e1a04000 e3a01001 e59008ac",
        "place" to "e92d4010 e1a04000 ec910a08 e28000e8",
        "turn" to "e92d4070 e1a04000 e1a05001 e2841028",
        "tread" to "e92d40f0 e1a04000 e3e00000 ed2d8b02 e24dd084",
        "shade" to "e52d4004 e59018ac e2802b02",
        "shadow" to "e92d4010 e1a04000 e59f3080 e59418ac",
        "animate" to "e92d4070 e3520008 e1a04000",
        "controlMemory" to "e92d0011 e59d0008 e59d400c ef000001 e59d2000 e5821000 e28dd004 e49d4004 e12fff1e"
    )

    fun find(programBytes: ByteArray, baseAddress: Long = PROGRAM_START): Gen6GameFunctions? {
        if (baseAddress != PROGRAM_START || programBytes.isEmpty() || programBytes.size % 4 != 0) return null
        val found = patterns.mapValues { (_, pattern) ->
            Arm32Fingerprint.find(
                programBytes,
                baseAddress,
                Arm32Fingerprint.parse(pattern)
            )
        }
        if (found.values.any { it == null }) return null
        val addresses = found.values.filterNotNull()
        if (addresses.distinct().size != addresses.size) return null
        return Gen6GameFunctions(
            create = found.getValue("create")!!,
            remove = found.getValue("remove")!!,
            place = found.getValue("place")!!,
            turn = found.getValue("turn")!!,
            tread = found.getValue("tread")!!,
            shade = found.getValue("shade")!!,
            shadow = found.getValue("shadow")!!,
            animate = found.getValue("animate")!!,
            controlMemory = found.getValue("controlMemory")!!
        )
    }

    const val PROGRAM_START = 0x00100000L
}
