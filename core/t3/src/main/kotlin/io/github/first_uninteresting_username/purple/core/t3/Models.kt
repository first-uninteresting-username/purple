package io.github.first_uninteresting_username.purple.core.t3

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

/** A paired server: where it is and the bearer token from the pairing exchange (docs/t3code.md). */
data class T3Credentials(
    val origin: String,
    val accessToken: String,
    val expiresAtEpochMs: Long?,
    /** The server's name (`/.well-known/t3/environment` label), for "Paired with nisha". */
    val serverLabel: String? = null,
) {
    override fun toString() = "T3Credentials(origin=$origin, accessToken=<redacted>, expiresAtEpochMs=$expiresAtEpochMs, serverLabel=$serverLabel)"

    fun expired(nowMs: Long) = expiresAtEpochMs != null && nowMs >= expiresAtEpochMs

    /** For the encrypted key store (never logged). */
    fun encode(): String = kotlinx.serialization.json.buildJsonObject {
        put("origin", JsonPrimitive(origin))
        put("accessToken", JsonPrimitive(accessToken))
        expiresAtEpochMs?.let { put("expiresAt", JsonPrimitive(it)) }
        serverLabel?.let { put("serverLabel", JsonPrimitive(it)) }
    }.toString()

    companion object {
        fun decode(s: String): T3Credentials? = runCatching {
            val o = kotlinx.serialization.json.Json.parseToJsonElement(s).jsonObject
            T3Credentials(
                origin = (o["origin"] as JsonPrimitive).content,
                accessToken = (o["accessToken"] as JsonPrimitive).content,
                expiresAtEpochMs = (o["expiresAt"] as? JsonPrimitive)?.content?.toLongOrNull(),
                serverLabel = (o["serverLabel"] as? JsonPrimitive)?.content,
            )
        }.getOrNull()
    }
}

/** `GET /.well-known/t3/environment`. */
data class T3Environment(val label: String, val serverVersion: String?, val protocolVersion: Int?)

data class T3Project(
    val id: String,
    val title: String,
    val workspaceRoot: String,
    /** Passed through to new threads as-is; null = the server's default. */
    val defaultModelSelection: JsonObject?,
)

/** Thread `status` (`idle` or a run status). */
enum class ThreadStatus(val wire: String, val active: Boolean) {
    Idle("idle", false),
    Preparing("preparing", true),
    Queued("queued", true),
    Starting("starting", true),
    Running("running", true),
    Waiting("waiting", true),
    Completed("completed", false),
    Interrupted("interrupted", false),
    Failed("failed", false),
    Cancelled("cancelled", false),
    RolledBack("rolled_back", false),
    Unknown("unknown", false),
    ;

    companion object {
        fun of(wire: String?) = entries.firstOrNull { it.wire == wire } ?: Unknown
    }
}

data class T3Thread(
    val id: String,
    val projectId: String,
    val title: String,
    val status: ThreadStatus,
    /** A blocking question/approval only the user can answer in T3 Code. */
    val needsAnswer: Boolean,
    val lastError: String?,
    val modelSelection: JsonObject?,
    val runtimeMode: String?,
    val updatedAt: String?,
    val archived: Boolean,
    /** The run in progress, for `run.interrupt`; null when idle. */
    val activeRunId: String? = null,
    /** Id of the pending approval/question ([needsAnswer]), for `runtime-request.respond`. */
    val pendingRequestId: String? = null,
    val branch: String? = null,
    val worktreePath: String? = null,
    /** Linked pull request URLs. */
    val pullRequests: List<String> = emptyList(),
)

data class T3Shell(val sequence: Long, val projects: List<T3Project>, val threads: List<T3Thread>) {
    /** Newest first, archived/deleted left out. */
    fun activeThreads(projectId: String? = null) =
        threads.filter { !it.archived && (projectId == null || it.projectId == projectId) }.sortedByDescending { it.updatedAt }

    fun apply(e: ShellEvent): T3Shell = when (e) {
        is ShellEvent.Snapshot -> e.shell
        is ShellEvent.ThreadUpdated -> copy(threads = threads.filter { it.id != e.thread.id } + e.thread)
        is ShellEvent.ThreadRemoved -> copy(threads = threads.filter { it.id != e.threadId })
        is ShellEvent.ProjectUpdated -> copy(projects = projects.filter { it.id != e.project.id } + e.project)
        is ShellEvent.ProjectRemoved -> copy(projects = projects.filter { it.id != e.projectId })
        ShellEvent.Synchronized -> this
    }
}

