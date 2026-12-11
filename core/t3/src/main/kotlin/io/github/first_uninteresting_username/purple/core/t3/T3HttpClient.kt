package io.github.first_uninteresting_username.purple.core.t3

import io.github.first_uninteresting_username.purple.core.t3.T3Json.str
import java.io.IOException
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

enum class T3Failure {
    /** Token unknown, spent, revoked or expired: pair again. */
    Unauthorized,
    /** The pairing token's scopes don't cover what Purple asked for. */
    ScopeMissing,
    NotFound,
    /** The server speaks another orchestration protocol version. */
    Incompatible,
    Network,
    Server,
}

class T3Exception(val failure: T3Failure, message: String, cause: Throwable? = null) : Exception(message, cause)

/** REST side of T3 Code (docs/t3code.md): pairing exchange, shell snapshot, transcripts. */
class T3HttpClient(private val http: OkHttpClient) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun environment(origin: String): T3Environment {
        val o = get(origin, "/.well-known/t3/environment", bearer = null)
        return T3Environment(
            label = o.str("label") ?: origin,
            serverVersion = o.str("serverVersion"),
            protocolVersion = (o["orchestrationProtocolVersion"] as? JsonPrimitive)?.content?.toIntOrNull(),
        )
    }

    /** Spends the one-time pairing token for a 30-day bearer token. */
    suspend fun pair(link: PairingLink, clientLabel: String = "Purple"): T3Credentials {
        val form = FormBody.Builder()
            .add("grant_type", "urn:ietf:params:oauth:grant-type:token-exchange")
            .add("subject_token", link.token)
            .add("subject_token_type", "urn:t3:params:oauth:token-type:environment-bootstrap")
            .add("requested_token_type", "urn:ietf:params:oauth:token-type:access_token")
            .add("scope", SCOPES)
            .add("client_label", clientLabel)
            .add("client_device_type", "mobile")
            .add("client_os", "Android")
            .build()
        val o = execute(Request.Builder().url(url(link.origin, "/oauth/token")).post(form).build())
        val token = o.str("access_token") ?: throw T3Exception(T3Failure.Server, "No access token in the pairing response")
        val expiresIn = (o["expires_in"] as? JsonPrimitive)?.content?.toDoubleOrNull()
        return T3Credentials(link.origin, token, expiresIn?.let { System.currentTimeMillis() + (it * 1000).toLong() })
    }

    suspend fun shell(c: T3Credentials): T3Shell {
        val o = get(c.origin, "/api/orchestration/shell", c.accessToken)
        return T3Json.shell((o["snapshot"] as? JsonObject) ?: o)
    }

    suspend fun messages(c: T3Credentials, threadId: String): List<T3Message> = T3Json.messages(transcript(c, threadId))

    /** The raw transcript (messages, approvals, questions, checkpoints…). */
    suspend fun transcript(c: T3Credentials, threadId: String): JsonObject =
        get(c.origin, "/api/orchestration/threads/${pathSegment(threadId)}/transcript", c.accessToken)

    private suspend fun get(origin: String, path: String, bearer: String?): JsonObject {
        val b = Request.Builder().url(url(origin, path)).header(PROTOCOL_HEADER, PROTOCOL_VERSION.toString())
        bearer?.let { b.header("Authorization", "Bearer $it") }
        return execute(b.get().build())
    }

    private fun url(origin: String, path: String) =
        (origin.trimEnd('/') + path).toHttpUrlOrNull() ?: throw T3Exception(T3Failure.Network, "Not a valid server address: $origin")

    private suspend fun execute(request: Request): JsonObject = withContext(Dispatchers.IO) {
        val resp = try {
            http.newCall(request).await()
        } catch (e: IOException) {
            throw T3Exception(T3Failure.Network, "Couldn't reach T3 Code: ${e.message}", e)
        }
        resp.use {
            val body = it.body.string()
            if (!it.isSuccessful) throw T3Exception(failureFor(it.code, body), "T3 Code HTTP ${it.code}")
            runCatching { json.parseToJsonElement(body).jsonObject }
                .getOrElse { e -> throw T3Exception(T3Failure.Server, "Unexpected response from T3 Code", e) }
        }
    }

    companion object {
        const val SCOPES = "orchestration:read orchestration:operate"
        const val PROTOCOL_HEADER = "x-t3-orchestration-protocol"
        const val PROTOCOL_VERSION = 2

        internal fun failureFor(code: Int, body: String): T3Failure = when {
            code == 401 -> T3Failure.Unauthorized
            code == 403 && "insufficient_scope" in body -> T3Failure.ScopeMissing
            code == 403 -> T3Failure.Unauthorized
            code == 404 -> T3Failure.NotFound
            code == 426 || "orchestration_protocol" in body -> T3Failure.Incompatible
            code in 400..499 && "insufficient_scope" in body -> T3Failure.ScopeMissing
            else -> T3Failure.Server
        }

        private fun pathSegment(s: String) = java.net.URLEncoder.encode(s, Charsets.UTF_8).replace("+", "%20")
    }
}

internal suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    enqueue(object : Callback {
        override fun onResponse(call: Call, response: Response) = cont.resume(response) { _, r, _ -> r.close() }
        override fun onFailure(call: Call, e: IOException) = cont.resumeWithException(e)
    })
    cont.invokeOnCancellation { cancel() }
}
