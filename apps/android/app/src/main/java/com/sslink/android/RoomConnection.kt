
package com.sslink.android

import android.os.Handler
import android.os.Looper
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import android.os.Build

data class RoomPlayer(
    val id: String,
    val name: String,
    val isHost: Boolean,
    val isSelf: Boolean
)

class RoomConnection(
    private val onStatus: (String) -> Unit
) {
    companion object {
        private const val SERVER_URL = "ws://192.168.1.67:8787"
        private const val APP_VERSION = "0.2.0"

        private val client = OkHttpClient()
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var webSocket: WebSocket? = null

    var onPlayers: ((List<RoomPlayer>) -> Unit)? = null
    /** Messages received by in-game and room features. */
    var onRoomMessage: ((from: String, channel: String, payload: JSONObject) -> Unit)? = null
    /** Notifies active game features when a remote player leaves the room. */
    var onPeerLeft: ((playerId: String) -> Unit)? = null

    private var welcomed = false

    private var myId: String? = null
    private val myName = Build.MODEL.ifBlank { "Android" }
    private var hostId: String? = null
    private val players = mutableListOf<RoomPlayer>()

    private fun updateStatus(message: String) {
        mainHandler.post {
            onStatus(message)
        }
    }

    private fun updatePlayers() {
        mainHandler.post {
            onPlayers?.invoke(players.toList())
        }
    }

    private fun readPlayer(
        json: JSONObject,
        host: Boolean = false,
        self: Boolean = false
    ): RoomPlayer {
        return RoomPlayer(
            id = json.optString("id"),
            name = json.optString("name", "Android"),
            isHost = host,
            isSelf = self
        )
    }

    fun connect(code: String) {
        disconnect()

        val normalizedCode = code.trim().uppercase()

        if (normalizedCode.length != 6) {
            updateStatus("Código da sala inválido.")
            return
        }


        updateStatus("Conectando à sala...")

        val request = Request.Builder()
            .url("$SERVER_URL/rooms/$normalizedCode?v=1")
            .build()

        webSocket = client.newWebSocket(
            request,
            object : WebSocketListener() {

                override fun onOpen(
                    webSocket: WebSocket,
                    response: Response
                ) {
                    val joinMessage = JSONObject().apply {
                        put("t", "join")
                        put("name", myName)
                        put("appVersion", APP_VERSION)
                    }

                    webSocket.send(joinMessage.toString())
                    updateStatus("Entrando na sala...")
                }

                override fun onMessage(
                    webSocket: WebSocket,
                    text: String
                ) {
                    try {
                        val message = JSONObject(text)

                        when (message.optString("t")) {

                            "welcome" -> {
                                myId = message.optString("you")
                                welcomed = true

                                val peers = message.optJSONArray("peers")

                                players.clear()

                                if (peers != null) {
                                    for (i in 0 until peers.length()) {
                                        val peer = peers.getJSONObject(i)
                                        players.add(readPlayer(peer))
                                    }
                                }

                                // O primeiro jogador da sala é o host.
                                hostId = players.firstOrNull()?.id ?: myId

                                players.add(
                                    RoomPlayer(
                                        id = myId ?: "",
                                        name = myName,
                                        isHost = myId == hostId,
                                        isSelf = true
                                    )
                                )

                                players.replaceAll { player ->
                                    player.copy(
                                        isHost = player.id == hostId
                                    )
                                }

                                updatePlayers()
                                updateStatus("Conectado à sala!")
                            }

                            "refused" -> {
                                val reason = message.optString("reason")
                                updateStatus("Entrada recusada: $reason")
                            }

                            "peer-joined" -> {
                                val peer = message.getJSONObject("peer")
                                val newPlayer = readPlayer(
                                    peer,
                                    host = peer.optString("id") == hostId
                                )

                                players.removeAll {
                                    it.id == newPlayer.id
                                }

                                players.add(newPlayer)
                                updatePlayers()

                                updateStatus("Um jogador entrou na sala!")
                            }

                            "peer-updated" -> {
                                val peer = message.getJSONObject("peer")
                                val updated = readPlayer(
                                    peer,
                                    host = peer.optString("id") == hostId,
                                    self = peer.optString("id") == myId
                                )

                                val index = players.indexOfFirst {
                                    it.id == updated.id
                                }

                                if (index >= 0) {
                                    players[index] = updated
                                    updatePlayers()
                                }
                            }

                            "peer-left" -> {
                                val id = message.optString("id")

                                players.removeAll {
                                    it.id == id
                                }

                                updatePlayers()
                                mainHandler.post { onPeerLeft?.invoke(id) }
                                updateStatus("A player left the room.")
                            }

                            "msg" -> {
                                val from = message.optString("from")
                                val channel = message.optString("ch")
                                val payload = message.optJSONObject("msg")
                                if (from.isNotBlank() && channel.isNotBlank() && payload != null) {
                                    mainHandler.post {
                                        onRoomMessage?.invoke(from, channel, payload)
                                    }
                                }
                            }

                            "pong" -> {
                                // Resposta de manutenção da conexão.
                            }
                        }

                    } catch (_: Exception) {
                        updateStatus("Mensagem recebida inválida.")
                    }
                }

                override fun onFailure(
                    webSocket: WebSocket,
                    t: Throwable,
                    response: Response?
                ) {
                    updateStatus(
                        "Erro de conexão: ${t.message ?: "desconhecido"}"
                    )
                }

                override fun onClosed(
                    webSocket: WebSocket,
                    code: Int,
                    reason: String
                ) {
                    welcomed = false
                    updateStatus("Conexão encerrada.")
                    players.clear()
                    updatePlayers()
                }
            }
        )
    }

    /** Envia um pacote JSON para um jogador (`to = id`) ou para todos (`to = "*"). */
    fun send(to: String, channel: String, payload: JSONObject): Boolean {
        if (!welcomed || to.isBlank() || channel.isBlank()) return false
        val packet = JSONObject().apply {
            put("t", "send")
            put("to", to)
            put("ch", channel)
            put("msg", payload)
        }
        return webSocket?.send(packet.toString()) == true
    }

    fun disconnect() {
        webSocket?.close(1000, "Saindo da sala")
        webSocket = null
        welcomed = false

        myId = null
        hostId = null
        players.clear()
        updatePlayers()
    }
}

/** Shares the active room socket between the lobby and the emulator activity. */
internal object RoomSession {
    @Volatile var current: RoomConnection? = null
}
