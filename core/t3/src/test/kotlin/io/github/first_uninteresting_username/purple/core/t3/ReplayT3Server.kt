package io.github.first_uninteresting_username.purple.core.t3

import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/**
 * Fake `/ws` server replaying a recording (`thread_round_trip.jsonl`, from tools/verify/t3_b_thread.py).
 * Recorded requests are matched to the client's by method in order; the server's frames are sent
 * in recorded order, each only once its request exists, and after a Chunk nothing more is sent
 * until the client acks it (the real server's flow control).
 */
class ReplayT3Server(recording: String) : WebSocketListener() {
    private data class Frame(val out: Boolean, val msg: JsonObject)

    private val frames = recording.lines().filter { it.isNotBlank() }.map {
        val o = Json.parseToJsonElement(it).jsonObject
        Frame(o["dir"]!!.jsonPrimitive.content == "out", o["msg"]!!.jsonObject)
    }
    private val recordedRequests = frames.filter { it.out && it.msg.str("_tag") == "Request" }.map { it.msg.str("id")!! to it.msg.str("tag")!! }.toMutableList()
    private val serverFrames = frames.filter { !it.out }.map { it.msg }
    private val idMap = mutableMapOf<String, String>()
    private var cursor = 0
    private var awaitingAck: String? = null
    private var socket: WebSocket? = null

    /** Everything the client sent, parsed. */
    val received = CopyOnWriteArrayList<JsonObject>()

    override fun onOpen(webSocket: WebSocket, response: Response) {
        socket = webSocket
    }

    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
        webSocket.close(1000, null)
    }

    @Synchronized
    override fun onMessage(webSocket: WebSocket, text: String) {
        val m = Json.parseToJsonElement(text).jsonObject
        received += m
        when (m.str("_tag")) {
            "Request" -> {
                val i = recordedRequests.indexOfFirst { it.second == m.str("tag") }
                if (i >= 0) idMap[recordedRequests.removeAt(i).first] = m.str("id")!!
            }
            "Ack" -> if (m.str("requestId") == awaitingAck) awaitingAck = null
        }
        pump(webSocket)
    }

    private fun pump(ws: WebSocket) {
        while (cursor < serverFrames.size && awaitingAck == null) {
            val m = serverFrames[cursor]
            val recorded = m.str("requestId") ?: break
            val clientId = idMap[recorded] ?: break
            ws.send(JsonObject(m + ("requestId" to JsonPrimitive(clientId))).toString())
            cursor++
            if (m.str("_tag") == "Chunk") awaitingAck = clientId
        }
    }

    val done: Boolean @Synchronized get() = cursor == serverFrames.size

    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.content
}
