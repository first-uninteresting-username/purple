package io.github.first_uninteresting_username.purple.core.tools.screen

import io.github.first_uninteresting_username.purple.core.tools.ResultScheduling
import io.github.first_uninteresting_username.purple.core.tools.SideEffect
import io.github.first_uninteresting_username.purple.core.tools.Tool
import io.github.first_uninteresting_username.purple.core.tools.ToolBehavior
import io.github.first_uninteresting_username.purple.core.tools.ToolResult
import io.github.first_uninteresting_username.purple.core.tools.ToolSchema
import io.github.first_uninteresting_username.purple.core.tools.ToolSpec
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** What was on screen when Purple was invoked (captured locally, not yet sent). */
data class ScreenContext(val text: String, val hasScreenshot: Boolean, val app: String?)

interface ScreenAccess {
    /** The screen captured at invoke, or null (Purple opened from its own UI, or assist data off). */
    fun latest(): ScreenContext?
    /** Sends the captured screenshot to the model as an image and marks "screen shared". */
    suspend fun sendScreenshot(): Boolean
}

/**
 * `view_screen` (PLAN.md "Privacy"): the screenshot + assist text are captured on invoke but only
 * sent when the model calls this (the user asked about the screen). Personal: needs unlock.
 */
class ScreenTools(private val screen: ScreenAccess) {
    val viewScreen: Tool = object : Tool {
        override val spec = ToolSpec(
            name = "view_screen",
            description = "Look at what was on the user's screen when they opened Purple (text and a screenshot). " +
                "Use when the user asks about \"this\", \"the screen\", or what they're looking at.",
            parameters = ToolSchema.obj(emptyMap()),
            behavior = ToolBehavior.Blocking,
            sideEffect = SideEffect.None,
            lockScreenAllowed = false,
            scheduling = ResultScheduling.WhenIdle,
        )

        override suspend fun invoke(args: JsonObject): ToolResult {
            val ctx = screen.latest() ?: return ToolResult.Error(
                "No screen was captured. Purple only sees the screen when opened with the assistant gesture over an app " +
                    "(and \"Use text from screen\"/\"Use screenshot\" are on in the assistant settings), or with Share screen.",
            )
            val sent = ctx.hasScreenshot && screen.sendScreenshot()
            return ToolResult.Ok(buildJsonObject {
                ctx.app?.let { put("app", it) }
                put("screen_text", ctx.text.ifEmpty { "(no text available)" })
                put("screenshot", if (sent) "sent as the next image" else "not available")
            })
        }
    }

    val all: List<Tool> = listOf(viewScreen)
}
