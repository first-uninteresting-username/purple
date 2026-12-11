package io.github.first_uninteresting_username.purple.core.tools

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonPrimitive

/** Asks the user (voice + confirm chip) whether to go ahead. */
fun interface Confirmer {
    suspend fun confirm(prompt: ConfirmationPrompt): ConfirmationDecision
}

data class ConfirmationPrompt(
    val callId: String,
    val toolName: String,
    val sideEffect: SideEffect,
    val args: JsonObject,
    /** The model asked for confirmation explicitly (e.g. suspected prompt injection). */
    val requestedByModel: Boolean,
)

enum class ConfirmationDecision { Approved, ApprovedForSession, Denied }

/** KeyguardManager.requestDismissKeyguard on Android. */
fun interface Unlocker {
    suspend fun requestUnlock(): Boolean
}

fun interface LockStateSource {
    fun isLocked(): Boolean
}

/** Bridges tool progress into the session state machine / UI. */
interface ToolObserver {
    fun onToolStarted(callId: String, presentation: ToolPresentation) {}
    fun onToolFinished(callId: String) {}
    fun onConfirmationRequested(callId: String, summary: String) {}
    fun onConfirmationResolved(callId: String) {}
}

/** Per-session confirmation override ("don't ask again this session"). */
class SessionToolPolicy(@Volatile var skipConfirmations: Boolean = false)

/**
 * Runs tool calls from the model: lookup → enabled → lock state (ask to unlock) → confirmation gate
 * → invoke. Every failure becomes an error result for the model; cancellation propagates.
 */
class ToolDispatcher(
    /** Swappable mid-session when the tool set changes (MCP servers, lock state). */
    @Volatile var registry: ToolRegistry,
    private val confirmer: Confirmer,
    private val unlocker: Unlocker,
    private val lockState: LockStateSource,
    private val observer: ToolObserver,
    private val caps: () -> ModelToolCaps,
    val policy: SessionToolPolicy = SessionToolPolicy(),
) {
    suspend fun dispatch(call: ToolCall): ToolResponse {
        val tool = registry[call.name] ?: return respond(call, null, ToolResult.Error("Unknown tool '${call.name}'."))
        if (!registry.isEnabled(call.name)) {
            return respond(call, tool.spec, ToolResult.Error("The tool '${call.name}' is disabled in Purple's settings."))
        }
        observer.onToolStarted(call.id, tool.spec.presentation)
        try {
            return respond(call, tool.spec, run(call, tool))
        } finally {
            observer.onToolFinished(call.id)
        }
    }

    private suspend fun run(call: ToolCall, tool: Tool): ToolResult {
        val spec = tool.spec
        if (!spec.lockScreenAllowed && lockState.isLocked() && !unlocker.requestUnlock()) {
            return ToolResult.Error("The phone is locked and the user did not unlock it; this needs unlock.")
        }
        val modelAsked = call.args[CONFIRM_ARG]?.jsonPrimitive?.booleanOrNull == true
        if (modelAsked || (spec.sideEffect.needsConfirmation && !policy.skipConfirmations)) {
            val decision = askUser(call, spec, modelAsked)
            if (decision == ConfirmationDecision.Denied) return ToolResult.Error("The user declined this action.")
            if (decision == ConfirmationDecision.ApprovedForSession) policy.skipConfirmations = true
        }
        return try {
            tool.invoke(JsonObject(call.args - CONFIRM_ARG))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ToolResult.Error("${call.name} failed: ${e.message ?: e::class.simpleName}")
        }
    }

    private suspend fun askUser(call: ToolCall, spec: ToolSpec, modelAsked: Boolean): ConfirmationDecision {
        val args = JsonObject(call.args - CONFIRM_ARG)
        observer.onConfirmationRequested(call.id, spec.confirmSummary?.invoke(args) ?: "${spec.name} $args")
        try {
            return confirmer.confirm(ConfirmationPrompt(call.id, spec.name, spec.sideEffect, JsonObject(call.args - CONFIRM_ARG), modelAsked))
        } finally {
            observer.onConfirmationResolved(call.id)
        }
    }

    private fun respond(call: ToolCall, spec: ToolSpec?, result: ToolResult): ToolResponse {
        val c = caps()
        val nonBlocking = spec != null && c.nonBlockingSupported && (spec.behavior == ToolBehavior.NonBlocking || !c.blockingAllowed)
        val scheduling = when {
            !nonBlocking || !c.schedulingSupported -> null
            result is ToolResult.Error && spec!!.scheduling == ResultScheduling.Silent -> ResultScheduling.WhenIdle
            else -> spec!!.scheduling
        }
        val body = when (result) {
            is ToolResult.Ok -> result.value
            is ToolResult.Error -> JsonObject(mapOf("error" to JsonPrimitive(result.message)))
        }
        return ToolResponse(call.id, call.name, body, scheduling, image = (result as? ToolResult.Ok)?.image)
    }
}
