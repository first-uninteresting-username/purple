package io.github.first_uninteresting_username.purple.core.t3

import java.util.UUID
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** `orchestration.dispatchCommand` payloads (T3 Code `OrchestrationV2Command`, docs/t3code.md). */
object T3Commands {
    val RUNTIME_MODES = listOf("approval-required", "auto-accept-edits", "auto", "full-access")
    val ROOT: JsonObject = buildJsonObject { put("type", "root") }

    /** A new worktree from [baseRef] (a branch, tag or "HEAD"), optionally on a new [branch]. */
    fun worktree(baseRef: String, branch: String?, fromOrigin: Boolean): JsonObject = buildJsonObject {
        put("type", "worktree")
        put("baseRef", baseRef)
        branch?.let { put("branch", it) }
        if (fromOrigin) put("startFromOrigin", true)
    }

    private fun command(type: String, threadId: String, newId: () -> String, extra: Map<String, JsonElement> = emptyMap()) =
        JsonObject(mapOf("type" to JsonPrimitive(type), "commandId" to JsonPrimitive(newId()), "threadId" to JsonPrimitive(threadId)) + extra)

    private val uuid: () -> String = { UUID.randomUUID().toString() }

    /** Stops the thread's run (and its delegated tasks). */
    fun stop(threadId: String, newId: () -> String = uuid) =
        command("thread.stop", threadId, newId, mapOf("reason" to JsonPrimitive("Stopped from Purple")))

    fun archive(threadId: String, newId: () -> String = uuid) = command("thread.archive", threadId, newId)

    fun delete(threadId: String, newId: () -> String = uuid) = command("thread.delete", threadId, newId)

    fun approve(threadId: String, requestId: String, decision: String, feedback: String?, newId: () -> String = uuid) =
        command("runtime-request.respond", threadId, newId, buildMap {
            put("requestId", JsonPrimitive(requestId))
            put("decision", JsonPrimitive(decision))
            feedback?.takeIf { it.isNotBlank() }?.let { put("feedback", JsonPrimitive(it)) }
        })

    /** [answers]: question id → answer (a string, or a list for multi-select questions). */
    fun answer(threadId: String, requestId: String, answers: Map<String, List<String>>, multi: Set<String>, newId: () -> String = uuid) =
        command("runtime-request.respond", threadId, newId, mapOf(
            "requestId" to JsonPrimitive(requestId),
            "answers" to JsonObject(answers.mapValues { (id, v) -> if (id in multi) JsonArray(v.map(::JsonPrimitive)) else JsonPrimitive(v.joinToString(", ")) }),
        ))

    fun setModel(threadId: String, modelSelection: JsonObject, newId: () -> String = uuid) =
        command("thread.model-selection.set", threadId, newId, mapOf("modelSelection" to modelSelection))

    fun setRuntimeMode(threadId: String, mode: String, newId: () -> String = uuid) =
        command("thread.runtime-mode.set", threadId, newId, mapOf("runtimeMode" to JsonPrimitive(mode)))

    fun setInteractionMode(threadId: String, plan: Boolean, newId: () -> String = uuid) =
        command("thread.interaction-mode.set", threadId, newId, mapOf("interactionMode" to JsonPrimitive(if (plan) "plan" else "default")))
}
