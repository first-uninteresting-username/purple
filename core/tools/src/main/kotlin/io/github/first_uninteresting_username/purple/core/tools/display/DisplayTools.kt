package io.github.first_uninteresting_username.purple.core.tools.display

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

/**
 * `show_formatted` (PLAN.md "Modes", text mode): a formatted card (markdown) in the text-mode
 * conversation, for the lists, tables and code a spoken reply can't carry. [show] returns false
 * when the user isn't in text mode (nothing on screen to read it in).
 */
class DisplayTools(private val show: (String) -> Boolean) {
    val showFormatted: Tool = object : Tool {
        override val spec = ToolSpec(
            name = "show_formatted",
            description = "Show formatted text in the conversation on the user's screen, written in markdown: headings, " +
                "lists, numbered steps, tables, code blocks, bold and italic. Only while the user is typing (text mode).",
            parameters = ToolSchema.obj(mapOf("markdown" to ToolSchema.string("The text to show, in markdown.")), required = listOf("markdown")),
            behavior = ToolBehavior.Blocking,
            sideEffect = SideEffect.None,
            lockScreenAllowed = true,
            scheduling = ResultScheduling.Silent,
        )

        override suspend fun invoke(args: JsonObject): ToolResult {
            val md = (args["markdown"] as? JsonPrimitive)?.content?.trim().orEmpty()
            if (md.isEmpty()) return ToolResult.Error("Nothing to show: 'markdown' is empty.")
            val text = if (md.length > MAX_CHARS) md.take(MAX_CHARS) + "…" else md
            if (!show(text)) return ToolResult.Error("The user is talking, not reading the screen; say it instead.")
            return ToolResult.Ok(buildJsonObject { put("shown", true) })
        }
    }

    val all: List<Tool> = listOf(showFormatted)

    companion object {
        const val MAX_CHARS = 20_000
    }
}
