package com.sslink.android

/**
 * Small ARM-state assembler for the instruction subset used by the Gen-6 game hooks.
 * All emitted words are little-endian. Unsupported instructions fail closed.
 */
internal object Arm32Assembler {
    data class Result(val bytes: ByteArray, val labels: Map<String, Long>)

    private data class Pool(val address: Long, val constants: List<String>)
    private val registers = mapOf("sp" to 13, "lr" to 14, "pc" to 15)
    private val conditions = listOf("eq", "ne", "hs", "lo", "mi", "pl", "vs", "vc", "hi", "ls", "ge", "lt", "gt", "le")
    private val dataOps = mapOf(
        "and" to 0, "eor" to 1, "sub" to 2, "rsb" to 3, "add" to 4,
        "orr" to 12, "bic" to 14, "mov" to 13, "mvn" to 15,
        "tst" to 8, "cmp" to 10, "cmn" to 11
    )
    private val shifts = listOf("lsl", "lsr", "asr")
    private const val ALWAYS = 14
    private const val NOP = 0xe320f000L

    fun callTo(at: Long, to: Long): ByteArray = branch(0xeb000000L, at, to)
    fun jumpTo(at: Long, to: Long): ByteArray = branch(0xea000000L, at, to)

    private fun branch(opcode: Long, at: Long, to: Long): ByteArray {
        require(at % 4L == 0L && to % 4L == 0L)
        val delta = to - (at + 8L)
        require(delta % 4L == 0L)
        val words = delta / 4L
        require(words >= -0x800000L && words < 0x800000L)
        return word(opcode or (words and 0xffffffL))
    }

