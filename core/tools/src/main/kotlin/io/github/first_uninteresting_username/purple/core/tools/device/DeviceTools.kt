package io.github.first_uninteresting_username.purple.core.tools.device

import io.github.first_uninteresting_username.purple.core.tools.ResultScheduling
import io.github.first_uninteresting_username.purple.core.tools.SideEffect
import io.github.first_uninteresting_username.purple.core.tools.Tool
import io.github.first_uninteresting_username.purple.core.tools.ToolBehavior
import io.github.first_uninteresting_username.purple.core.tools.ToolResult
import io.github.first_uninteresting_username.purple.core.tools.ToolSchema
import io.github.first_uninteresting_username.purple.core.tools.ToolSpec
import java.time.Duration
import java.time.LocalDateTime
import java.time.ZonedDateTime
import java.time.format.DateTimeParseException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

data class AppEntry(val label: String, val packageName: String)

/** Android intents behind the device tools (implemented in :app). Each returns false if nothing handled it. */
interface DeviceActions {
    fun now(): ZonedDateTime
    fun setTimer(seconds: Int, label: String?): Boolean
    fun setAlarm(hour: Int, minute: Int, label: String?): Boolean
    /** Prefilled event in the calendar app (the user saves it there). */
    fun addCalendarReminder(title: String, at: ZonedDateTime): Boolean
    fun launcherApps(): List<AppEntry>
    fun openApp(packageName: String): Boolean
    fun openUrl(url: String): Boolean
    /** `geo:` intent: any maps app (no Google Maps dependency, GrapheneOS). */
    fun navigate(destination: String): Boolean
    /** Puts plain text on the clipboard (writing only; Purple never reads it). */
    fun copyToClipboard(text: String): Boolean
}

/**
 * Device actions part 1 (PLAN.md "Actions & tools"): timers, alarms, reminders; apps, links, maps.
 * Timers and alarms work on the lock screen and don't ask first (the user just said it, and they're
 * easy to undo); reminders and anything that opens another app need an unlocked phone.
 * `copy_to_clipboard` works locked and never asks: it only writes what the model already said.
 */
class DeviceTools(private val device: DeviceActions) {
    private fun spec(name: String, description: String, params: JsonObject, lock: Boolean, sideEffect: SideEffect = SideEffect.None) = ToolSpec(
        name = name, description = description, parameters = params, behavior = ToolBehavior.Blocking,
        sideEffect = sideEffect, lockScreenAllowed = lock, scheduling = ResultScheduling.WhenIdle,
    )

    val setTimer = tool(spec(
        "set_timer", "Start a countdown timer.",
        ToolSchema.obj(mapOf(
            "seconds" to ToolSchema.integer("Length in seconds (e.g. 600 for 10 minutes)."),
            "label" to ToolSchema.string("Optional label, e.g. \"pasta\"."),
        ), required = listOf("seconds")),
        lock = true,
    )) { a ->
        val s = a.str("seconds")?.toDoubleOrNull()?.toInt() ?: return@tool missing("seconds")
        if (s !in 1..86_400) return@tool ToolResult.Error("Timers can be 1 second to 24 hours.")
        if (!device.setTimer(s, a.str("label"))) return@tool noApp("timer")
        ok("timer_set", spokenDuration(s))
    }

    val setAlarm = tool(spec(
        "set_alarm", "Set an alarm at a time of day (24-hour clock).",
        ToolSchema.obj(mapOf(
            "time" to ToolSchema.string("HH:MM, 24-hour."),
            "label" to ToolSchema.string("Optional label."),
        ), required = listOf("time")),
        lock = true,
    )) { a ->
        val (h, m) = parseTime(a.str("time")) ?: return@tool ToolResult.Error("Give the time as HH:MM (24-hour).")
        if (!device.setAlarm(h, m, a.str("label"))) return@tool noApp("alarm")
        ok("alarm_set", "%02d:%02d".format(h, m))
    }

    val setReminder = tool(spec(
        "set_reminder",
        "Remind the user of something at a date and time. Within the next 24 hours this sets a labelled alarm; " +
            "later ones open the calendar with the event prefilled for the user to save.",
        ToolSchema.obj(mapOf(
            "what" to ToolSchema.string("What to remind about."),
            "at" to ToolSchema.string("Local date-time, ISO 8601 (YYYY-MM-DDTHH:MM)."),
        ), required = listOf("what", "at")),
        lock = false, sideEffect = SideEffect.Creates,
    )) { a ->
        val what = a.str("what") ?: return@tool missing("what")
        val at = a.str("at")?.let { parseDateTime(it) } ?: return@tool ToolResult.Error("Give 'at' as YYYY-MM-DDTHH:MM.")
        val now = device.now()
        when (reminderRoute(now, at)) {
            ReminderRoute.Past -> ToolResult.Error("That time has already passed.")
            ReminderRoute.Alarm -> if (device.setAlarm(at.hour, at.minute, "Reminder: $what")) ok("alarm_set", "%02d:%02d".format(at.hour, at.minute)) else noApp("alarm")
            ReminderRoute.Calendar -> if (device.addCalendarReminder(what, at)) ok("calendar_opened", "the calendar app is open with the event; the user saves it there") else noApp("calendar")
        }
    }

