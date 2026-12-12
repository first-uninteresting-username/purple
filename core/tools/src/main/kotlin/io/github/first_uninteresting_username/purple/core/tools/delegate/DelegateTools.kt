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
import io.github.first_uninteresting_username.purple.core.tools.agent.HelperCall
import io.github.first_uninteresting_username.purple.core.tools.agent.PhoneLock
import io.github.first_uninteresting_username.purple.core.tools.agent.PhonePlaybook
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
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
    fun now(): Long = System.currentTimeMillis()
}

/**
 * `delegate_task`, `check_task`, `cancel_task` (PLAN.md "Sub-agent", user 2026-12-11): Live hands a
 * multi-step task to a text model on an OpenAI Chat Completions, OpenAI Responses or Anthropic
 * Messages endpoint. The helper gets the same tools (or the ones Live names) and runs them through
 * the same dispatcher, so confirmations, the lock screen and Stop work as usual. Non-blocking: Live
 * keeps talking, can ask how it's going (`check_task`) or stop it (`cancel_task`), and the report
 * is scheduled in when it's done. One task at a time; while it may use phone control, it holds the
 * [PhoneLock], so Live's own phone-control calls are refused.
 */
class DelegateTools(
    private val host: DelegateHost,
    private val http: OkHttpClient,
    private val lock: PhoneLock = PhoneLock(),
    private val maxSteps: Int = 60,
) {
    /** The task in progress (or the last one, once finished). */
    private class Run(val task: String, val started: Long) {
        val steps = mutableListOf<String>()
        @Volatile var latest: String? = null
        @Volatile var cancelled = false
        @Volatile var finished: String? = null
        @Volatile var job: Deferred<ToolResult>? = null
    }

    @Volatile private var run: Run? = null

    val delegate: Tool = object : Tool {
        override val spec = ToolSpec(
            name = NAME,
            description = "Hand a task with many steps to a helper model that uses your tools for you (same tools, same " +
                "confirmations): long phone-control tasks, or work across several searches or apps. The helper doesn't hear the " +
                "conversation, so put everything it needs in task: the goal, names, exact text to type, and when to stop. You can " +
                "keep talking while it works (check_task shows progress, cancel_task stops it); its report comes back as this " +
                "tool's result. While it uses the phone, your own phone-control tools wait. One task at a time.",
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
            run?.takeIf { it.finished == null }?.let {
                return ToolResult.Error("The helper is still working on \"${it.task.take(80)}\". Use check_task, or cancel_task first.")
            }
            val endpoint = host.endpoint() ?: return ToolResult.Error("No helper model is set up (Settings → Sub-agent).")
            val wanted = (args["tools"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.toSet()
            val available = host.tools()
            val tools = if (wanted.isNullOrEmpty()) available else available.filter { it.name in wanted }
            val unknown = wanted.orEmpty() - available.map { it.name }.toSet()
            val r = Run(task, host.now())
            run = r
            val usesPhone = tools.any { it.name in PHONE_TOOLS }
            if (usesPhone) lock.hold(task)
            try {
                return coroutineScope {
                    val job = async { withContext(HelperCall()) { loop(r, endpoint, tools, unknown) } }
                    r.job = job
                    try {
                        job.await()
                    } catch (e: CancellationException) {
                        // cancel_task cancelled the helper (not the conversation): still answer Live.
                        ensureActive()
                        report(r, "cancelled", "Cancelled before it finished.", unknown)
                    }
                }
            } finally {
                if (r.finished == null) r.finished = "cancelled"
                if (usesPhone) lock.release()
            }
        }
    }

    val checkTask: Tool = object : Tool {
        override val spec = ToolSpec(
            name = "check_task",
            description = "How the helper's delegated task is going: what it has done so far and what it said last.",
            parameters = ToolSchema.obj(emptyMap()),
            behavior = ToolBehavior.Blocking,
            sideEffect = SideEffect.None,
            lockScreenAllowed = true,
        )

        override suspend fun invoke(args: JsonObject): ToolResult {
            val r = run ?: return ToolResult.Ok(buildJsonObject { put("status", "no task") })
            return ToolResult.Ok(buildJsonObject {
                put("status", r.finished ?: if (r.cancelled) "cancelling" else "running")
                put("task", r.task)
                put("seconds", (host.now() - r.started) / 1000)
                synchronized(r.steps) {
                    put("steps", r.steps.size)
                    if (r.steps.isNotEmpty()) put("last_steps", r.steps.takeLast(8).joinToString("\n"))
                }
                r.latest?.let { put("helper_said", it.take(600)) }
            })
        }
    }

    val cancelTask: Tool = object : Tool {
        override val spec = ToolSpec(
            name = "cancel_task",
            description = "Stop the helper's delegated task (e.g. the user changed their mind, or it's going the wrong way). " +
                "Its report then comes back as cancelled, with what it had done.",
            parameters = ToolSchema.obj(emptyMap()),
            behavior = ToolBehavior.Blocking,
            sideEffect = SideEffect.None,
            lockScreenAllowed = true,
        )

        override suspend fun invoke(args: JsonObject): ToolResult {
            val r = run?.takeIf { it.finished == null } ?: return ToolResult.Error("No task is running.")
            r.cancelled = true
            r.job?.cancel()
            return ToolResult.Ok(buildJsonObject { put("status", "cancelled"); put("task", r.task) })
        }
    }

    val all: List<Tool> = listOf(delegate, checkTask, cancelTask)

    /** A new conversation: no task carries over. */
    fun reset() {
        run?.let { it.cancelled = true; it.job?.cancel() }
        run = null
        lock.release()
    }

    private suspend fun loop(r: Run, endpoint: AgentEndpoint, tools: List<ToolSpec>, unknown: Set<String>): ToolResult {
        val allowed = tools.map { it.name }.toSet()
        val chat = AgentChat.create(endpoint, http, system(tools), r.task, tools, cacheKey = "purple-task-" + java.util.UUID.randomUUID())
        var turns = 0
        try {
            while (true) {
                if (host.stopped()) return report(r, "stopped", "The user pressed Stop; the helper stopped.", unknown)
                if (r.cancelled) return report(r, "cancelled", "Cancelled before it finished.", unknown)
                if (turns++ >= maxSteps) return report(r, "out of steps", "The helper used its $maxSteps steps without finishing.", unknown)
                val turn = chat.step()
                turn.text?.let { r.latest = it }
                if (turn.calls.isEmpty()) return report(r, "done", null, unknown)
                val outputs = turn.calls.map { c ->
                    if (c.name !in allowed) {
                        synchronized(r.steps) { r.steps += "${c.name}: not allowed" }
                        AgentToolOutput(c.id, c.name, """{"error":"No tool '${c.name}' here."}""")
                    } else {
                        val res = host.run(ToolCall(c.id, c.name, c.args))
                        synchronized(r.steps) { r.steps += c.name + summary(res.response) }
                        AgentToolOutput(c.id, c.name, res.response.toString().take(MAX_RESULT_CHARS), res.image)
                    }
                }
                chat.addResults(outputs)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return report(r, "failed", e.message ?: e::class.simpleName, unknown)
        }
    }

    private fun report(r: Run, status: String, problem: String?, unknown: Set<String>): ToolResult {
        r.finished = status
        val text = r.latest
        val value = buildJsonObject {
            put("status", status)
            text?.let { put("report", it) }
            problem?.let { put("problem", it) }
            if (unknown.isNotEmpty()) put("note", "Tools you named that don't exist here: ${unknown.joinToString()}.")
            synchronized(r.steps) {
                put("steps", r.steps.size)
                if (r.steps.isNotEmpty()) put("last_steps", r.steps.takeLast(8).joinToString("\n"))
            }
        }
        return if (status == "done" || text != null || status == "cancelled") ToolResult.Ok(value) else ToolResult.Error(problem ?: status)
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
        val NOT_FOR_HELPER = setOf(NAME, "check_task", "cancel_task", "end_conversation", "share_screen", "view_screen", "show_formatted")

        /** Phone-control tools: a task that has any of them holds the [PhoneLock]. */
        val PHONE_TOOLS = setOf(
            "read_screen", "look_at_screen", "tap", "tap_confirmed", "long_press", "type_text", "scroll", "swipe", "phone_action", "wait_for_screen",
        )
    }
}