    fun assemble(source: String, origin: Long, symbols: Map<String, Long> = emptyMap()): Result {
        require(origin >= 0L && origin <= 0xffffffffL && origin % 4L == 0L)
        val lines = source.lineSequence().map { it.substringBefore(';').trim() }.filter { it.isNotEmpty() }.toMutableList()
        if (lines.lastOrNull() != ".pool") lines.add(".pool")
        val labels = linkedMapOf<String, Long>()
        val pools = mutableListOf<Pool>()
        var address = origin
        var constants = mutableListOf<String>()
        for (line in lines) {
            val label = Regex("^([A-Za-z_][A-Za-z0-9_]*):$").matchEntire(line)?.groupValues?.get(1)
            val literal = Regex("^ldr\\w*\\s+.*?,\\s*=(-?\\w+)$").find(line)?.groupValues?.get(1)
            if (line == ".pool") {
                pools.add(Pool(address, constants.toList()))
                address += constants.size * 4L
                constants = mutableListOf()
            } else if (label != null) {
                require(!labels.containsKey(label)) { "Duplicate label: $label" }
                labels[label] = address
            } else {
                address += 4L
            }
            if (literal != null && literal !in constants) constants.add(literal)
        }

        fun resolve(token: String): Long? = symbols[token] ?: labels[token] ?: token.toLongOrNull()
            ?: if (token.startsWith("0x", true)) token.substring(2).toLongOrNull(16) else null
        fun reg(token: String): Int {
            val value = registers[token] ?: if (token.matches(Regex("r\\d+"))) token.drop(1).toIntOrNull() else null
            require(value != null && value in 0..15) { "Invalid register: $token" }
            return value
        }
        fun imm(token: String, min: Long = 0L, max: Long = 0xffffffffL): Long {
            require(token.startsWith("#")) { "Expected immediate: $token" }
            val value = resolve(token.drop(1)) ?: error("Invalid value: $token")
            require(value in min..max) { "Immediate out of range: $token" }
            return value
        }
        fun cond(suffix: String): Int = if (suffix.isEmpty()) ALWAYS else conditions.indexOf(suffix).also { require(it >= 0) }
        fun splitArgs(text: String): List<String> {
            if (text.isBlank()) return emptyList()
            val out = mutableListOf<String>()
            var depth = 0
            var start = 0
            text.forEachIndexed { i, c ->
                if (c == '[' || c == '{') depth++
                if (c == ']' || c == '}') depth--
                if (c == ',' && depth == 0) { out.add(text.substring(start, i).trim()); start = i + 1 }
            }
            out.add(text.substring(start).trim())
            return out
        }
        fun shifted(token: String, shift: String? = null): Long {
            if (shift == null) return reg(token).toLong()
            val m = Regex("^(lsl|lsr|asr)\\s+#(\\w+)$").matchEntire(shift) ?: error("Invalid shift: $shift")
            val type = shifts.indexOf(m.groupValues[1])
            val amount = imm("#${m.groupValues[2]}", 1, 31)
            return (amount shl 7) or (type.toLong() shl 5) or reg(token).toLong()
        }
        fun operand(token: String, shift: String? = null): Long {
            if (!token.startsWith("#")) return shifted(token, shift)
            val value = imm(token)
            if (shift != null) error("Immediate shift is unsupported")
            for (turn in 0..15) {
                val rotated = if (turn == 0) value else ((value shl (turn * 2)) or (value ushr (32 - turn * 2))) and 0xffffffffL
                if (rotated < 0x100L) return 0x02000000L or (turn.toLong() shl 8) or rotated
            }
            error("Immediate cannot be encoded: $token")
        }
        fun encode(line: String, pc: Long): Long {
            val m = Regex("^(\\w+)\\s*(.*)$").matchEntire(line) ?: error("Invalid instruction: $line")
            val op = m.groupValues[1]
            val args = splitArgs(m.groupValues[2])
            fun count(vararg n: Int) { require(args.size in n.toList()) { "Wrong operand count: $line" } }
            fun wordFor(condition: String, bits: Long) = ((cond(condition).toLong() shl 28) or bits) and 0xffffffffL

            if (op == "nop") { count(0); return NOP }
            val calc = Regex("^(" + dataOps.keys.joinToString("|") + ")(s?)(" + conditions.joinToString("|") + ")?$").matchEntire(op)
            if (calc != null) {
                val name = calc.groupValues[1]
                val kind = when (name) { "mov", "mvn" -> "d"; "tst", "cmp", "cmn" -> "n"; else -> "" }
                require(!(kind == "n" && calc.groupValues[2].isNotEmpty()))
                count(if (kind.isNotEmpty()) 2, 3 else 3, 4)
                val first = reg(args[0])
                val regs = when (kind) {
                    "d" -> first.toLong() shl 12
                    "n" -> first.toLong() shl 16
                    else -> (reg(args[1]).toLong() shl 16) or (first.toLong() shl 12)
                }
                val operandIndex = if (kind.isNotEmpty()) 1 else 2
                val shift = if (args.size > operandIndex + 1) args[operandIndex + 1] else null
                val flags = if (kind == "n" || calc.groupValues[2].isNotEmpty()) 1L shl 20 else 0L
                return wordFor(calc.groupValues[3], (dataOps.getValue(name).toLong() shl 21) or flags or regs or operand(args[operandIndex], shift))
            }
            val shift = Regex("^(lsl|lsr|asr)(s?)(" + conditions.joinToString("|") + ")?$").matchEntire(op)
            if (shift != null) {
                count(3)
                return wordFor(shift.groupValues[3], (13L shl 21) or (if (shift.groupValues[2].isNotEmpty()) 1L shl 20 else 0L) or
                    (reg(args[0]).toLong() shl 12) or shifted(args[1], "${shift.groupValues[1]} ${args[2]}"))
            }
            val mul = Regex("^mul(s?)(" + conditions.joinToString("|") + ")?$").matchEntire(op)
            if (mul != null) {
                count(3)
                return wordFor(mul.groupValues[2], (if (mul.groupValues[1].isNotEmpty()) 1L shl 20 else 0L) or
                    (reg(args[0]).toLong() shl 16) or (reg(args[2]).toLong() shl 8) or 0x90L or reg(args[1]).toLong())
            }
            val access = Regex("^(ldr|str)(b|h)?(" + conditions.joinToString("|") + ")?$").matchEntire(op)
            if (access != null) {
                count(2)
                val load = access.groupValues[1] == "ldr"
                val size = access.groupValues[2]
                val target = (if (load) 1L shl 20 else 0L) or (reg(args[0]).toLong() shl 12)
                if (args[1].startsWith("=")) {
                    require(load && size.isEmpty())
                    val pool = pools.firstOrNull { it.address > pc } ?: error("Missing literal pool")
                    val index = pool.constants.indexOf(args[1].drop(1))
                    require(index >= 0)
                    val offset = pool.address + index * 4L - (pc + 8L)
                    require(kotlin.math.abs(offset) < 0x1000L)
                    return wordFor(access.groupValues[3], 0x050f0000L or target or (if (offset >= 0) 1L shl 23 else 0L) or kotlin.math.abs(offset))
                }
                val inside = Regex("^\\[(.*)]$").matchEntire(args[1])?.groupValues?.get(1) ?: error("Invalid memory operand")
                val mem = splitArgs(inside)
                require(mem.size in 1..3)
                val base = reg(mem[0])
                val index = mem.getOrElse(1) { "#0" }
                val by = mem.getOrNull(2)
                val bits = (1L shl 24) or target or (base.toLong() shl 16)
                if (!index.startsWith("#")) {
                    if (size == "h") { require(by == null); return wordFor(access.groupValues[3], bits or (1L shl 23) or 0xb0L or reg(index).toLong()) }
                    return wordFor(access.groupValues[3], bits or (1L shl 23) or 0x06000000L or (if (size.isNotEmpty()) 1L shl 22 else 0L) or shifted(index, by))
                }
                require(by == null)
                val negative = index.startsWith("#-")
                val offset = imm(if (negative) "#${index.drop(2)}" else index, 0, if (size == "h") 0xff else 0xfff)
                val up = if (negative) 0L else 1L shl 23
                if (size == "h") return wordFor(access.groupValues[3], bits or up or (1L shl 22) or ((offset and 0xf0L) shl 4) or 0xb0L or (offset and 0xfL))
                return wordFor(access.groupValues[3], bits or up or 0x04000000L or (if (size.isNotEmpty()) 1L shl 22 else 0L) or offset)
            }
            val list = Regex("^(push|pop)(" + conditions.joinToString("|") + ")?$").matchEntire(op)
            if (list != null) {
                require(args.size == 1)
                val inside = Regex("^\\{(.*)}$").matchEntire(args[0])?.groupValues?.get(1) ?: error("Invalid register list")
                var mask = 0L
                splitArgs(inside).forEach { item ->
                    val range = item.split("-")
                    require(range.size in 1..2)
                    val first = reg(range[0]); val last = reg(range.getOrElse(1) { range[0] })
                    require(last >= first)
                    for (r in first..last) mask = mask or (1L shl r)
                }
                require(mask != 0L)
                return wordFor(list.groupValues[2], (if (list.groupValues[1] == "push") 0x092d0000L else 0x08bd0000L) or mask)
            }
            val jump = Regex("^(bl|b)(" + conditions.joinToString("|") + ")?$").matchEntire(op)
            if (jump != null) {
                count(1)
                val to = resolve(args[0]) ?: error("Unknown branch target: ${args[0]}")
                val delta = to - (pc + 8L)
                require(delta % 4L == 0L && delta / 4L >= -0x800000L && delta / 4L < 0x800000L)
                return wordFor(jump.groupValues[2], (if (jump.groupValues[1] == "bl") 0x0b000000L else 0x0a000000L) or (delta / 4L and 0xffffffL))
            }
            val regJump = Regex("^(blx|bx)(" + conditions.joinToString("|") + ")?$").matchEntire(op) ?: error("Unsupported instruction: $line")
            count(1)
            return wordFor(regJump.groupValues[2], (if (regJump.groupValues[1] == "blx") 0x012fff30L else 0x012fff10L) or reg(args[0]).toLong())
        }

        val output = mutableListOf<Long>()
        var poolIndex = 0
        for (line in lines) {
            if (line == ".pool") {
                val pool = pools[poolIndex++]
                pool.constants.forEach { constant ->
                    val value = symbols[constant] ?: labels[constant] ?: when {
                        constant.startsWith("-") -> -(constant.drop(1).toLongOrNull() ?: error("Invalid literal"))
                        constant.startsWith("0x", true) -> constant.drop(2).toLong(16)
                        else -> constant.toLong()
                    }
                    require(value in -0x80000000L..0xffffffffL)
                    output.add(value and 0xffffffffL)
                }
            } else if (!line.endsWith(":")) output.add(encode(line, origin + output.size * 4L))
        }
        val bytes = ByteArray(output.size * 4)
        output.forEachIndexed { i, value -> for (b in 0..3) bytes[i * 4 + b] = (value ushr (b * 8)).toByte() }
        return Result(bytes, labels)
    }

    private fun word(value: Long): ByteArray = ByteArray(4) { i -> (value ushr (i * 8)).toByte() }
}
