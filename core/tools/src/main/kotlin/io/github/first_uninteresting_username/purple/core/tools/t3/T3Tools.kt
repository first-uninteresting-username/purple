package io.github.first_uninteresting_username.purple.core.tools.t3

import io.github.first_uninteresting_username.purple.core.t3.T3Exception
import io.github.first_uninteresting_username.purple.core.t3.T3Failure
import io.github.first_uninteresting_username.purple.core.t3.T3Message
import io.github.first_uninteresting_username.purple.core.t3.T3Orchestration
import io.github.first_uninteresting_username.purple.core.t3.T3Project
import io.github.first_uninteresting_username.purple.core.t3.T3RpcException
import io.github.first_uninteresting_username.purple.core.t3.T3Shell
import io.github.first_uninteresting_username.purple.core.t3.T3Thread
import io.github.first_uninteresting_username.purple.core.t3.ThreadDefaults
import io.github.first_uninteresting_username.purple.core.t3.ThreadStatus
import io.github.first_uninteresting_username.purple.core.tools.ResultScheduling
import io.github.first_uninteresting_username.purple.core.tools.SideEffect
import io.github.first_uninteresting_username.purple.core.tools.Tool
import io.github.first_uninteresting_username.purple.core.tools.ToolBehavior
import io.github.first_uninteresting_username.purple.core.tools.ToolResult
import io.github.first_uninteresting_username.purple.core.tools.ToolSchema
import io.github.first_uninteresting_username.purple.core.tools.ToolSpec
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** What the T3 tools need from the app: the paired server's state and actions (T3Live + REST). */
interface T3Access {
    suspend fun shell(): T3Shell
    suspend fun messages(threadId: String): List<T3Message>
    suspend fun launchThread(projectId: String, title: String, text: String, defaults: ThreadDefaults): String
    suspend fun sendMessage(threadId: String, text: String)
    /** Tell the user when this thread finishes or needs an answer (this session). */
    fun watch(threadId: String)
}

/**
 * Voice tools for the user's T3 Code server (PLAN.md "T3 Code"). Reads are silent; sending and
 * starting go through the confirmation gate and need an unlocked phone. [onReply] shows a thread's
 * full latest reply as a sheet card while the model speaks a short summary.
 */
class T3Tools(private val t3: T3Access, private val onReply: (threadTitle: String, text: String) -> Unit = { _, _ -> }) {
    private fun spec(name: String, description: String, params: JsonObject, sideEffect: SideEffect = SideEffect.None, confirm: ((JsonObject) -> String)? = null) = ToolSpec(
        name = name, description = description, parameters = params,
        behavior = ToolBehavior.NonBlocking, sideEffect = sideEffect,
        lockScreenAllowed = sideEffect == SideEffect.None,
        scheduling = ResultScheduling.WhenIdle, confirmSummary = confirm,
    )

    val listThreads: Tool = tool(
        spec(
            "t3_list_threads",
            "List the user's T3 Code coding-agent threads (newest first) with their status: working, " +
                "waiting for the user's answer, done, failed. Optionally only one project.",
            ToolSchema.obj(mapOf(
                "project" to ToolSchema.string("Optional project name to filter by."),
                "limit" to ToolSchema.integer("How many threads (default 8, max 20)."),
            )),
        ),
    ) { args ->
        val shell = t3.shell()
        val project = args.string("project")?.let { name -> resolveProject(shell, name) ?: return@tool noProject(shell, name) }
        val limit = (args.string("limit")?.toIntOrNull() ?: 8).coerceIn(1, 20)
        val threads = shell.activeThreads(project?.id).take(limit)
        ToolResult.Ok(buildJsonObject {
            put("projects", shell.projects.joinToString { it.title })
            putJsonArray("threads") {
                threads.forEach { t ->
                    add(buildJsonObject {
                        put("title", t.title)
                        put("project", shell.projects.firstOrNull { it.id == t.projectId }?.title ?: "")
                        put("status", spoken(t))
                    })
                }
            }
            if (threads.any { it.needsAnswer }) put("note", "Threads waiting for an answer must be answered in T3 Code itself.")
        })
    }

    val readThread: Tool = tool(
        spec(
            "t3_read_thread",
            "Read a T3 Code thread's status and its latest reply. Speak a one or two sentence summary; " +
                "the full reply is shown on screen.",
            ToolSchema.obj(mapOf("thread" to ToolSchema.string("Thread title (or part of it).")), required = listOf("thread")),
        ),
    ) { args ->
        val shell = t3.shell()
        val name = args.string("thread") ?: return@tool missing("thread")
        val thread = resolveThread(shell, name) ?: return@tool noThread(shell, name)
        t3.watch(thread.id)
        val reply = t3.messages(thread.id).lastOrNull { !it.fromUser }?.text
        reply?.let { onReply(thread.title, it) }
        ToolResult.Ok(buildJsonObject {
            put("title", thread.title)
            put("status", spoken(thread))
            put("latest_reply", reply?.let { if (it.length > MAX_REPLY_CHARS) it.take(MAX_REPLY_CHARS) + "…" else it } ?: "(no reply yet)")
            put("note", "Summarize briefly in speech; the full reply is on screen. You'll hear when it changes.")
        })
    }

