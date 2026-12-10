package io.github.first_uninteresting_username.purple.core.tools.session

import io.github.first_uninteresting_username.purple.core.tools.ResultScheduling
import io.github.first_uninteresting_username.purple.core.tools.SideEffect
import io.github.first_uninteresting_username.purple.core.tools.Tool
import io.github.first_uninteresting_username.purple.core.tools.ToolBehavior
import io.github.first_uninteresting_username.purple.core.tools.ToolResult
import io.github.first_uninteresting_username.purple.core.tools.ToolSchema
import io.github.first_uninteresting_username.purple.core.tools.ToolSpec
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** What the session tools control (the app's session controller and host). */
interface SessionControls {
    /** Ends the conversation and closes Purple once the model's current reply has been spoken. */
    fun endAfterReply()
    /** Starts or stops continuous screen sharing; null = done, else why not. */
    suspend fun setScreenSharing(on: Boolean): String?
}

/**
 * Tools about the conversation itself: the model can close Purple ("thanks, bye") and turn
 * continuous screen sharing on or off when it needs to follow what the user does on screen.
 */
class SessionTools(private val controls: SessionControls) {
    val endConversation: Tool = tool(
        ToolSpec(
            name = "end_conversation",
            description = "End the conversation and close Purple. Use when the user says goodbye, that's all, or asks you to " +
                "close, stop or go away. Say a very short goodbye in the same turn; Purple closes after it.",
            parameters = ToolSchema.obj(emptyMap()),
            behavior = ToolBehavior.Blocking,
            sideEffect = SideEffect.None,
            lockScreenAllowed = true,
            scheduling = ResultScheduling.Silent,
        ),
    ) { _ ->
        controls.endAfterReply()
        ToolResult.Ok(buildJsonObject { put("closing", "after your reply") })
    }

    val shareScreen: Tool = tool(
        ToolSpec(
            name = "share_screen",
            description = "Turn continuous screen sharing on or off (you then see the app in front about once a second). Turn " +
                "it on when the user wants help with what they are doing on screen over time; turn it off when done. For one " +
                "look at the screen use view_screen instead.",
            parameters = ToolSchema.obj(mapOf("on" to ToolSchema.boolean("true = start sharing, false = stop.")), required = listOf("on")),
            behavior = ToolBehavior.Blocking,
            sideEffect = SideEffect.None,
            lockScreenAllowed = false,
            scheduling = ResultScheduling.WhenIdle,
        ),
    ) { a ->
        val on = (a["on"] as? JsonPrimitive)?.content?.toBooleanStrictOrNull()
            ?: return@tool ToolResult.Error("Missing required argument 'on' (true or false).")
        controls.setScreenSharing(on)?.let { return@tool ToolResult.Error(it) }
        ToolResult.Ok(buildJsonObject { put("screen_sharing", if (on) "on; frames follow as images" else "off") })
    }

    val all: List<Tool> = listOf(endConversation, shareScreen)

    private fun tool(spec: ToolSpec, body: suspend (JsonObject) -> ToolResult): Tool = object : Tool {
        override val spec = spec
        override suspend fun invoke(args: JsonObject) = body(args)
    }
}
