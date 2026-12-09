package io.github.first_uninteresting_username.purple.core.tools

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class FakeTool(
    name: String,
    sideEffect: SideEffect = SideEffect.None,
    lockScreenAllowed: Boolean = true,
    behavior: ToolBehavior = ToolBehavior.Blocking,
    presentation: ToolPresentation = ToolPresentation.General,
    scheduling: ResultScheduling = ResultScheduling.WhenIdle,
    private val body: suspend (JsonObject) -> ToolResult = { ToolResult.Ok(buildJsonObject { put("ok", true) }) },
) : Tool {
    override val spec = ToolSpec(
        name = name,
        description = "fake $name",
        parameters = ToolSchema.obj(mapOf("q" to ToolSchema.string("query")), required = emptyList()),
        behavior = behavior,
        sideEffect = sideEffect,
        lockScreenAllowed = lockScreenAllowed,
        presentation = presentation,
        scheduling = scheduling,
    )
    val calls = mutableListOf<JsonObject>()
    override suspend fun invoke(args: JsonObject): ToolResult {
        calls += args
        return body(args)
    }
}

class FakeConfirmer(var decision: ConfirmationDecision = ConfirmationDecision.Approved) : Confirmer {
    val prompts = mutableListOf<ConfirmationPrompt>()
    override suspend fun confirm(prompt: ConfirmationPrompt): ConfirmationDecision {
        prompts += prompt
        return decision
    }
}

class FakeUnlocker(var grants: Boolean = true, private val lock: MutableLock) : Unlocker {
    var requests = 0
    override suspend fun requestUnlock(): Boolean {
        requests++
        if (grants) lock.locked = false
        return grants
    }
}

class MutableLock(var locked: Boolean = false) : LockStateSource {
    override fun isLocked() = locked
}

class RecordingObserver : ToolObserver {
    val events = mutableListOf<String>()
    override fun onToolStarted(callId: String, presentation: ToolPresentation) { events += "start:$callId:$presentation" }
    override fun onToolFinished(callId: String) { events += "finish:$callId" }
    override fun onConfirmationRequested(callId: String, summary: String) { events += "confirm?:$callId" }
    override fun onConfirmationResolved(callId: String) { events += "confirmed:$callId" }
}
