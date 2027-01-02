package com.sslink.android

import java.security.SecureRandom

internal data class Arm32CallPlace(
    val site: Long,
    val target: Long,
    val block: Long
)

/**
 * Queues a guest ARM function call and lets the game's own main-loop call site execute it.
 * Arguments 0..3 use r0..r3; remaining arguments are placed on the guest stack.
 */
internal class Arm32GameCaller(
    private val place: Arm32CallPlace
) {
    private val hookManager = Arm32CodeHooks(DATA_MARK, DATA_AT, DATA_SIZE)
    private val hooks: Arm32Hooks
    private var asked = 0L
    private var next = (SecureRandom().nextInt() and 0x7fffffff).toLong().coerceAtLeast(1L)

    init {
        require(place.site in 0..0xffffffffL && place.target in 0..0xffffffffL)
        require(place.block in 0..0xffffffffL && place.block % 4L == 0L)
        val symbols = linkedMapOf<String, Long>()
        BOX.forEach { (name, word) -> symbols[name] = word.toLong() * WORD }
        for (i in 0 until MAX_ARGS) symbols["arg$i"] = (BOX_ARGS + i).toLong() * WORD
        symbols["box"] = place.block + DATA_AT
        symbols["next"] = place.target
        val assembled = Arm32Assembler.assemble(CODE, place.block + CODE_AT, symbols)
        require(CODE_AT + assembled.bytes.size <= BLOCK_SIZE) { "ARM call trampoline exceeds its reserved block" }
        val block = ByteArray(CODE_AT + assembled.bytes.size)
        putU32(block, 0, DATA_MARK)
        assembled.bytes.copyInto(block, CODE_AT)
        val original = Arm32Assembler.callTo(place.site, place.target)
        val replacement = Arm32Assembler.callTo(place.site, place.block + CODE_AT)
        hooks = Arm32Hooks(
            Arm32HookBlock(place.block, block),
            listOf(Arm32HookSite(place.site, original, replacement))
        )
    }

    val scratch: Long get() = place.block + DATA_AT + SCRATCH * WORD
    val requiredBlockSize: Int get() = hooks.block.bytes.size

    /** Returns false when another guest call is pending or the target site/block is unsafe. */
    fun start(function: Long, args: List<Long>, onlyIf: Pair<Long, Long>? = null): Boolean {
        require(args.size <= MAX_ARGS) { "At most $MAX_ARGS guest arguments are supported" }
        require(function in 0..0xffffffffL)
        if (onlyIf != null) require(onlyIf.first in 0..0xffffffffL && onlyIf.second in 0..0xffffffffL)
        val state = hookManager.look(place.block, hooks.block.bytes.size) ?: return false
        if (state == Arm32CodeHooks.State.TAKEN) return false
        val askedBefore = if (state == Arm32CodeHooks.State.OURS) field(ASKED) ?: return false else 0L
        val doneBefore = if (state == Arm32CodeHooks.State.OURS) field(DONE) ?: return false else 0L
        if (askedBefore != doneBefore) return false

        if (next == askedBefore) next = (next + 1L) and 0x7fffffffL
        if (next == 0L) next = 1L
        val box = ByteArray(DATA_SIZE)
        putU32(box, ASKED * WORD, next)
        putU32(box, DONE * WORD, doneBefore)
        putU32(box, FUNC * WORD, function)
        args.forEachIndexed { i, value ->
            require(value in 0..0xffffffffL)
            putU32(box, (BOX_ARGS + i) * WORD, value)
        }
        if (onlyIf != null) {
            putU32(box, IF_ADDRESS * WORD, onlyIf.first)
            putU32(box, IF_VALUE * WORD, onlyIf.second)
        }
        if (!hookManager.keep(place.site, WORD, { hooks }, box)) return false
        asked = next
        next = (next + 1L) and 0x7fffffffL
        if (next == 0L) next = 1L
        return true
    }

    fun running(): Boolean = mine() && field(DONE) != asked

    /** Null means no completed call is currently attributable to this caller. */
    fun result(): Long? = if (mine() && field(DONE) == asked) field(RESULT) else null

    private fun mine(): Boolean = asked != 0L &&
        hookManager.look(place.block, hooks.block.bytes.size) == Arm32CodeHooks.State.OURS &&
        field(ASKED) == asked

    private fun field(index: Int): Long? {
        val bytes = AzaharGameMemory.read(place.block + DATA_AT + index * WORD, WORD) ?: return null
        return readU32(bytes, 0)
    }

    companion object {
        private const val WORD = 4
        private const val MAX_ARGS = 8
        private const val BOX_ARGS = 3
        private const val ASKED = 0
        private const val DONE = 1
        private const val FUNC = 2
        private const val IF_ADDRESS = 11
        private const val IF_VALUE = 12
        private const val RESULT = 13
        private const val SCRATCH = 14
        private const val DATA_MARK = 0x4c435353L // "SSCL"
        private const val DATA_AT = WORD
        private const val DATA_SIZE = 15 * WORD
        private const val CODE_AT = DATA_AT + DATA_SIZE
        private const val BLOCK_SIZE = 0x1000
        private val BOX = mapOf(
            "asked" to ASKED, "done" to DONE, "func" to FUNC,
            "ifAddress" to IF_ADDRESS, "ifValue" to IF_VALUE,
            "result" to RESULT, "scratch" to SCRATCH
        )

        private val CODE = """
            push {r0-r5, r12, lr}
            ldr r4, =box
            ldr r5, [r4, #asked]
            ldr r0, [r4, #done]
            cmp r0, r5
            beq out
            ldr r0, [r4, #ifAddress]
            cmp r0, #0
            ldrne r0, [r0]
            ldrne r1, [r4, #ifValue]
            cmpne r0, r1
            movne r0, #0
            bne finish
            sub sp, sp, #16
            ldr r0, [r4, #arg4]
            str r0, [sp]
            ldr r0, [r4, #arg5]
            str r0, [sp, #4]
            ldr r0, [r4, #arg6]
            str r0, [sp, #8]
            ldr r0, [r4, #arg7]
            str r0, [sp, #12]
            ldr r0, [r4, #arg0]
            ldr r1, [r4, #arg1]
            ldr r2, [r4, #arg2]
            ldr r3, [r4, #arg3]
            ldr r12, [r4, #func]
            blx r12
            add sp, sp, #16
            finish:
            str r0, [r4, #result]
            str r5, [r4, #done]
            out:
            pop {r0-r5, r12, lr}
            b next
        """.trimIndent()

        private fun putU32(bytes: ByteArray, offset: Int, value: Long) {
            for (i in 0..3) bytes[offset + i] = (value ushr (i * 8)).toByte()
        }

        private fun readU32(bytes: ByteArray, offset: Int): Long =
            (bytes[offset].toLong() and 0xff) or
                ((bytes[offset + 1].toLong() and 0xff) shl 8) or
                ((bytes[offset + 2].toLong() and 0xff) shl 16) or
                ((bytes[offset + 3].toLong() and 0xff) shl 24)
    }
}
