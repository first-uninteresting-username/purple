package io.github.first_uninteresting_username.purple.core.tools.device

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
import kotlinx.serialization.json.putJsonArray

data class PhoneNumber(val number: String, val type: String?)
data class Contact(val name: String, val numbers: List<PhoneNumber>)

sealed interface ContactLookup {
    /** READ_CONTACTS refused. */
    data object NoPermission : ContactLookup
    data class Found(val contacts: List<Contact>) : ContactLookup
}

enum class CallOutcome { Calling, DialerOpened, Failed }
enum class MediaAction(val wire: String) { PlayPause("play_pause"), Play("play"), Pause("pause"), Next("next"), Previous("previous"), Stop("stop") }
enum class Panel(val wire: String) { Wifi("wifi"), Internet("internet"), Bluetooth("bluetooth"), Volume("volume"), Nfc("nfc") }
enum class DndOutcome { Done, NeedsAccess, Failed }

/** Android side of [PhoneTools] (implemented in :app). Permissions are asked when first needed. */
interface PhoneActions {
    suspend fun findContacts(query: String): ContactLookup
    /** Calls (asks for CALL_PHONE the first time); falls back to the dialer with the number filled in. */
    suspend fun call(number: String): CallOutcome
    fun draftSms(number: String?, text: String): Boolean
    fun share(text: String, packageName: String?): Boolean
    fun media(action: MediaAction): Boolean
    /** Media volume in percent, or null when [percent] and [delta] are both null (just read). */
    fun volume(percent: Int?, delta: Int?): Int
    fun torch(on: Boolean): Boolean
    fun dnd(on: Boolean): DndOutcome
    fun panel(panel: Panel): Boolean
}

/**
 * Device actions part 2 (PLAN.md "Actions & tools"): contacts, calls, messages, share, media and
 * device settings. GrapheneOS Contact Scopes may hide contacts without an error, so "not found"
 * is said as "not visible to Purple". Calls confirm; message drafts and shares open the other app
 * where the user sends. Media, volume and flashlight work on the lock screen.
 */
