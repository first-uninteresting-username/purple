package io.github.first_uninteresting_username.purple.core.tools.t3

import io.github.first_uninteresting_username.purple.core.t3.PendingRequest
import io.github.first_uninteresting_username.purple.core.t3.T3Commands
import io.github.first_uninteresting_username.purple.core.t3.T3Details
import io.github.first_uninteresting_username.purple.core.t3.T3Exception
import io.github.first_uninteresting_username.purple.core.t3.T3Json
import io.github.first_uninteresting_username.purple.core.t3.T3Failure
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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** What the T3 tools need from the app: the paired server's state and actions (T3Live + REST). */
interface T3Access {
    suspend fun shell(): T3Shell
    /** The raw transcript: messages, approvals, questions, checkpoints. */
    suspend fun transcript(threadId: String): JsonObject
    suspend fun launchThread(projectId: String, title: String, text: String, defaults: ThreadDefaults): String
    suspend fun sendMessage(threadId: String, text: String)
    /** A [T3Commands] payload. */
    suspend fun dispatch(command: JsonObject)
    /** `server.getConfig`: providers and their models. */
    suspend fun serverConfig(): JsonObject
    /** Tell the user when this thread finishes or needs an answer (this session). */
    fun watch(threadId: String)
}

/**
 * Voice tools for the user's T3 Code server (PLAN.md "T3 Code"). Reads are silent; everything that
 * changes a thread goes through the confirmation gate and needs an unlocked phone. [onReply] shows a
 * thread's latest reply (or what it asks) as a sheet card while the model speaks a short summary.
 */
class T3Tools(private val t3: T3Access, private val onReply: (threadTitle: String, text: String) -> Unit = { _, _ -> }) {
    private fun spec(name: String, description: String, params: JsonObject, sideEffect: SideEffect = SideEffect.None, confirm: ((JsonObject) -> String)? = null) = ToolSpec(
        name = name, description = description, parameters = params,
        behavior = ToolBehavior.NonBlocking, sideEffect = sideEffect,
        lockScreenAllowed = sideEffect == SideEffect.None,
        scheduling = ResultScheduling.WhenIdle, confirmSummary = confirm,
    )

    private val threadParam = "thread" to ToolSchema.string("Thread title (or part of it), or its id from t3_list_threads.")

