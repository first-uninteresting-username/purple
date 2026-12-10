package io.github.first_uninteresting_username.purple.core.t3

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import org.junit.Test

class T3HttpClientTest {
    private val server = MockWebServer()
    private val client = T3HttpClient(OkHttpClient())
    private lateinit var origin: String

    @Before fun setUp() { server.start(); origin = server.url("/").toString().trimEnd('/') }
    @After fun tearDown() = server.close()

    private fun json(code: Int = 200, body: String) =
        MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build()

    @Test fun `pairing exchanges the token as an RFC 8693 form and asks only for orchestration scopes`() = runTest {
        server.enqueue(json(body = """{"access_token":"BEARER","issued_token_type":"urn:ietf:params:oauth:token-type:access_token","token_type":"Bearer","expires_in":2591999,"scope":"orchestration:read orchestration:operate"}"""))
        val c = client.pair(PairingLink(origin, "PAIR"))
        val r = server.takeRequest()
        assertThat(r.url.encodedPath).isEqualTo("/oauth/token")
        val form = r.body!!.utf8().split('&').associate { it.substringBefore('=') to java.net.URLDecoder.decode(it.substringAfter('='), Charsets.UTF_8) }
        assertThat(form).containsAtLeast(
            "grant_type", "urn:ietf:params:oauth:grant-type:token-exchange",
            "subject_token", "PAIR",
            "subject_token_type", "urn:t3:params:oauth:token-type:environment-bootstrap",
            "requested_token_type", "urn:ietf:params:oauth:token-type:access_token",
            "scope", "orchestration:read orchestration:operate",
            "client_device_type", "mobile",
        )
        assertThat(c.accessToken).isEqualTo("BEARER")
        assertThat(c.origin).isEqualTo(origin)
        assertThat(c.expiresAtEpochMs!! - System.currentTimeMillis()).isGreaterThan(29L * 24 * 3600 * 1000)
    }

    @Test fun `spent pairing token is unauthorized`() = runTest {
        server.enqueue(json(401, """{"_tag":"EnvironmentAuthInvalidError","code":"auth_invalid","reason":"invalid_credential"}"""))
        val e = runCatching { client.pair(PairingLink(origin, "PAIR")) }.exceptionOrNull() as T3Exception
        assertThat(e.failure).isEqualTo(T3Failure.Unauthorized)
    }

    @Test fun `shell sends bearer and protocol header and parses the snapshot`() = runTest {
        server.enqueue(json(body = fixture("shell_snapshot.json")))
        val shell = client.shell(T3Credentials(origin, "BEARER", null))
        val r = server.takeRequest()
        assertThat(r.url.encodedPath).isEqualTo("/api/orchestration/shell")
        assertThat(r.headers["Authorization"]).isEqualTo("Bearer BEARER")
        assertThat(r.headers["x-t3-orchestration-protocol"]).isEqualTo("2")
        assertThat(shell.threads).hasSize(3)
    }

    @Test fun `transcript gives the latest reply`() = runTest {
        server.enqueue(json(body = fixture("transcript.json")))
        val messages = client.messages(T3Credentials(origin, "B", null), "thread/1")
        assertThat(server.takeRequest().url.encodedPath).isEqualTo("/api/orchestration/threads/thread%2F1/transcript")
        assertThat(messages.last { !it.fromUser }.text).isEqualTo("pong")
    }

    @Test fun `environment descriptor names the server`() = runTest {
        server.enqueue(json(body = """{"environmentId":"e","label":"nisha","serverVersion":"0.1.10","orchestrationProtocolVersion":2}"""))
        assertThat(client.environment(origin)).isEqualTo(T3Environment("nisha", "0.1.10", 2))
        assertThat(server.takeRequest().headers["Authorization"]).isNull()
    }

    @Test fun `status codes map to failures`() {
        assertThat(T3HttpClient.failureFor(401, "")).isEqualTo(T3Failure.Unauthorized)
        assertThat(T3HttpClient.failureFor(403, """{"code":"insufficient_scope"}""")).isEqualTo(T3Failure.ScopeMissing)
        assertThat(T3HttpClient.failureFor(426, "")).isEqualTo(T3Failure.Incompatible)
        assertThat(T3HttpClient.failureFor(404, "")).isEqualTo(T3Failure.NotFound)
        assertThat(T3HttpClient.failureFor(502, "")).isEqualTo(T3Failure.Server)
    }

    @Test fun `unreachable server is a network failure`() = runTest {
        val e = runCatching { client.environment("http://127.0.0.1:1") }.exceptionOrNull() as T3Exception
        assertThat(e.failure).isEqualTo(T3Failure.Network)
    }
}
