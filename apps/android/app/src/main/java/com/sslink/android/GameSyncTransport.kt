package com.sslink.android

import android.os.SystemClock
import org.json.JSONObject

/**
 * Versioned, bounded transport for game-state packets over the existing room WebSocket.
 *
 * Memory addresses sent here must be offsets in the exposed Libretro system-RAM region.
 * This class deliberately does not guess Pokémon X/Y offsets or mutate game memory.
 */
class GameSyncTransport(
    private val room: RoomConnection,
    private val onRemoteState: (playerId: String, state: JSONObject) -> Unit,
    private val onProtocolError: (String) -> Unit = {}
) {
    companion object {
        const val CHANNEL = "game-state-v1"
        private const val PROTOCOL_VERSION = 1
        private const val MAX_PACKET_CHARS = 16 * 1024
    }

    private var sequence = 0L
    private val lastSequenceByPlayer = mutableMapOf<String, Long>()

    init {
        room.onRoomMessage = { from, channel, payload ->
            if (channel == CHANNEL) receive(from, payload)
        }
    }

    /** Broadcast a compact state snapshot to every other player in the room. */
    fun broadcast(state: JSONObject): Boolean {
        if (state.toString().length > MAX_PACKET_CHARS) {
            onProtocolError("Multiplayer state packet exceeds the size limit.")
            return false
        }

        sequence += 1
        val packet = JSONObject().apply {
            put("v", PROTOCOL_VERSION)
            put("seq", sequence)
            put("sentAt", SystemClock.elapsedRealtime())
            put("state", state)
        }
        return room.send("*", CHANNEL, packet)
    }

    private fun receive(playerId: String, packet: JSONObject) {
        if (packet.optInt("v", -1) != PROTOCOL_VERSION) {
            onProtocolError("Incompatible multiplayer protocol version.")
            return
        }

        val incomingSequence = packet.optLong("seq", -1L)
        if (incomingSequence <= 0L) return

        val previous = lastSequenceByPlayer[playerId] ?: 0L
        if (incomingSequence <= previous) return

        val state = packet.optJSONObject("state") ?: return
        if (state.toString().length > MAX_PACKET_CHARS) return

        lastSequenceByPlayer[playerId] = incomingSequence
        onRemoteState(playerId, state)
    }

    fun reset() {
        sequence = 0L
        lastSequenceByPlayer.clear()
    }
}
