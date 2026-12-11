package io.github.first_uninteresting_username.purple.core.t3

import io.github.first_uninteresting_username.purple.core.t3.T3Json.str
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * How a new thread runs: copied from the project / the user's newest thread (docs/t3code.md), or
 * chosen by the user. [workspace] is a `workspaceStrategy` (default: the project folder).
 */
data class ThreadDefaults(
    val modelSelection: JsonObject,
    val runtimeMode: String,
    val interactionMode: String = "default",
    val workspace: JsonObject = T3Commands.ROOT,
)

/** The orchestration calls Purple makes over one [T3RpcConnection]. */
class T3Orchestration(private val rpc: T3RpcConnection, private val newId: () -> String = { UUID.randomUUID().toString() }) : T3Link {
    override fun close() = rpc.close()

    override fun shell(): Flow<ShellEvent> = rpc.stream("orchestration.subscribeShell", JsonObject(emptyMap())).mapNotNull(T3Json::shellEvent)

    /** Starts a thread in [projectId] with [text] as its first message; returns the thread id. */
    override suspend fun launchThread(projectId: String, title: String, text: String, defaults: ThreadDefaults): String {
        val threadId = newId()
        val result = rpc.call("orchestration.launchThread", buildJsonObject {
            put("commandId", newId())
            put("threadId", threadId)
            put("creationSource", "mobile")
            put("projectId", projectId)
            put("title", title)
            put("modelSelection", defaults.modelSelection)
            put("runtimeMode", defaults.runtimeMode)
            put("interactionMode", defaults.interactionMode)
            put("workspaceStrategy", defaults.workspace)
            putJsonObject("initialMessage") { put("text", text); put("attachments", JsonArray(emptyList())) }
        })
        return (result as? JsonObject)?.str("threadId") ?: threadId
    }

    /** Sends [text] to a thread; a busy thread gets it as its next turn (nothing is interrupted). */
    override suspend fun sendMessage(threadId: String, text: String) {
        rpc.call("orchestration.dispatchCommand", buildJsonObject {
            put("type", "message.dispatch")
            put("createdBy", "user")
            put("creationSource", "mobile")
            put("commandId", newId())
            put("threadId", threadId)
            put("messageId", newId())
            put("text", text)
            put("attachments", JsonArray(emptyList()))
            putJsonObject("dispatchMode") { put("type", "queue_after_active") }
        })
    }

    override suspend fun dispatch(command: JsonObject) {
        rpc.call("orchestration.dispatchCommand", command)
    }

    override suspend fun call(method: String, payload: JsonObject) = rpc.call(method, payload)

    companion object {
        /** Model and runtime mode for a new thread in [projectId], or null when nothing to copy. */
        fun defaultsFor(shell: T3Shell, projectId: String): ThreadDefaults? {
            val newest = shell.activeThreads(projectId).firstOrNull { it.modelSelection != null }
                ?: shell.activeThreads().firstOrNull { it.modelSelection != null }
            val model = shell.projects.firstOrNull { it.id == projectId }?.defaultModelSelection ?: newest?.modelSelection ?: return null
            return ThreadDefaults(model, newest?.runtimeMode ?: "approval-required")
        }

        /** Thread title from the spoken request: first line, at most 60 characters. */
        fun titleFor(text: String): String {
            val line = text.trim().lineSequence().first().trim()
            return if (line.length <= 60) line else line.take(59).trimEnd() + "…"
        }
    }
}