sealed interface ShellEvent {
    data class Snapshot(val shell: T3Shell) : ShellEvent
    data object Synchronized : ShellEvent
    data class ThreadUpdated(val thread: T3Thread) : ShellEvent
    data class ThreadRemoved(val threadId: String) : ShellEvent
    data class ProjectUpdated(val project: T3Project) : ShellEvent
    data class ProjectRemoved(val projectId: String) : ShellEvent
}

/** A message in a thread's transcript (user or assistant), oldest first. */
data class T3Message(val fromUser: Boolean, val text: String, val completedAt: String?)

/** Parses the server's JSON (only the fields Purple needs; unknown fields are ignored). */
object T3Json {
    fun project(o: JsonObject) = T3Project(
        id = o.str("id")!!,
        title = o.str("title") ?: "",
        workspaceRoot = o.str("workspaceRoot") ?: "",
        defaultModelSelection = o["defaultModelSelection"] as? JsonObject,
    )

    fun thread(o: JsonObject): T3Thread {
        val pending = o["pendingRuntimeRequest"] as? JsonObject
        return T3Thread(
            id = o.str("id")!!,
            projectId = o.str("projectId") ?: "",
            title = o.str("title") ?: "",
            status = ThreadStatus.of(o.str("status")),
            needsAnswer = pending != null && (pending["blocking"] as? JsonPrimitive)?.booleanOrNull != false,
            lastError = o.str("lastError"),
            modelSelection = o["modelSelection"] as? JsonObject,
            runtimeMode = o.str("runtimeMode"),
            updatedAt = o.str("updatedAt"),
            archived = o.str("archivedAt") != null || o.str("deletedAt") != null,
            activeRunId = o.str("activeRunId"),
            pendingRequestId = pending?.str("id"),
            branch = o.str("branch"),
            worktreePath = o.str("worktreePath"),
            pullRequests = (o.arr("pullRequests").mapNotNull { (it as? JsonObject)?.str("url") } +
                listOfNotNull((o["linkedPullRequest"] as? JsonObject)?.str("url"), (o["branchPullRequest"] as? JsonObject)?.str("url"))).distinct(),
        )
    }

    fun shell(snapshot: JsonObject) = T3Shell(
        sequence = (snapshot["snapshotSequence"] as? JsonPrimitive)?.content?.toLongOrNull() ?: 0,
        projects = snapshot.arr("projects").map { project(it.jsonObject) }.filter { (it.id.isNotEmpty()) },
        threads = snapshot.arr("threads").map { thread(it.jsonObject) },
    )

    /** One `subscribeShell` stream item; null for kinds Purple doesn't use. */
    fun shellEvent(v: JsonObject): ShellEvent? = when (v.str("kind")) {
        "snapshot" -> ShellEvent.Snapshot(shell(v["snapshot"]!!.jsonObject))
        "synchronized" -> ShellEvent.Synchronized
        "thread.updated" -> ShellEvent.ThreadUpdated(thread(v["thread"]!!.jsonObject))
        "thread.removed" -> v.str("threadId")?.let { ShellEvent.ThreadRemoved(it) }
        "project.updated" -> ShellEvent.ProjectUpdated(project(v["project"]!!.jsonObject))
        "project.removed" -> v.str("projectId")?.let { ShellEvent.ProjectRemoved(it) }
        else -> null
    }

    /** `GET …/transcript`: user and assistant messages only, oldest first. */
    fun messages(transcript: JsonObject): List<T3Message> = transcript.arr("items").mapNotNull { entry ->
        val item = (entry as? JsonObject)?.get("item") as? JsonObject ?: return@mapNotNull null
        val text = item.str("text")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        when (item.str("type")) {
            "user_message" -> T3Message(fromUser = true, text = text, completedAt = item.str("completedAt"))
            "assistant_message" -> T3Message(fromUser = false, text = text, completedAt = item.str("completedAt"))
            else -> null
        }
    }

    internal fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
    internal fun JsonObject.arr(key: String): List<JsonElement> = (this[key]?.takeIf { it !is JsonNull })?.jsonArray.orEmpty()
}