    val listThreads: Tool = tool(
        spec(
            "t3_list_threads",
            "List the user's T3 Code coding-agent threads (newest first) with their id, status (working, " +
                "waiting for the user's answer, done, failed), branch and pull requests. Optionally only one project.",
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
                        put("id", t.id)
                        put("title", t.title)
                        put("project", shell.projects.firstOrNull { it.id == t.projectId }?.title ?: "")
                        put("status", spoken(t))
                        t.branch?.let { put("branch", it) }
                        if (t.pullRequests.isNotEmpty()) put("pull_requests", t.pullRequests.joinToString())
                    })
                }
            }
            if (threads.any { it.needsAnswer }) put("note", "Read a waiting thread to hear its question or approval, then answer it with t3_answer.")
        })
    }

    val readThread: Tool = tool(
        spec(
            "t3_read_thread",
            "Read a T3 Code thread: status, branch, worktree, pull requests, files changed, recent messages and, " +
                "when it waits for the user, the approval or questions. Speak a one or two sentence summary; the " +
                "latest reply is shown on screen.",
            ToolSchema.obj(mapOf(
                threadParam,
                "messages" to ToolSchema.integer("How many recent messages (default 1 = the latest reply, max 10)."),
            ), required = listOf("thread")),
        ),
    ) { args ->
        val shell = t3.shell()
        val name = args.string("thread") ?: return@tool missing("thread")
        val thread = resolveThread(shell, name) ?: return@tool noThread(shell, name)
        t3.watch(thread.id)
        val transcript = t3.transcript(thread.id)
        val messages = T3Json.messages(transcript)
        val count = (args.string("messages")?.toIntOrNull() ?: 1).coerceIn(1, 10)
        val recent = messages.takeLast(count)
        val pending = if (thread.needsAnswer) T3Details.pendingRequest(transcript, thread.pendingRequestId) else null
        val reply = messages.lastOrNull { !it.fromUser }?.text
        when {
            pending != null -> onReply(thread.title, describe(pending))
            reply != null -> onReply(thread.title, reply)
        }
        val budget = MAX_REPLY_CHARS / recent.size.coerceAtLeast(1)
        val files = T3Details.changedFiles(transcript)
        ToolResult.Ok(buildJsonObject {
            put("id", thread.id)
            put("title", thread.title)
            put("status", spoken(thread))
            thread.branch?.let { put("branch", it) }
            thread.worktreePath?.let { put("worktree", it) }
            if (thread.pullRequests.isNotEmpty()) put("pull_requests", thread.pullRequests.joinToString())
            thread.modelSelection?.let { put("model", (it["model"] as? JsonPrimitive)?.content ?: "") }
            thread.runtimeMode?.let { put("runtime_mode", it) }
            if (files.isNotEmpty()) {
                put("files_changed", files.take(15).joinToString { "${it.path} (+${it.additions} −${it.deletions})" } +
                    if (files.size > 15) " and ${files.size - 15} more" else "")
            }
            put("latest_reply", reply?.let { if (it.length > budget) it.take(budget) + "…" else it } ?: "(no reply yet)")
            if (count > 1) {
                putJsonArray("recent_messages") {
                    recent.forEach { m ->
                        add(buildJsonObject {
                            put("from", if (m.fromUser) "user" else "agent")
                            put("text", if (m.text.length > budget) m.text.take(budget) + "…" else m.text)
                        })
                    }
                }
            }
            pending?.let { put("waiting_for", describe(it)) }
            put("note", if (pending != null) "Tell the user what it asks; answer with t3_answer once they decide."
                else "Summarize briefly in speech; the full reply is on screen. You'll hear when it changes.")
        })
    }

    val sendMessage: Tool = tool(
        spec(
            "t3_send_message",
            "Send a message to an existing T3 Code thread (a busy thread gets it as its next turn). Asks the user first.",
            ToolSchema.obj(mapOf(
                threadParam,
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

    val answer: Tool = tool(
        spec(
            "t3_answer",
            "Answer a T3 Code thread that is waiting for the user: approve or decline what it asks to do " +
                "(decision), or answer its questions (answers, in question order). Read the thread first so the " +
                "user knows what they answer. Asks the user first.",
            ToolSchema.obj(mapOf(
                threadParam,
                "decision" to ToolSchema.string("For an approval: accept, acceptForSession, acceptAlways, decline or cancel.", PendingRequest.DECISIONS),
                "answers" to ToolSchema.array(
                    "For questions: one answer per question, in order (an option's label, or the user's own words; " +
                        "several choices for a multi-select question separated by ' | ').",
                    ToolSchema.string("answer"),
                ),
                "feedback" to ToolSchema.string("Optional: what the agent should do instead, with a decline."),
            ), required = listOf("thread")),
            sideEffect = SideEffect.Sends,
            confirm = { a ->
                val what = a.string("decision")?.let { decisionLabel(it) } ?: a.strings("answers").joinToString("; ").ifEmpty { "answer" }
                "Answer the T3 thread “${a.string("thread").orEmpty()}”: $what?"
            },
        ),
    ) { args ->
        val shell = t3.shell()
        val name = args.string("thread") ?: return@tool missing("thread")
        val thread = resolveThread(shell, name) ?: return@tool noThread(shell, name)
        if (!thread.needsAnswer) return@tool ToolResult.Error("“${thread.title}” isn't waiting for an answer (${spoken(thread)}).")
        val pending = T3Details.pendingRequest(t3.transcript(thread.id), thread.pendingRequestId)
            ?: return@tool ToolResult.Error("Couldn't read what “${thread.title}” is asking; the user can answer in T3 Code.")
        val command = when (pending) {
            is PendingRequest.Approval -> {
                val decision = args.string("decision") ?: return@tool ToolResult.Error("This is an approval: pass a decision (${PendingRequest.DECISIONS.joinToString()}).")
                if (decision !in PendingRequest.DECISIONS) return@tool ToolResult.Error("Unknown decision '$decision'.")
                T3Commands.approve(thread.id, pending.requestId, decision, args.string("feedback"))
            }
            is PendingRequest.Questions -> {
                val given = args.strings("answers")
                if (given.size != pending.questions.size) {
                    return@tool ToolResult.Error("It asks ${pending.questions.size} question(s); pass one answer per question, in order: " +
                        pending.questions.joinToString(" / ") { it.question })
                }
                val answers = pending.questions.zip(given).associate { (q, a) ->
                    val parts = if (q.multiSelect) a.split('|').map { it.trim() }.filter { it.isNotEmpty() } else listOf(a)
                    q.id to parts.map { part -> q.options.firstOrNull { it.first.equals(part, ignoreCase = true) }?.second ?: part }
                }
                T3Commands.answer(thread.id, pending.requestId, answers, pending.questions.filter { it.multiSelect }.map { it.id }.toSet())
            }
        }
        t3.dispatch(command)
        t3.watch(thread.id)
        ToolResult.Ok(buildJsonObject { put("answered", thread.title); put("note", "The thread continues; you'll hear when it changes.") })
    }

    val stopThread: Tool = tool(
        spec(
            "t3_stop_thread",
            "Stop a T3 Code thread that is working (its current run and the tasks it started). Asks the user first.",
            ToolSchema.obj(mapOf(threadParam), required = listOf("thread")),
            sideEffect = SideEffect.Sends,
            confirm = { a -> "Stop the T3 thread “${a.string("thread").orEmpty()}”?" },
        ),
    ) { args ->
        val shell = t3.shell()
        val name = args.string("thread") ?: return@tool missing("thread")
        val thread = resolveThread(shell, name) ?: return@tool noThread(shell, name)
        t3.dispatch(T3Commands.stop(thread.id))
        ToolResult.Ok(buildJsonObject { put("stopped", thread.title) })
    }

    val archiveThread: Tool = tool(
        spec(
            "t3_archive_thread",
            "Archive a T3 Code thread (hidden from the list, kept in T3 Code's archive). Asks the user first.",
            ToolSchema.obj(mapOf(threadParam), required = listOf("thread")),
            sideEffect = SideEffect.Sends,
            confirm = { a -> "Archive the T3 thread “${a.string("thread").orEmpty()}”?" },
        ),
    ) { args ->
        val shell = t3.shell()
        val name = args.string("thread") ?: return@tool missing("thread")
        val thread = resolveThread(shell, name) ?: return@tool noThread(shell, name)
        t3.dispatch(T3Commands.archive(thread.id))
        ToolResult.Ok(buildJsonObject { put("archived", thread.title) })
    }

    val deleteThread: Tool = tool(
        spec(
            "t3_delete_thread",
            "Delete a T3 Code thread for good. Only when the user clearly asks to delete (not archive). Asks the user first.",
            ToolSchema.obj(mapOf(threadParam), required = listOf("thread")),
            sideEffect = SideEffect.Deletes,
            confirm = { a -> "Delete the T3 thread “${a.string("thread").orEmpty()}” for good?" },
        ),
    ) { args ->
        val shell = t3.shell()
        val name = args.string("thread") ?: return@tool missing("thread")
        val thread = resolveThread(shell, name) ?: return@tool noThread(shell, name)
        t3.dispatch(T3Commands.delete(thread.id))
        ToolResult.Ok(buildJsonObject { put("deleted", thread.title) })
    }

    val listModels: Tool = tool(
        spec(
            "t3_list_models",
            "List the models T3 Code can run new threads on, by provider, with their effort levels and which is the default.",
            ToolSchema.obj(emptyMap()),
        ),
    ) { _ ->
        val models = T3Details.models(t3.serverConfig())
        ToolResult.Ok(buildJsonObject {
            putJsonArray("models") {
                models.forEach { m ->
                    add(buildJsonObject {
                        put("name", m.name)
                        put("provider", m.provider)
                        if (m.isDefault) put("default", true)
                        if (m.effortChoices.isNotEmpty()) put("effort_levels", m.effortChoices.joinToString { it.second })
                    })
                }
            }
            put("runtime_modes", T3Commands.RUNTIME_MODES.joinToString())
        })
    }

    val startThread: Tool = tool(
        spec(
            "t3_start_thread",
            "Start a new T3 Code thread in a project with the user's request as its first message. Model, effort, " +
                "runtime mode, plan mode and a new git worktree are optional; left out, it runs like the user's " +
                "recent threads in the project folder. Asks the user first.",
            ToolSchema.obj(mapOf(
                "project" to ToolSchema.string("Project name."),
                "message" to ToolSchema.string("What the coding agent should do, in the user's words."),
                "model" to ToolSchema.string("Optional model by name (see t3_list_models), e.g. \"Opus 5.5\"."),
                "effort" to ToolSchema.string("Optional reasoning effort level of that model, e.g. high."),
                "runtime_mode" to ToolSchema.string("Optional: how freely the agent may act.", T3Commands.RUNTIME_MODES),
                "plan_first" to ToolSchema.boolean("Optional: plan mode, the agent proposes a plan before changing anything."),
                "worktree" to ToolSchema.boolean("Optional: work in a new git worktree instead of the project folder."),
                "base_branch" to ToolSchema.string("With worktree: the branch or ref to start from (default: the current one)."),
                "branch" to ToolSchema.string("With worktree: name for the new branch."),
                "from_origin" to ToolSchema.boolean("With worktree: start from the remote's version of the base branch."),
            ), required = listOf("project", "message")),
            sideEffect = SideEffect.Creates,
            confirm = { a ->
                val extras = listOfNotNull(
                    a.string("model"), a.string("effort")?.let { "$it effort" }, a.string("runtime_mode"),
                    "plan first".takeIf { a.bool("plan_first") == true },
                    "new worktree${a.string("branch")?.let { " on $it" } ?: ""}".takeIf { a.bool("worktree") == true },
                )
                "Start a T3 thread in “${a.string("project").orEmpty()}”${if (extras.isEmpty()) "" else " (${extras.joinToString()})"}: “${a.string("message").orEmpty()}”?"
            },
        ),
    ) { args ->
        val shell = t3.shell()
        val name = args.string("project") ?: return@tool missing("project")
        val text = args.string("message") ?: return@tool missing("message")
        val project = resolveProject(shell, name) ?: return@tool noProject(shell, name)
        val copied = T3Orchestration.defaultsFor(shell, project.id)
        val selection = when (val r = chooseModel(copied?.modelSelection, args.string("model"), args.string("effort"))) {
            is Choice.Picked -> r.selection
            is Choice.Failed -> return@tool r.error
        } ?: return@tool ToolResult.Error("T3 Code has no model to copy for a new thread yet; name one (t3_list_models) or start the first thread in T3 Code.")
        val mode = args.string("runtime_mode")?.also { if (it !in T3Commands.RUNTIME_MODES) return@tool ToolResult.Error("Unknown runtime mode '$it'.") }
            ?: copied?.runtimeMode ?: "approval-required"
        val workspace = if (args.bool("worktree") == true) {
            T3Commands.worktree(args.string("base_branch") ?: "HEAD", args.string("branch"), args.bool("from_origin") == true)
        } else T3Commands.ROOT
        val title = T3Orchestration.titleFor(text)
        val id = t3.launchThread(project.id, title, text, ThreadDefaults(selection, mode, if (args.bool("plan_first") == true) "plan" else "default", workspace))
        t3.watch(id)
        ToolResult.Ok(buildJsonObject {
            put("started", title)
            put("project", project.title)
            put("model", (selection["model"] as? JsonPrimitive)?.content ?: "")
            put("runtime_mode", mode)
        })
    }

    val configureThread: Tool = tool(
        spec(
            "t3_configure_thread",
            "Change an existing T3 Code thread's model, effort, runtime mode or plan mode for its next turns. Asks the user first.",
            ToolSchema.obj(mapOf(
                threadParam,
                "model" to ToolSchema.string("Optional new model by name (see t3_list_models)."),
                "effort" to ToolSchema.string("Optional new reasoning effort level."),
                "runtime_mode" to ToolSchema.string("Optional new runtime mode.", T3Commands.RUNTIME_MODES),
                "plan_mode" to ToolSchema.boolean("Optional: true = plan mode, false = normal."),
            ), required = listOf("thread")),
            sideEffect = SideEffect.Sends,
            confirm = { a ->
                val what = listOfNotNull(a.string("model"), a.string("effort")?.let { "$it effort" }, a.string("runtime_mode"),
                    a.bool("plan_mode")?.let { if (it) "plan mode" else "normal mode" })
                "Change the T3 thread “${a.string("thread").orEmpty()}” to ${what.joinToString().ifEmpty { "…" }}?"
            },
        ),
    ) { args ->
        val shell = t3.shell()
        val name = args.string("thread") ?: return@tool missing("thread")
        val thread = resolveThread(shell, name) ?: return@tool noThread(shell, name)
        val commands = mutableListOf<JsonObject>()
        if (args.string("model") != null || args.string("effort") != null) {
            when (val r = chooseModel(thread.modelSelection, args.string("model"), args.string("effort"))) {
                is Choice.Picked -> r.selection?.let { commands += T3Commands.setModel(thread.id, it) }
                is Choice.Failed -> return@tool r.error
            }
        }
        args.string("runtime_mode")?.let {
            if (it !in T3Commands.RUNTIME_MODES) return@tool ToolResult.Error("Unknown runtime mode '$it'.")
            commands += T3Commands.setRuntimeMode(thread.id, it)
        }
        args.bool("plan_mode")?.let { commands += T3Commands.setInteractionMode(thread.id, it) }
        if (commands.isEmpty()) return@tool ToolResult.Error("Nothing to change: pass model, effort, runtime_mode or plan_mode.")
        commands.forEach { t3.dispatch(it) }
        ToolResult.Ok(buildJsonObject { put("changed", thread.title); put("note", "Applies from the thread's next turn.") })
    }

    private sealed interface Choice {
        data class Picked(val selection: JsonObject?) : Choice
        data class Failed(val error: ToolResult.Error) : Choice
    }

    /** A model selection from a spoken model and/or effort; [current] is kept when neither is given. */
    private suspend fun chooseModel(current: JsonObject?, modelName: String?, effortName: String?): Choice {
        if (modelName == null && effortName == null) return Choice.Picked(current)
        val models = T3Details.models(t3.serverConfig())
        val model = if (modelName != null) {
            T3Details.findModel(models, modelName)
                ?: return Choice.Failed(ToolResult.Error("No T3 model matches “$modelName”. Models: " + models.joinToString { it.name }))
        } else {
            val slug = (current?.get("model") as? JsonPrimitive)?.content
            val instance = (current?.get("instanceId") as? JsonPrimitive)?.content
            models.firstOrNull { it.slug == slug && it.instanceId == instance } ?: models.firstOrNull { it.slug == slug }
                ?: return Choice.Failed(ToolResult.Error("Couldn't find the current model's effort levels; name the model too."))
        }
        val effort = effortName?.let { e ->
            if (model.effortChoices.isEmpty()) return Choice.Failed(ToolResult.Error("${model.name} has no effort setting."))
            T3Details.findEffort(model, e)
                ?: return Choice.Failed(ToolResult.Error("${model.name} effort levels: " + model.effortChoices.joinToString { it.second }))
        }
        val optionId = model.effortOptionId
        return Choice.Picked(
            if (modelName == null && current != null && effort != null && optionId != null) T3Details.withOption(current, optionId, effort)
            else T3Details.modelSelection(model, effort),
        )
    }

    val all: List<Tool> = listOf(
        listThreads, readThread, sendMessage, answer, startThread, configureThread, stopThread, archiveThread, deleteThread, listModels,
    )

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

    private fun decisionLabel(d: String) = when (d) {
        "accept" -> "approve"
        "acceptForSession" -> "approve for this session"
        "acceptAlways" -> "always approve"
        "decline" -> "decline"
        "cancel" -> "cancel the turn"
        else -> d
    }

    /** What a waiting thread asks, for the card and the model. */
    private fun describe(p: PendingRequest): String = when (p) {
        is PendingRequest.Approval -> buildString {
            append("Approval needed (").append(p.kind).append(")")
            p.prompt?.let { append(": ").append(it.take(1500)) }
            p.reason?.let { append("\nReason: ").append(it.take(500)) }
            if (p.options.isNotEmpty()) append("\nOptions: ").append(p.options.joinToString { "${it.second} (${it.first})" })
        }
        is PendingRequest.Questions -> p.questions.mapIndexed { i, q ->
            "${i + 1}. ${q.question}" + (if (q.options.isNotEmpty()) " Options: " + q.options.joinToString { it.first } else "") +
                (if (q.multiSelect) " (several allowed)" else "")
        }.joinToString("\n")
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
            threads.firstOrNull { it.id == name.trim() }?.let { return it }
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
private fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.content?.lowercase()?.toBooleanStrictOrNull()
private fun JsonObject.strings(key: String): List<String> = when (val v = this[key]) {
    is JsonArray -> v.mapNotNull { (it as? JsonPrimitive)?.content?.trim()?.takeIf(String::isNotEmpty) }
    is JsonPrimitive -> listOfNotNull(v.content.trim().takeIf(String::isNotEmpty))
    else -> emptyList()
}
