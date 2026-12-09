package io.github.first_uninteresting_username.purple.core.live.session

import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/**
 * Fake Live WebSocket endpoint on MockWebServer. Records client JSON messages; the test scripts
 * server messages with [send] or replays a recorded fixture (tools/verify/record_session.py).
 */
class FakeLiveServer : AutoCloseable {
    private val server = MockWebServer()
    val received = LinkedBlockingQueue<JsonObject>()
    @Volatile private var socket: WebSocket? = null
    private val opened = LinkedBlockingQueue<WebSocket>()
    var onClientMessage: (JsonObject, FakeLiveServer) -> Unit = { _, _ -> }

    fun start(): String {
        server.enqueue(
            MockResponse.Builder().webSocketUpgrade(object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) { socket = webSocket; opened.put(webSocket) }
                override fun onMessage(webSocket: WebSocket, text: String) {
                    val o = Json.parseToJsonElement(text).jsonObject
                    received.put(o)
                    onClientMessage(o, this@FakeLiveServer)
                }
                override fun onMessage(webSocket: WebSocket, bytes: okio.ByteString) = onMessage(webSocket, bytes.utf8())
            }).build(),
        )
        server.start()
        return server.url("/").toString()
    }

    fun upgradeRequest(): RecordedRequest = server.takeRequest(5, TimeUnit.SECONDS)!!

    fun nextClientMessage(): JsonObject = received.poll(5, TimeUnit.SECONDS) ?: error("no client message")

    fun send(json: String) { (socket ?: opened.poll(5, TimeUnit.SECONDS)!!).send(json) }

    fun closeWith(code: Int, reason: String) { (socket ?: opened.poll(5, TimeUnit.SECONDS)!!).close(code, reason) }

    /** Server lines of a recorded fixture between two "#client" markers, by block index. */
    fun fixtureBlocks(name: String): List<List<String>> {
        val lines = javaClass.getResource("/fixtures/$name")!!.readText().lines().filter { it.isNotBlank() }
        val blocks = mutableListOf<MutableList<String>>()
        for (l in lines) if (l.startsWith("{\"#client\"")) blocks += mutableListOf<String>() else blocks.last() += l
        return blocks
    }

    override fun close() {
        runCatching { socket?.close(1001, "test over") }
        server.close()
    }
}
