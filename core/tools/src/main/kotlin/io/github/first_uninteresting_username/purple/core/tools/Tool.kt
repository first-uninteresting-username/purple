package io.github.first_uninteresting_username.purple.core.tools

import kotlinx.serialization.json.JsonObject

/** A function the Live model can call. Implementations live in feature packages (exa, device, …). */
interface Tool {
    val spec: ToolSpec
    suspend fun invoke(args: JsonObject): ToolResult
}

data class ToolSpec(
    val name: String,
    val description: String,
    /** Gemini OpenAPI-subset schema (`type: OBJECT`), see [ToolSchema]. */
    val parameters: JsonObject,
    val behavior: ToolBehavior,
    val sideEffect: SideEffect,
    /** Usable on the lock screen without unlocking (search, timers, media, chat). */
    val lockScreenAllowed: Boolean,
    val presentation: ToolPresentation = ToolPresentation.General,
    /** How a NON_BLOCKING result is scheduled into the conversation in fast mode. */
    val scheduling: ResultScheduling = ResultScheduling.WhenIdle,
    /** What the confirm chip says for these args ("Send “…” to Fix login?"); null = tool name + args. */
    val confirmSummary: ((JsonObject) -> String)? = null,
)

enum class ToolBehavior { Blocking, NonBlocking }

/** Reads are silent; everything else asks for confirmation by default (PLAN.md "Actions & tools"). */
enum class SideEffect(val needsConfirmation: Boolean) {
    None(false), Creates(true), Sends(true), Deletes(true), Calls(true), Spends(true), Shares(true),
}

/** How the presence shape should show this tool while it runs. */
enum class ToolPresentation { General, Search, Acting }

/** Live API FunctionResponse scheduling (fast mode only). */
enum class ResultScheduling(val wire: String) { Silent("SILENT"), WhenIdle("WHEN_IDLE"), Interrupt("INTERRUPT") }

sealed interface ToolResult {
    /** [image]: a JPEG for the model with this result (look_at_screen); the caller delivers it. */
    data class Ok(val value: JsonObject, val image: ByteArray? = null) : ToolResult
    /** Told to the model (and through it, the user); never thrown. */
    data class Error(val message: String) : ToolResult
}

data class ToolCall(val id: String, val name: String, val args: JsonObject)

/** What goes back to the Live session as a FunctionResponse. */
data class ToolResponse(
    val id: String,
    val name: String,
    val response: JsonObject,
    val scheduling: ResultScheduling?,
    /** A JPEG that goes with the result (Live gets it as a video frame just before the response). */
    val image: ByteArray? = null,
)

/** What the current model + thinking level allow for tool declarations and responses. */
data class ModelToolCaps(val nonBlockingSupported: Boolean, val blockingAllowed: Boolean, val schedulingSupported: Boolean) {
    companion object {
        /** gemini-4-live at MINIMAL: BLOCKING + NON_BLOCKING, response scheduling. */
        val FastMode = ModelToolCaps(nonBlockingSupported = true, blockingAllowed = true, schedulingSupported = true)
        /** gemini-4-live at LOW/MEDIUM/HIGH: NON_BLOCKING only, no scheduling. */
        val ThinkingMode = ModelToolCaps(nonBlockingSupported = true, blockingAllowed = false, schedulingSupported = false)
        /** Unknown models: plain (blocking) declarations, no behavior or scheduling fields. */
        val Conservative = ModelToolCaps(nonBlockingSupported = false, blockingAllowed = true, schedulingSupported = false)
    }
}

/** Function declaration as sent in setup / contextUpdate. [behavior] null = omit the field. */
data class FunctionDeclarationSpec(val name: String, val description: String, val parameters: JsonObject, val behavior: ToolBehavior?)
