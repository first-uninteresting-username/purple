package io.github.first_uninteresting_username.purple.core.t3

import app.cash.turbine.test
import com.google.common.truth.Truth.assertThat
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.junit.After
import org.junit.Before
import org.junit.Test

class T3RpcTest {
    private val server = MockWebServer()
    private val rpc = T3RpcClient(OkHttpClient())
    private lateinit var creds: T3Credentials

    @Before fun setUp() { server.start(); creds = T3Credentials(server.url("/").toString().trimEnd('/'), "BEARER", null) }
    @After fun tearDown() = server.close()

    @Test fun `replayed round trip - shell, launch, watch to finished, send, watch again`() = runBlocking {
        val replay = ReplayT3Server(fixture("thread_round_trip.jsonl"))
        server.enqueue(MockResponse.Builder().webSocketUpgrade(replay).build())
        withTimeout(20.seconds) {
            val conn = rpc.connect(creds)
            val upgrade = server.takeRequest()
            assertThat(upgrade.url.encodedPath).isEqualTo("/ws")
            assertThat(upgrade.url.queryParameter("orchestrationProtocol")).isEqualTo("2")
            assertThat(upgrade.headers["Authorization"]).isEqualTo("Bearer BEARER")

            val t3 = T3Orchestration(conn)
            t3.shell().test(timeout = 15.seconds) {
                var shell = (awaitItem() as ShellEvent.Snapshot).shell
                assertThat(shell.projects.map { it.title }).contains("purple-verify-scratch")
                val project = shell.projects.first { it.title == "purple-verify-scratch" }
                val defaults = T3Orchestration.defaultsFor(shell, project.id)!!

                val threadId = t3.launchThread(project.id, "Purple verify (delete me)", "Reply with exactly the word: pong.", defaults)
                val notices = mutableListOf<ThreadNotice>()
                while (notices.isEmpty()) {
                    val e = awaitItem()
                    val before = (e as? ShellEvent.ThreadUpdated)?.let { u -> shell.threads.firstOrNull { it.id == u.thread.id } }
                    if (e is ShellEvent.ThreadUpdated && e.thread.id == threadId) ThreadNotices.between(before, e.thread)?.let { notices += it }
                    shell = shell.apply(e)
                }
                assertThat(notices.single()).isInstanceOf(ThreadNotice.Finished::class.java)

                t3.sendMessage(threadId, "Now reply with exactly: pong 2")
                while (notices.size < 2) {
                    val e = awaitItem()
                    val before = (e as? ShellEvent.ThreadUpdated)?.let { u -> shell.threads.firstOrNull { it.id == u.thread.id } }
                    if (e is ShellEvent.ThreadUpdated && e.thread.id == threadId) ThreadNotices.between(before, e.thread)?.let { notices += it }
                    shell = shell.apply(e)
                }
                assertThat(notices[1]).isInstanceOf(ThreadNotice.Finished::class.java)
                cancelAndIgnoreRemainingEvents()
            }

            val requests = replay.received.filter { it["_tag"]!!.jsonPrimitive.content == "Request" }
            val launch = requests.first { it["tag"]!!.jsonPrimitive.content == "orchestration.launchThread" }["payload"]!!.jsonObject
            assertThat(launch["creationSource"]!!.jsonPrimitive.content).isEqualTo("mobile")
            assertThat(launch["workspaceStrategy"].toString()).isEqualTo("""{"type":"root"}""")
            assertThat(launch["modelSelection"]).isInstanceOf(JsonObject::class.java)
            val send = requests.first { it["tag"]!!.jsonPrimitive.content == "orchestration.dispatchCommand" }["payload"]!!.jsonObject
            assertThat(send["type"]!!.jsonPrimitive.content).isEqualTo("message.dispatch")
            assertThat(send["dispatchMode"].toString()).isEqualTo("""{"type":"queue_after_active"}""")
            assertThat(send["createdBy"]!!.jsonPrimitive.content).isEqualTo("user")
            assertThat(replay.received.count { it["_tag"]!!.jsonPrimitive.content == "Ack" }).isAtLeast(5)
            conn.close()
        }
    }

    @Test fun `unauthorized upgrade is reported as unauthorized`() = runBlocking {
        server.enqueue(MockResponse.Builder().code(401).body("""{"code":"auth_invalid"}""").build())
        val e = runCatching { rpc.connect(creds) }.exceptionOrNull()
        assertThat((e as T3Exception).failure).isEqualTo(T3Failure.Unauthorized)
    }

    @Test fun `pings are answered and failures surface as rpc exceptions`() = runBlocking {
        server.enqueue(MockResponse.Builder().webSocketUpgrade(object : WebSocketListener() {
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
            override fun onMessage(webSocket: WebSocket, text: String) {
                webSocket.send("""{"_tag":"Ping"}""")
                if ("Request" in text) {
                    val id = Regex("\"id\":\"(\\d+)\"").find(text)!!.groupValues[1]
                    webSocket.send("""{"_tag":"Exit","requestId":"$id","exit":{"_tag":"Failure","cause":[{"_tag":"Die","defect":"Missing key at [\"createdBy\"]"}]}}""")
                }
            }
        }).build())
        val conn = rpc.connect(creds)
        val e = runCatching { conn.call("orchestration.dispatchCommand", JsonObject(mapOf("type" to JsonPrimitive("x")))) }.exceptionOrNull()
        assertThat(e).isInstanceOf(T3RpcException::class.java)
        assertThat(e!!.message).contains("Missing key")
        conn.close()
    }

    @Test fun `server closing mid stream fails the stream with a network error`() = runBlocking {
        server.enqueue(MockResponse.Builder().webSocketUpgrade(object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) { webSocket.close(1001, "going away") }
        }).build())
        val conn = rpc.connect(creds)
        val e = runCatching { withTimeout(5.seconds) { T3Orchestration(conn).shell().first() } }.exceptionOrNull()
        assertThat((e as T3Exception).failure).isEqualTo(T3Failure.Network)
        assertThat(conn.closed.isCompleted).isTrue()
    }

    @Test fun `title is the first line, at most 60 characters`() {
        assertThat(T3Orchestration.titleFor("  fix the login bug\nand more")).isEqualTo("fix the login bug")
        assertThat(T3Orchestration.titleFor("x".repeat(80))).hasLength(60)
    }

    @Test fun `defaults prefer the project's default model, then the newest thread`() {
        val shell = T3Json.shell(kotlinx.serialization.json.Json.parseToJsonElement(fixture("shell_snapshot.json")).jsonObject["snapshot"]!!.jsonObject)
        val website = shell.projects.first { it.title == "website" }
        val d = T3Orchestration.defaultsFor(shell, website.id)!!
        assertThat(d.runtimeMode).isEqualTo("approval-required")
        assertThat(d.modelSelection["model"]!!.jsonPrimitive.content).isEqualTo("claude-haiku-5-5")
        assertThat(T3Orchestration.defaultsFor(shell.copy(threads = emptyList(), projects = emptyList()), "x")).isNull()
    }
}
