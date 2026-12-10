package io.github.first_uninteresting_username.purple.core.tools.notify

import io.github.first_uninteresting_username.purple.core.tools.ResultScheduling
import io.github.first_uninteresting_username.purple.core.tools.SideEffect
import io.github.first_uninteresting_username.purple.core.tools.Tool
import io.github.first_uninteresting_username.purple.core.tools.ToolBehavior
import io.github.first_uninteresting_username.purple.core.tools.ToolResult
import io.github.first_uninteresting_username.purple.core.tools.ToolSchema
import io.github.first_uninteresting_username.purple.core.tools.ToolSpec
import io.github.first_uninteresting_username.purple.core.tools.device.MediaAction
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A notification from any app: still shown ([active]) or removed recently. */
data class NotificationItem(
    val app: String,
    val packageName: String,
    val title: String?,
    val text: String?,
    val postedAtMs: Long,
    val active: Boolean,
    /** Messaging-style lines ("Ana: running late"), newest last. */
    val lines: List<String> = emptyList(),
)

/** A media session of another app (what's playing). */
data class MediaInfo(
    val app: String,
    val packageName: String,
    val title: String?,
    val artist: String?,
    val album: String?,
    val playing: Boolean,
    val positionMs: Long? = null,
    val durationMs: Long? = null,
)

/** Purple's notification listener, as the tools see it (implemented in :app). */
interface NotificationAccess {
    /** The user allowed notification access. */
    val granted: Boolean
    /** Active notifications plus recently removed ones, any order. */
    fun notifications(): List<NotificationItem>
    fun mediaSessions(): List<MediaInfo>
    /** Sends [action] to [packageName]'s media session; false when it has none. */
    fun control(packageName: String, action: MediaAction): Boolean
}

/**
 * Notification access (PLAN.md "Notifications"): read every app's notifications (personal: needs
 * an unlocked phone) and see what's playing (allowed on the lock screen, like media keys).
 * Nothing is read until the model calls a tool.
 */
class NotificationTools(private val access: NotificationAccess, private val now: () -> Long = System::currentTimeMillis) {
    val readNotifications: Tool = tool(
        ToolSpec(
            name = "read_notifications",
            description = "Read the user's notifications from all apps (messages, mail, reminders…), newest first: the ones " +
                "still shown and ones removed in the last day. Optionally only one app. Summarize; don't read out codes " +
                "or long texts unless asked.",
            parameters = ToolSchema.obj(mapOf(
                "app" to ToolSchema.string("Optional app name, e.g. Signal."),
                "limit" to ToolSchema.integer("Most notifications to return (default 20)."),
            )),
            behavior = ToolBehavior.Blocking, sideEffect = SideEffect.None, lockScreenAllowed = false,
            scheduling = ResultScheduling.WhenIdle,
        ),
    ) { a ->
        if (!access.granted) return@tool noAccess()
        val limit = a.str("limit")?.toDoubleOrNull()?.toInt()?.coerceIn(1, 50) ?: 20
        val all = access.notifications()
        val app = a.str("app")
        val chosen = if (app == null) all else {
            val q = app.lowercase()
            all.filter { it.app.lowercase() == q }.ifEmpty { all.filter { q in it.app.lowercase() || q in it.packageName.lowercase() } }
        }
        if (chosen.isEmpty()) {
            return@tool ToolResult.Ok(buildJsonObject { put("notifications", JsonArray(emptyList())); put("note", if (app == null) "No notifications." else "No notifications from “$app”.") })
        }
        val t = now()
        ToolResult.Ok(buildJsonObject {
            put("notifications", JsonArray(chosen.sortedByDescending { it.postedAtMs }.take(limit).map { n ->
                buildJsonObject {
                    put("app", n.app)
                    n.title?.let { put("title", it.take(200)) }
                    n.text?.let { put("text", it.take(400)) }
                    if (n.lines.isNotEmpty()) put("messages", JsonArray(n.lines.takeLast(6).map { JsonPrimitive(it.take(300)) }))
                    put("when", ago(t - n.postedAtMs))
                    if (!n.active) put("removed", true)
                }
            }))
        })
    }

    val nowPlaying: Tool = tool(
        ToolSpec(
            name = "now_playing",
            description = "What's playing or paused in media apps (song, artist, album, app, playing or paused).",
            parameters = ToolSchema.obj(emptyMap()),
            behavior = ToolBehavior.Blocking, sideEffect = SideEffect.None, lockScreenAllowed = true,
            scheduling = ResultScheduling.WhenIdle,
        ),
    ) { _ ->
        if (!access.granted) return@tool noAccess()
        val sessions = access.mediaSessions()
        if (sessions.isEmpty()) return@tool ToolResult.Ok(buildJsonObject { put("note", "No app is playing or paused media.") })
        ToolResult.Ok(buildJsonObject {
            put("media", JsonArray(sessions.sortedByDescending { it.playing }.map { m ->
                buildJsonObject {
                    put("app", m.app)
                    put("state", if (m.playing) "playing" else "paused")
                    m.title?.let { put("title", it) }
                    m.artist?.let { put("artist", it) }
                    m.album?.let { put("album", it) }
                    if (m.positionMs != null && m.durationMs != null && m.durationMs > 0) put("progress", "${clock(m.positionMs)} of ${clock(m.durationMs)}")
                }
            }))
        })
    }

    val all: List<Tool> = listOf(readNotifications, nowPlaying)

    /**
     * media_control through media sessions: [app] (spoken name) or else the one playing, else the
     * most recent. Null = no notification access (use media keys instead).
     */
    fun controlMedia(action: MediaAction, app: String?): ToolResult? {
        if (!access.granted) return if (app == null) null else noAccess()
        val sessions = access.mediaSessions()
        val target = if (app != null) {
            val q = app.lowercase()
            sessions.firstOrNull { it.app.lowercase() == q } ?: sessions.firstOrNull { q in it.app.lowercase() || q in it.packageName.lowercase() }
                ?: return ToolResult.Error("“$app” has no media to control. It has to play something first.")
        } else {
            sessions.firstOrNull { it.playing } ?: sessions.firstOrNull() ?: return null
        }
        if (!access.control(target.packageName, action)) return ToolResult.Error("${target.app} didn't accept that.")
        return ToolResult.Ok(buildJsonObject { put("done", action.wire); put("app", target.app) })
    }

    private fun noAccess() = ToolResult.Error(
        "Purple has no notification access. The user can allow it in Purple's settings (Notification access); " +
            "sideloaded apps first need App info → ⋮ → Allow restricted settings.",
    )

    private fun tool(spec: ToolSpec, body: suspend (JsonObject) -> ToolResult): Tool = object : Tool {
        override val spec = spec
        override suspend fun invoke(args: JsonObject) = body(args)
    }

    companion object {
        fun ago(ms: Long): String {
            val min = (ms / 60_000).coerceAtLeast(0)
            return when {
                min < 1 -> "just now"
                min < 60 -> "$min min ago"
                min < 24 * 60 -> "${min / 60} h ago"
                else -> "${min / (24 * 60)} days ago"
            }
        }

        fun clock(ms: Long): String {
            val s = ms / 1000
            return "%d:%02d".format(s / 60, s % 60)
        }
    }
}

private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.content?.trim()?.takeIf { it.isNotEmpty() }