    val sendMessage: Tool = tool(
        spec(
            "t3_send_message",
            "Send a message to an existing T3 Code thread (a busy thread gets it as its next turn). Asks the user first.",
            ToolSchema.obj(mapOf(
                "thread" to ToolSchema.string("Thread title (or part of it)."),
                "message" to ToolSchema.string("The message, in the user's words."),
            ), required = listOf("thread", "message")),
            sideEffect = SideEffect.Sends,
            confirm = { a -> "Send “${a.string("message").orEmpty()}” to the T3 thread “${a.string("thread").orEmpty()}”?" },
        ),
    ) { args ->
        val shell = t3.shell()
        val name = args.string("thread") ?: return@tool missing("thread")
        val text = args.string("message") ?: return@tool missing("message")
        val thread = resolveThread(shell, name) ?: return@tool noThread(shell, name)
        t3.sendMessage(thread.id, text)
        t3.watch(thread.id)
        ToolResult.Ok(buildJsonObject {
            put("sent_to", thread.title)
            put("note", if (thread.status.active) "The thread is busy; it gets the message as its next turn." else "The thread is working on it.")
        })
    }

    val startThread: Tool = tool(
        spec(
            "t3_start_thread",
            "Start a new T3 Code thread in a project with the user's request as its first message. Asks the user first.",
            ToolSchema.obj(mapOf(
                "project" to ToolSchema.string("Project name."),
                "message" to ToolSchema.string("What the coding agent should do, in the user's words."),
            ), required = listOf("project", "message")),
            sideEffect = SideEffect.Creates,
            confirm = { a -> "Start a T3 thread in “${a.string("project").orEmpty()}”: “${a.string("message").orEmpty()}”?" },
        ),
    ) { args ->
        val shell = t3.shell()
        val name = args.string("project") ?: return@tool missing("project")
        val text = args.string("message") ?: return@tool missing("message")
        val project = resolveProject(shell, name) ?: return@tool noProject(shell, name)
        val defaults = T3Orchestration.defaultsFor(shell, project.id)
            ?: return@tool ToolResult.Error("T3 Code has no model to copy for a new thread yet; start the first thread in T3 Code itself.")
        val title = T3Orchestration.titleFor(text)
        val id = t3.launchThread(project.id, title, text, defaults)
        t3.watch(id)
        ToolResult.Ok(buildJsonObject { put("started", title); put("project", project.title) })
    }

    val all: List<Tool> = listOf(listThreads, readThread, sendMessage, startThread)

    private fun tool(spec: ToolSpec, body: suspend (JsonObject) -> ToolResult): Tool = object : Tool {
        override val spec = spec
        override suspend fun invoke(args: JsonObject): ToolResult = try {
            body(args)
        } catch (e: CancellationException) {
            throw e
        } catch (e: T3Exception) {
            ToolResult.Error(friendly(e))
        } catch (e: T3RpcException) {
            ToolResult.Error("T3 Code refused that: ${e.message}")
        }
    }

    private fun friendly(e: T3Exception) = when (e.failure) {
        T3Failure.Unauthorized, T3Failure.ScopeMissing -> "T3 Code no longer accepts Purple. The user needs to pair again in Purple's settings."
        T3Failure.Network -> "Can't reach the user's T3 Code server right now."
        T3Failure.Incompatible -> "This T3 Code version isn't supported by Purple; update one of them."
        T3Failure.NotFound -> "That thread no longer exists."
        T3Failure.Server -> "T3 Code had an error: ${e.message}"
    }

    private fun missing(name: String) = ToolResult.Error("Missing required argument '$name'.")

    private fun noThread(shell: T3Shell, name: String) = ToolResult.Error(
        "No single T3 thread matches “$name”. Recent threads: " + shell.activeThreads().take(6).joinToString { "“${it.title}”" },
    )

    private fun noProject(shell: T3Shell, name: String) = ToolResult.Error(
        "No T3 project matches “$name”. Projects: " + shell.projects.joinToString { "“${it.title}”" },
    )

    companion object {
        const val MAX_REPLY_CHARS = 4000

        /** How a thread's state is said out loud. */
        fun spoken(t: T3Thread): String = when {
            t.needsAnswer -> "waiting for your answer"
            t.status == ThreadStatus.Failed -> "failed" + (t.lastError?.let { ": ${it.take(120)}" } ?: "")
            t.status.active -> "working"
            t.status == ThreadStatus.Completed -> "done"
            t.status == ThreadStatus.Idle -> "idle"
            t.status == ThreadStatus.Interrupted || t.status == ThreadStatus.Cancelled -> "stopped"
            t.status == ThreadStatus.RolledBack -> "rolled back"
            else -> "unknown"
        }

        /** Best match by title: exact, then all words contained (one hit, or one title starting with them); else null. */
        fun resolveThread(shell: T3Shell, name: String): T3Thread? {
            val threads = shell.activeThreads()
            return pick(threads, name) { it.title }
        }

        fun resolveProject(shell: T3Shell, name: String): T3Project? =
            pick(shell.projects, name) { it.title + " " + it.workspaceRoot.substringAfterLast('/') }

        private fun <T> pick(items: List<T>, name: String, text: (T) -> String): T? {
            val q = normalize(name)
            if (q.isEmpty()) return null
            items.firstOrNull { normalize(text(it)) == q }?.let { return it }
            val words = q.split(' ')
            val hits = items.filter { item -> val t = normalize(text(item)); words.all { it in t } }
            return when {
                hits.size == 1 -> hits[0]
                hits.isEmpty() -> null
                // Several: only a single title starting with the words counts as a match.
                else -> hits.filter { normalize(text(it)).startsWith(q) }.singleOrNull()
            }
        }

        private fun normalize(s: String) = s.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
    }
}

private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.content?.trim()?.takeIf { it.isNotEmpty() }