    val openApp = tool(spec(
        "open_app", "Open an installed app by name.",
        ToolSchema.obj(mapOf("name" to ToolSchema.string("The app's name.")), required = listOf("name")),
        lock = false,
    )) { a ->
        val name = a.str("name") ?: return@tool missing("name")
        val apps = device.launcherApps()
        val app = matchApp(apps, name) ?: return@tool ToolResult.Error("No single installed app is called “$name”.")
        if (!device.openApp(app.packageName)) return@tool ToolResult.Error("${app.label} couldn't be opened.")
        ok("opened", app.label)
    }

    val openUrl = tool(spec(
        "open_url", "Open a web link in the browser.",
        ToolSchema.obj(mapOf("url" to ToolSchema.string("https:// link.")), required = listOf("url")),
        lock = false,
    )) { a ->
        val raw = a.str("url") ?: return@tool missing("url")
        val url = if (raw.startsWith("http://") || raw.startsWith("https://")) raw else "https://$raw"
        if (!url.matches(Regex("https?://[^\\s/]+\\.[^\\s]+"))) return@tool ToolResult.Error("That doesn't look like a web address.")
        if (!device.openUrl(url)) return@tool noApp("browser")
        ok("opened", url)
    }

    val navigate = tool(spec(
        "navigate", "Show a place or route in the maps app.",
        ToolSchema.obj(mapOf("destination" to ToolSchema.string("Address or place name.")), required = listOf("destination")),
        lock = false,
    )) { a ->
        val dest = a.str("destination") ?: return@tool missing("destination")
        if (!device.navigate(dest)) return@tool noApp("maps")
        ok("maps_opened", dest)
    }

    val copyToClipboard = tool(spec(
        "copy_to_clipboard",
        "Copy text to the phone's clipboard so the user can paste it, e.g. \"copy that answer\", a number or a link. " +
            "Pass exactly the text to paste, without extra words.",
        ToolSchema.obj(mapOf("text" to ToolSchema.string("The exact text to copy.")), required = listOf("text")),
        lock = true,
    )) { a ->
        val text = (a["text"] as? JsonPrimitive)?.content ?: return@tool missing("text")
        if (text.isBlank()) return@tool missing("text")
        if (text.length > MAX_CLIP) return@tool ToolResult.Error("That's too long to copy (over ${MAX_CLIP / 1000}k characters).")
        if (!device.copyToClipboard(text)) return@tool ToolResult.Error("The clipboard isn't available right now.")
        ok("copied", "${text.length} characters")
    }

    val all: List<Tool> = listOf(setTimer, setAlarm, setReminder, openApp, openUrl, navigate, copyToClipboard)

    enum class ReminderRoute { Past, Alarm, Calendar }

    companion object {
        const val MAX_CLIP = 100_000

        fun reminderRoute(now: ZonedDateTime, at: ZonedDateTime): ReminderRoute = when {
            !at.isAfter(now) -> ReminderRoute.Past
            Duration.between(now, at) <= Duration.ofHours(24) -> ReminderRoute.Alarm
            else -> ReminderRoute.Calendar
        }

        fun parseTime(s: String?): Pair<Int, Int>? {
            val m = Regex("^(\\d{1,2})[:.](\\d{2})$").find(s?.trim() ?: return null) ?: return null
            val h = m.groupValues[1].toInt(); val min = m.groupValues[2].toInt()
            return if (h in 0..23 && min in 0..59) h to min else null
        }

        /** Best app match: exact label, then label starting with the name, then containing it; only if unique. */
        fun matchApp(apps: List<AppEntry>, name: String): AppEntry? {
            val q = name.trim().lowercase()
            if (q.isEmpty()) return null
            for (pred in listOf<(String) -> Boolean>({ it == q }, { it.startsWith(q) }, { q in it })) {
                val hits = apps.filter { pred(it.label.lowercase()) }.distinctBy { it.packageName }
                if (hits.size == 1) return hits[0]
                if (hits.size > 1) return null
            }
            return null
        }

        fun spokenDuration(seconds: Int): String {
            val h = seconds / 3600; val m = seconds % 3600 / 60; val s = seconds % 60
            return listOfNotNull(
                h.takeIf { it > 0 }?.let { "$it hour" + if (it > 1) "s" else "" },
                m.takeIf { it > 0 }?.let { "$it minute" + if (it > 1) "s" else "" },
                s.takeIf { it > 0 }?.let { "$it second" + if (it > 1) "s" else "" },
            ).joinToString(" ")
        }
    }

    private fun parseDateTime(s: String): ZonedDateTime? = try {
        LocalDateTime.parse(s.trim().removeSuffix("Z").take(16)).atZone(device.now().zone)
    } catch (_: DateTimeParseException) {
        null
    }

    private fun tool(spec: ToolSpec, body: suspend (JsonObject) -> ToolResult): Tool = object : Tool {
        override val spec = spec
        override suspend fun invoke(args: JsonObject) = body(args)
    }

    private fun ok(key: String, value: String) = ToolResult.Ok(buildJsonObject { put(key, value) })
    private fun missing(name: String) = ToolResult.Error("Missing required argument '$name'.")
    private fun noApp(what: String) = ToolResult.Error("No $what app on this phone handled that.")
}

internal fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.content?.trim()?.takeIf { it.isNotEmpty() }
