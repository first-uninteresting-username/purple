package io.github.first_uninteresting_username.purple.core.tools.delegate

import io.github.first_uninteresting_username.purple.core.tools.ResultScheduling
import io.github.first_uninteresting_username.purple.core.tools.SideEffect
import io.github.first_uninteresting_username.purple.core.tools.Tool
import io.github.first_uninteresting_username.purple.core.tools.ToolBehavior
import io.github.first_uninteresting_username.purple.core.tools.ToolCall
import io.github.first_uninteresting_username.purple.core.tools.ToolResponse
import io.github.first_uninteresting_username.purple.core.tools.ToolResult
import io.github.first_uninteresting_username.purple.core.tools.ToolSchema
import io.github.first_uninteresting_username.purple.core.tools.ToolSpec
import io.github.first_uninteresting_username.purple.core.tools.agent.PhonePlaybook
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient

/** What the app gives the sub-agent: the session's tools, run through the session's dispatcher. */
interface DelegateHost {
    /** The sub-agent's endpoint, or null when none is set up (Settings → Sub-agent). */
    suspend fun endpoint(): AgentEndpoint?
    /** Tools the sub-agent may use: the session's enabled tools, minus [DelegateTools.NOT_FOR_HELPER]. */
    fun tools(): List<ToolSpec>
    /** Runs one call like a Live call: lock state, confirmation gate, presence, history. */
    suspend fun run(call: ToolCall): ToolResponse
    /** The user pressed Stop on phone control: the helper stops too. */
    fun stopped(): Boolean = false
    /** Extra system-prompt lines (date, time, language). */
    fun context(): String = ""
}

/**
 * `delegate_task` (PLAN.md "Sub-agent", user 2026-12-11): Live hands a multi-step task to a text
 * model on an OpenAI Chat Completions, OpenAI Responses or Anthropic Messages endpoint. The helper
 * gets the same tools (or the ones Live names) and runs them through the same dispatcher, so
 * confirmations, the lock screen and Stop work as usual. Non-blocking: Live keeps talking and the
 * report is scheduled in when it's done.
 */
class DelegateTools(
    private val host: DelegateHost,
    private val http: OkHttpClient,
    private val maxSteps: Int = 60,
) {
    val delegate: Tool = object : Tool {
        override val spec = ToolSpec(
            name = NAME,
            description = "Hand a task with many steps to a helper model that uses your tools for you (same tools, same " +
                "confirmations): long phone-control tasks, or work across several searches or apps. The helper doesn't hear the " +
                "conversation, so put everything it needs in task: the goal, names, exact text to type, and when to stop. You can " +
                "keep talking while it works; its report comes back as this tool's result.",
            parameters = ToolSchema.obj(mapOf(
                "task" to ToolSchema.string("The whole task for the helper, with every detail it needs."),
                "tools" to ToolSchema.array(
                    "Optional: only these tools (names). Leave out to give it every tool you have.",
                    ToolSchema.string("A tool name."),
                ),
            ), required = listOf("task")),
            behavior = ToolBehavior.NonBlocking,
            sideEffect = SideEffect.None,
            lockScreenAllowed = true,
            scheduling = ResultScheduling.WhenIdle,
        )

        override suspend fun invoke(args: JsonObject): ToolResult {
            val task = (args["task"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            if (task.isEmpty()) return ToolResult.Error("Give the task.")
            val endpoint = host.endpoint() ?: return ToolResult.Error("No helper model is set up (Settings → Sub-agent).")
            val wanted = (args["tools"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.toSet()
            val available = host.tools()
            val tools = if (wanted.isNullOrEmpty()) available else available.filter { it.name in wanted }
            val unknown = wanted.orEmpty() - available.map { it.name }.toSet()
            return run(endpoint, task, tools, unknown)
        }
    }

    val all: List<Tool> = listOf(delegate)

    private suspend fun run(endpoint: AgentEndpoint, task: String, tools: List<ToolSpec>, unknown: Set<String>): ToolResult {
        val allowed = tools.map { it.name }.toSet()
        val chat = AgentChat.create(endpoint, http, system(tools), task, tools)
        val steps = mutableListOf<String>()
        var lastText: String? = null
        var turns = 0
        try {
            while (true) {
                if (host.stopped()) return report("stopped", "The user pressed Stop; the helper stopped.", steps, lastText, unknown)
                if (turns++ >= maxSteps) return report("out of steps", "The helper used its $maxSteps steps without finishing.", steps, lastText, unknown)
                val turn = chat.step()
                turn.text?.let { lastText = it }
                if (turn.calls.isEmpty()) return report("done", null, steps, lastText, unknown)
                val outputs = turn.calls.map { c ->
                    if (c.name !in allowed) {
                        steps += "${c.name}: not allowed"
                        AgentToolOutput(c.id, c.name, """{"error":"No tool '${c.name}' here."}""")
                    } else {
                        val r = host.run(ToolCall(c.id, c.name, c.args))
                        steps += c.name + summary(r.response)
                        AgentToolOutput(c.id, c.name, r.response.toString().take(MAX_RESULT_CHARS), r.image)
                    }
                }
                chat.addResults(outputs)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return report("failed", e.message ?: e::class.simpleName, steps, lastText, unknown)
        }
    }

    private fun report(status: String, problem: String?, steps: List<String>, text: String?, unknown: Set<String>): ToolResult {
        val value = buildJsonObject {
            put("status", status)
            text?.let { put("report", it) }
            problem?.let { put("problem", it) }
            if (unknown.isNotEmpty()) put("note", "Tools you named that don't exist here: ${unknown.joinToString()}.")
            put("steps", steps.size)
            if (steps.isNotEmpty()) put("last_steps", steps.takeLast(8).joinToString("\n"))
        }
        return if (status == "done" || text != null) ToolResult.Ok(value) else ToolResult.Error(problem ?: status)
    }

    /** `: tapped [12] Button "Send"` / `: error …`, for the step list. */
    private fun summary(r: JsonObject): String {
        (r["error"] as? JsonPrimitive)?.contentOrNull?.let { return ": error " + it.lineSequence().first().take(120) }
        (r["done"] as? JsonPrimitive)?.contentOrNull?.let { return ": " + it.take(120) }
        return ""
    }

    private fun system(tools: List<ToolSpec>): String = buildString {
        append(
            """
You are a helper for Purple, a voice assistant on the user's Android phone. Purple gave you a task: do it with your tools, one step at a time.
The user can't see or hear you while you work. When you're done (or stuck), reply with a short report for Purple to tell the user: what you did, the result, and anything left undone or needing the user.
Don't ask questions back; if something is missing or unclear, do what you safely can and say what's missing in the report.
            """.trim(),
        )
        if (tools.any { it.name == PhonePlaybook.READ_SCREEN }) append("\n\n").append(PhonePlaybook.TEXT)
        host.context().takeIf { it.isNotBlank() }?.let { append("\n\n").append(it) }
    }

    companion object {
        const val NAME = "delegate_task"
        private const val MAX_RESULT_CHARS = 60_000

        /** Session controls and voice-only tools the helper doesn't get. */
        val NOT_FOR_HELPER = setOf(NAME, "end_conversation", "share_screen", "view_screen", "show_formatted")
    }
}