class PhoneTools(
    private val phone: PhoneActions,
    /** With notification access, media control goes to an app's media session (see NotificationTools). */
    private val notifications: io.github.first_uninteresting_username.purple.core.tools.notify.NotificationTools? = null,
    private val apps: () -> List<AppEntry> = { emptyList() },
) {
    private fun spec(name: String, description: String, params: JsonObject, lock: Boolean, sideEffect: SideEffect = SideEffect.None, confirm: ((JsonObject) -> String)? = null) = ToolSpec(
        name = name, description = description, parameters = params, behavior = ToolBehavior.Blocking,
        sideEffect = sideEffect, lockScreenAllowed = lock, scheduling = ResultScheduling.WhenIdle, confirmSummary = confirm,
    )

    val findContact = tool(spec(
        "find_contact", "Look up a contact's phone numbers by name.",
        ToolSchema.obj(mapOf("name" to ToolSchema.string("Contact name.")), required = listOf("name")), lock = false,
    )) { a ->
        val name = a.str("name") ?: return@tool missing("name")
        when (val r = phone.findContacts(name)) {
            ContactLookup.NoPermission -> noContacts()
            is ContactLookup.Found -> if (r.contacts.isEmpty()) notVisible(name) else ToolResult.Ok(buildJsonObject {
                putJsonArray("contacts") {
                    r.contacts.take(5).forEach { c ->
                        add(buildJsonObject {
                            put("name", c.name)
                            put("numbers", c.numbers.joinToString { n -> n.number + (n.type?.let { " ($it)" } ?: "") })
                        })
                    }
                }
            })
        }
    }

    val call = tool(spec(
        "call", "Phone a contact (by name) or a number. Asks the user first.",
        ToolSchema.obj(mapOf(
            "who" to ToolSchema.string("Contact name or phone number."),
            "number_type" to ToolSchema.string("Optional: mobile, home, work… when the contact has several."),
        ), required = listOf("who")),
        lock = false, sideEffect = SideEffect.Calls, confirm = { a -> "Call ${a.str("who").orEmpty()}?" },
    )) { a ->
        val who = a.str("who") ?: return@tool missing("who")
        val number = resolveNumber(who, a.str("number_type")) ?: return@tool lastError
        when (phone.call(number.second)) {
            CallOutcome.Calling -> ToolResult.Ok(buildJsonObject { put("calling", number.first) })
            CallOutcome.DialerOpened -> ToolResult.Ok(buildJsonObject { put("dialer_opened", number.first); put("note", "The user taps call in the dialer.") })
            CallOutcome.Failed -> ToolResult.Error("No phone app handled the call.")
        }
    }

    val draftMessage = tool(spec(
        "draft_message", "Open the SMS app with a message ready for a contact or number; the user sends it.",
        ToolSchema.obj(mapOf(
            "to" to ToolSchema.string("Contact name or phone number (optional)."),
            "text" to ToolSchema.string("The message."),
        ), required = listOf("text")),
        lock = false,
    )) { a ->
        val text = a.str("text") ?: return@tool missing("text")
        val to = a.str("to")?.let { resolveNumber(it, null) ?: return@tool lastError }
        if (!phone.draftSms(to?.second, text)) return@tool ToolResult.Error("No messaging app handled that.")
        ToolResult.Ok(buildJsonObject { put("draft_opened", to?.first ?: "new message"); put("note", "The user reviews and sends it.") })
    }

    val shareToApp = tool(spec(
        "share_to_app", "Share text or a link to another app (e.g. Signal); the user picks the chat and sends.",
        ToolSchema.obj(mapOf(
            "text" to ToolSchema.string("What to share."),
            "app" to ToolSchema.string("Optional app name; omit to show the share sheet."),
        ), required = listOf("text")),
        lock = false,
    )) { a ->
        val text = a.str("text") ?: return@tool missing("text")
        val pkg = a.str("app")?.let { name ->
            when (val m = AppMatcher.match(apps(), name)) {
                is AppMatcher.Match.Found -> m.app.packageName
                else -> return@tool AppMatcher.error(name, m)
            }
        }
        if (!phone.share(text, pkg)) return@tool ToolResult.Error("That app can't receive shared text.")
        ToolResult.Ok(buildJsonObject { put("shared", true) })
    }

    val mediaControl = tool(spec(
        "media_control", "Control media: play_pause, play, pause, next, previous, stop. Goes to the app playing (or the " +
            "last one) unless app is given.",
        ToolSchema.obj(mapOf(
            "action" to ToolSchema.string("The action.", enum = MediaAction.entries.map { it.wire }),
            "app" to ToolSchema.string("Optional media app, e.g. Spotify."),
        ), required = listOf("action")),
        lock = true,
    )) { a ->
        val action = MediaAction.entries.firstOrNull { it.wire == a.str("action") } ?: return@tool missing("action")
        notifications?.controlMedia(action, a.str("app"))?.let { return@tool it }
        if (a.str("app") != null && notifications == null) return@tool ToolResult.Error("Purple can only send media keys to the last app that played.")
        if (!phone.media(action)) return@tool ToolResult.Error("Nothing responded to the media key.")
        ToolResult.Ok(buildJsonObject { put("done", action.wire) })
    }

    val setVolume = tool(spec(
        "set_volume", "Set media volume to a percentage, or change it by a step (+/- percent).",
        ToolSchema.obj(mapOf(
            "percent" to ToolSchema.integer("Target volume 0-100."),
            "change" to ToolSchema.integer("Relative change, e.g. 10 or -10."),
        )),
        lock = true,
    )) { a ->
        val pct = a.str("percent")?.toDoubleOrNull()?.toInt()?.coerceIn(0, 100)
        val delta = a.str("change")?.toDoubleOrNull()?.toInt()?.coerceIn(-100, 100)
        val now = phone.volume(pct, delta)
        ToolResult.Ok(buildJsonObject { put("media_volume_percent", now) })
    }

    val flashlight = tool(spec(
        "flashlight", "Turn the flashlight on or off.",
        ToolSchema.obj(mapOf("on" to ToolSchema.boolean("true = on.")), required = listOf("on")), lock = true,
    )) { a ->
        val on = a.str("on")?.toBooleanStrictOrNull() ?: return@tool missing("on")
        if (!phone.torch(on)) return@tool ToolResult.Error("This phone has no flashlight Purple can use.")
        ToolResult.Ok(buildJsonObject { put("flashlight", if (on) "on" else "off") })
    }

    val doNotDisturb = tool(spec(
        "do_not_disturb", "Turn Do Not Disturb on or off.",
        ToolSchema.obj(mapOf("on" to ToolSchema.boolean("true = on.")), required = listOf("on")), lock = false,
    )) { a ->
        val on = a.str("on")?.toBooleanStrictOrNull() ?: return@tool missing("on")
        when (phone.dnd(on)) {
            DndOutcome.Done -> ToolResult.Ok(buildJsonObject { put("do_not_disturb", if (on) "on" else "off") })
            DndOutcome.NeedsAccess -> ToolResult.Error("Purple needs Do Not Disturb access first; the settings page is open — the user allows Purple there, then asks again.")
            DndOutcome.Failed -> ToolResult.Error("Couldn't change Do Not Disturb.")
        }
    }

    val settingsPanel = tool(spec(
        "settings_panel", "Show a quick settings panel: wifi, internet, bluetooth, volume or nfc (the user toggles it).",
        ToolSchema.obj(mapOf("panel" to ToolSchema.string("Which panel.", enum = Panel.entries.map { it.wire })), required = listOf("panel")),
        lock = false,
    )) { a ->
        val panel = Panel.entries.firstOrNull { it.wire == a.str("panel") } ?: return@tool missing("panel")
        if (!phone.panel(panel)) return@tool ToolResult.Error("That panel isn't available on this phone.")
        ToolResult.Ok(buildJsonObject { put("panel_opened", panel.wire) })
    }

    val all: List<Tool> = listOf(findContact, call, draftMessage, shareToApp, mediaControl, setVolume, flashlight, doNotDisturb, settingsPanel)

    private var lastError: ToolResult.Error = ToolResult.Error("")

    /** (spoken name, number) for a contact name or a literal number; sets [lastError] when null. */
    private suspend fun resolveNumber(who: String, type: String?): Pair<String, String>? {
        if (looksLikeNumber(who)) return who to who.filter { it.isDigit() || it == '+' }
        return when (val r = phone.findContacts(who)) {
            ContactLookup.NoPermission -> null.also { lastError = noContacts() }
            is ContactLookup.Found -> {
                val c = r.contacts.singleOrNull() ?: r.contacts.firstOrNull { it.name.equals(who, ignoreCase = true) }
                when {
                    r.contacts.isEmpty() -> null.also { lastError = notVisible(who) }
                    c == null -> null.also { lastError = ToolResult.Error("Several contacts match “$who”: " + r.contacts.take(5).joinToString { it.name } + ". Which one?") }
                    c.numbers.isEmpty() -> null.also { lastError = ToolResult.Error("${c.name} has no phone number.") }
                    else -> {
                        val n = pickNumber(c.numbers, type)
                        if (n == null) null.also { lastError = ToolResult.Error("${c.name} has several numbers: " + c.numbers.joinToString { (it.type ?: "other") }) }
                        else c.name to n.number
                    }
                }
            }
        }
    }

    companion object {
        fun looksLikeNumber(s: String) = s.count { it.isDigit() } >= 3 && s.all { it.isDigit() || it in "+ -()" }

        /** The only number, the one of [type], or a mobile one; null when ambiguous. */
        fun pickNumber(numbers: List<PhoneNumber>, type: String?): PhoneNumber? {
            val distinct = numbers.distinctBy { it.number.filter(Char::isDigit) }
            distinct.singleOrNull()?.let { return it }
            type?.let { t -> distinct.firstOrNull { it.type?.equals(t, ignoreCase = true) == true }?.let { return it } }
            return distinct.filter { it.type?.equals("mobile", ignoreCase = true) == true }.singleOrNull()
        }
    }

    private fun noContacts() = ToolResult.Error("Purple isn't allowed to read contacts. The user can allow it (or a Contact Scope) in Purple's app permissions.")
    private fun notVisible(name: String) = ToolResult.Error("No contact called “$name” is visible to Purple (it may exist but be outside the contacts Purple can see).")
    private fun missing(name: String) = ToolResult.Error("Missing required argument '$name'.")

    private fun tool(spec: ToolSpec, body: suspend (JsonObject) -> ToolResult): Tool = object : Tool {
        override val spec = spec
        override suspend fun invoke(args: JsonObject) = body(args)
    }
}
