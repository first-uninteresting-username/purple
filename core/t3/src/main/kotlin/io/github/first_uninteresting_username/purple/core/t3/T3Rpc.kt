package io.github.first_uninteresting_username.purple.core.t3

import io.github.first_uninteresting_username.purple.core.t3.T3Json.arr
import io.github.first_uninteresting_username.purple.core.t3.T3Json.str
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** A request that the server answered with a failure (`Exit` Failure: `Fail` or `Die`). */
class T3RpcException(message: String) : Exception(message)

/** Opens the `/ws` Effect RPC socket (docs/t3code.md "RPC socket"). */
class T3RpcClient(private val http: OkHttpClient) {
    suspend fun connect(c: T3Credentials): T3RpcConnection = suspendCancellableCoroutine { cont ->
        // OkHttp upgrades http(s) URLs to ws(s) itself.
        val request = Request.Builder()
            .url(c.origin.trimEnd('/') + "/ws?orchestrationProtocol=${T3HttpClient.PROTOCOL_VERSION}")
            .header("Authorization", "Bearer ${c.accessToken}")
            .build()
        val connection = T3RpcConnection()
        val ws = http.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (cont.isActive) cont.resume(connection)
            }

            override fun onMessage(webSocket: WebSocket, text: String) = connection.onFrame(text)

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                connection.onClosed(T3Exception(T3Failure.Network, "T3 Code closed the connection ($code $reason)"))
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) =
                connection.onClosed(T3Exception(T3Failure.Network, "T3 Code connection closed ($code)"))

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val e = response?.let {
                    val body = runCatching { it.body.string() }.getOrDefault("")
                    T3Exception(T3HttpClient.failureFor(it.code, body), "T3 Code refused the connection (HTTP ${it.code})")
                } ?: T3Exception(T3Failure.Network, "T3 Code connection failed: ${t.message}", t)
                if (cont.isActive) cont.resumeWithException(e)
                connection.onClosed(e)
            }
        })
        connection.socket = ws
        cont.invokeOnCancellation { ws.cancel() }
    }
}

/**
 * One open `/ws` socket: unary [call]s and [stream]s multiplexed by request id. Every stream chunk
 * is acked (the server's flow control) and pings are answered.
 */
class T3RpcConnection internal constructor() {
    internal lateinit var socket: WebSocket
    private val json = Json { ignoreUnknownKeys = true }
    private val ids = AtomicLong(0)
    private val pending = ConcurrentHashMap<String, Channel<JsonObject>>()
    private val closedSignal = CompletableDeferred<T3Exception>()

    /** Completes with the reason when the socket goes away; every open request fails with it. */
    val closed: kotlinx.coroutines.Deferred<T3Exception> get() = closedSignal

    suspend fun call(tag: String, payload: JsonObject): JsonElement {
        val (id, ch) = open(tag, payload)
        try {
            while (true) {
                val m = receive(ch)
                if (m.str("_tag") == "Exit") return exitValue(tag, m)
            }
        } finally {
            pending.remove(id)
        }
    }

    /** Stream items until the server ends the stream; cancelling the collector interrupts it. */
    fun stream(tag: String, payload: JsonObject): Flow<JsonObject> = flow {
        val (id, ch) = open(tag, payload)
        var done = false
        try {
            while (true) {
                val m = receive(ch)
                when (m.str("_tag")) {
                    "Chunk" -> {
                        send(buildJsonObject { put("_tag", "Ack"); put("requestId", id) })
                        m.arr("values").forEach { emit(it.jsonObject) }
                    }
                    "Exit" -> { exitValue(tag, m); done = true; return@flow }
                }
            }
        } finally {
            pending.remove(id)
            if (!done && !closedSignal.isCompleted) {
                send(buildJsonObject { put("_tag", "Interrupt"); put("requestId", id); put("interruptors", JsonArray(emptyList())) })
            }
        }
    }

    fun close() {
        socket.close(1000, null)
        onClosed(T3Exception(T3Failure.Network, "closed"))
    }

    private fun open(tag: String, payload: JsonObject): Pair<String, Channel<JsonObject>> {
        closedSignal.takeIf { it.isCompleted }?.let { throw it.getCompleted() }
        val id = ids.incrementAndGet().toString()
        val ch = Channel<JsonObject>(Channel.UNLIMITED)
        pending[id] = ch
        send(buildJsonObject {
            put("_tag", "Request"); put("id", id); put("tag", tag); put("payload", payload); put("headers", JsonArray(emptyList()))
        })
        return id to ch
    }

    private suspend fun receive(ch: Channel<JsonObject>): JsonObject =
        ch.receiveCatching().getOrNull() ?: throw (closedSignal.takeIf { it.isCompleted }?.getCompleted() ?: T3Exception(T3Failure.Network, "closed"))

    private fun exitValue(tag: String, m: JsonObject): JsonElement {
        val exit = m["exit"]!!.jsonObject
        if (exit.str("_tag") == "Success") return exit["value"] ?: JsonPrimitive(null as String?)
        val cause = exit.arr("cause").firstOrNull()?.jsonObject
        val detail = cause?.let { it["error"]?.toString() ?: it.str("defect") } ?: exit.toString()
        throw T3RpcException("$tag failed: ${detail.take(300)}")
    }

    private fun send(o: JsonObject) {
        socket.send(o.toString())
    }

    internal fun onFrame(text: String) {
        val m = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
        when (m.str("_tag")) {
            "Ping" -> send(buildJsonObject { put("_tag", "Pong") })
            "Defect" -> onClosed(T3Exception(T3Failure.Server, "T3 Code reported a defect: ${m["defect"].toString().take(200)}"))
            else -> (m["requestId"] as? JsonPrimitive)?.content?.let { pending[it]?.trySend(m) }
        }
    }

    internal fun onClosed(e: T3Exception) {
        if (closedSignal.complete(e)) pending.values.forEach { it.close() }
    }
}
