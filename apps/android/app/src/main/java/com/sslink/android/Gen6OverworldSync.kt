package com.sslink.android

import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.floor

/**
 * Reads the live Gen-6 field-player snapshot from the validated EU X/Y memory layout.
 * This is the transport/observation layer; it does not patch game code or create NPCs.
 */
internal class Gen6OverworldSync(
    private val room: RoomConnection,
    private val onStatus: (String) -> Unit = {}
) {
    private val remoteStates = ConcurrentHashMap<String, JSONObject>()
    private val transport = GameSyncTransport(
        room = room,
        onRemoteState = { playerId, state ->
            val map = state.optInt("mapId", -1)
            val x = state.optInt("x", -1)
            val y = state.optInt("y", -1)
            if (map >= 0 && x >= 0 && y >= 0) {
                remoteStates[playerId] = state
                onStatus("Receiving player positions (${remoteStates.size})")
            }
        },
        onProtocolError = { onStatus(it) }
    )
    private var framesSinceSend = 0
    private var lastReportedMap = -1
    private var waitingReported = false

    init {
        room.onPeerLeft = { playerId ->
            remoteStates.remove(playerId)
            onStatus("A remote player left (${remoteStates.size} remaining)")
        }
        onStatus("Waiting for the Pokémon X/Y overworld...")
    }

    /** Called after each emulated frame; broadcasts at a maximum of 20 Hz. */
    fun afterFrame() {
        framesSinceSend++
        if (framesSinceSend < 3) return
        framesSinceSend = 0
        val local = readLocalState()
        if (local == null) {
            if (!waitingReported && lastReportedMap < 0) {
                waitingReported = true
                onStatus("Waiting for a supported Pokémon X/Y overworld state...")
            }
            return
        }
        waitingReported = false
        val map = local.optInt("mapId", -1)
        if (map != lastReportedMap) {
            lastReportedMap = map
            onStatus("Sharing overworld state • Map $map")
        }
        transport.broadcast(local)
    }

    fun remoteSnapshot(): Map<String, JSONObject> = remoteStates.toMap()

    fun reset() {
        remoteStates.clear()
        transport.reset()
    }

    private fun readLocalState(): JSONObject? {
        val regions = AzaharGameMemory.regions()
        if (regions.isEmpty()) return null

        fun read(address: Long, length: Int): ByteArray? {
            if (address < 0 || length <= 0 || regions.none { it.contains(address, length) }) return null
            return NativeCore.nativeReadGameMemory(address, length).takeIf { it.size == length }
        }
        fun u32(address: Long): Long? {
            val b = read(address, 4) ?: return null
            return (b[0].toLong() and 0xff) or ((b[1].toLong() and 0xff) shl 8) or
                ((b[2].toLong() and 0xff) shl 16) or ((b[3].toLong() and 0xff) shl 24)
        }
        fun u16(address: Long): Int? {
            val b = read(address, 2) ?: return null
            return (b[0].toInt() and 0xff) or ((b[1].toInt() and 0xff) shl 8)
        }
        fun f32(address: Long): Float? {
            val b = read(address, 4) ?: return null
            val bits = (b[0].toInt() and 0xff) or ((b[1].toInt() and 0xff) shl 8) or
                ((b[2].toInt() and 0xff) shl 16) or ((b[3].toInt() and 0xff) shl 24)
            return Float.fromBits(bits).takeIf { it.isFinite() }
        }

        // EU Pokémon X/Y share these executable addresses and class signatures.
        val holder = u32(0x005E9E90L) ?: return null
        if (holder == 0L) return null
        val running = u32(holder + 0x1c) ?: return null
        if (running == 0L) return null
        val gameData = u32(running) ?: return null
        if (gameData == 0L || u32(gameData) != 0x0059AE00L) return null

        // Locate DllField in the currently loaded CRO linked list.
        val programHead = u32(0x005D0E88L) ?: return null
        if (programHead == 0L) return null
        var module = u32(programHead + 0x88) ?: return null
        var fieldData = 0L
        var iterations = 0
        while (module != 0L && iterations++ < 64) {
            val namePointer = u32(module + 0x84) ?: return null
            val nameBytes = if (namePointer == 0L) null else read(namePointer, 16)
            val name = nameBytes?.takeWhile { it.toInt() != 0 }?.toByteArray()?.toString(Charsets.US_ASCII)
            if (name == "DllField") {
                val table = u32(module + 0xc8) ?: return null
                fieldData = u32(table + 2 * 12) ?: return null
                break
            }
            module = u32(module + 0x88) ?: 0L
        }
        if (fieldData == 0L) return null

        val player = fieldData + 0x7e4
        val controller = u32(player + 0x14) ?: return null
        if (controller == 0L) return null
        val character = u32(controller + 0x0c) ?: return null
        if (character == 0L || u32(character) != 0x005996A8L) return null

        val mapId = u16(player + 0x18) ?: return null
        val px = f32(player + 0x38) ?: return null
        val height = f32(player + 0x3c) ?: return null
        val pz = f32(player + 0x40) ?: return null
        if (px < 18f || pz < 18f) return null
        val facingIndex = u16(player + 0x1c) ?: return null
        val form = read(controller + 0x24, 1)?.get(0)?.toInt()?.and(0xff) ?: return null
        val flags = u32(controller + 0x20) ?: return null
        val model = u16(character + 0x10) ?: return null
        val look = when (model) { 2 -> "boy"; 1 -> "girl"; else -> return null }
        val facing = when (facingIndex) {
            0, 4, 5 -> "up"
            1, 6, 7 -> "down"
            2 -> "left"
            3 -> "right"
            else -> "down"
        }
        val pace = when (form) {
            1 -> "bike"
            2 -> "skate"
            3 -> "surf"
            5, 6 -> "ride"
            else -> if ((flags and 0x20L) != 0L) "run" else "walk"
        }

        // Match the Actor wire shape used by packages/engines/pokemon-gen6.
        // Exact coordinates are measured in sixteenths of a map tile (tile size = 18).
        val sixteenth = 18f / 16f
        return JSONObject().apply {
            put("world", "kalos")
            put("mapId", mapId)
            put("x", floor(px / 18f).toInt())
            put("y", floor(pz / 18f).toInt())
            put("outdoors", false)
            put("facing", facing)
            put("look", look)
            put("pace", pace)
            put("exact", JSONObject().apply {
                put("x", floor(px / sixteenth).toInt())
                put("y", floor(pz / sixteenth).toInt())
                put("height", floor(height / sixteenth).toInt())
            })
        }
    }
}
