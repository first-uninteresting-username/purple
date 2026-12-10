package io.github.first_uninteresting_username.purple.core.tools.agent

import io.github.first_uninteresting_username.purple.core.tools.ResultScheduling
import io.github.first_uninteresting_username.purple.core.tools.SideEffect
import io.github.first_uninteresting_username.purple.core.tools.Tool
import io.github.first_uninteresting_username.purple.core.tools.ToolBehavior
import io.github.first_uninteresting_username.purple.core.tools.ToolPresentation
import io.github.first_uninteresting_username.purple.core.tools.ToolResult
import io.github.first_uninteresting_username.purple.core.tools.ToolSchema
import io.github.first_uninteresting_username.purple.core.tools.ToolSpec
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

enum class GlobalAction(val wire: String) { Back("back"), Home("home"), Recents("recents"), Notifications("notifications"), QuickSettings("quick_settings") }

/** The accessibility service, as the agent tools see it (implemented by :a11yservice via :app). */
interface PhoneControl {
    /** The service is enabled and connected. */
    val available: Boolean
    suspend fun snapshot(): UiSnapshot?
    suspend fun tap(node: UiNode): Boolean
    suspend fun type(node: UiNode, text: String): Boolean
    suspend fun scroll(node: UiNode?, forward: Boolean): Boolean
    suspend fun global(action: GlobalAction): Boolean
    /** The agent is about to act on [node] (presence drifts toward it); null = done. */
    fun acting(node: UiNode?) {}
}

/** Global stop for the agent (PLAN.md: "Global stop always visible"): once pulled, every agent tool refuses for the session. */
class AgentStop {
    @Volatile var stopped = false
        private set

    fun stop() { stopped = true }
    fun reset() { stopped = false }
}

/**
 * Phone control through the accessibility service (PLAN.md "Phone control via accessibility"):
 * ordinary steps run without asking; taps that send, pay, delete, call, share… go through
 * `tap_confirmed`, which the confirmation gate asks about (the model may also force a prompt with
 * `confirm_with_user`, e.g. on suspected prompt injection). Everything needs an unlocked phone.
 */
class AgentTools(private val control: PhoneControl, private val stop: AgentStop, private val settleMs: Long = 600) {
    private fun spec(name: String, description: String, params: JsonObject, sideEffect: SideEffect = SideEffect.None, confirm: ((JsonObject) -> String)? = null) = ToolSpec(
        name = name, description = description, parameters = params, behavior = ToolBehavior.Blocking,
        sideEffect = sideEffect, lockScreenAllowed = false, presentation = ToolPresentation.Acting,
        scheduling = ResultScheduling.WhenIdle, confirmSummary = confirm,
    )

    val readScreen = tool(spec(
        "read_screen",
        "Read the UI of the app in front (accessibility tree: [id] role \"label\" (actions)). Use before acting in other apps.",
        ToolSchema.obj(emptyMap()),
    )) { _ -> screen() }

    val tap = tool(spec(
        "tap",
        "Tap an element by its [id] from read_screen, for ordinary steps (open, navigate, select). Taps that send, " +
            "pay, buy, delete, call, post or share must use tap_confirmed instead.",
        ToolSchema.obj(mapOf("id" to ToolSchema.integer("Element id.")), required = listOf("id")),
    )) { a ->
        val node = node(a) ?: return@tool lastError
        if (looksSideEffecting(node)) return@tool ToolResult.Error("“${label(node)}” looks like it sends, pays or deletes something: use tap_confirmed so the user is asked first.")
        act(node) { control.tap(it) }
    }

    val tapConfirmed = tool(spec(
        "tap_confirmed",
        "Tap an element whose effect matters (send, pay, buy, delete, call, post, share). The user is asked first.",
        ToolSchema.obj(mapOf(
            "id" to ToolSchema.integer("Element id."),
            "what" to ToolSchema.string("What this tap will do, for the confirmation, e.g. \"send 'running late' to Ana in Signal\"."),
        ), required = listOf("id", "what")),
        SideEffect.Sends,
        confirm = { a -> (a.str("what") ?: "Tap element ${a.str("id")}").replaceFirstChar { it.uppercase() } + "?" },
    )) { a -> node(a)?.let { n -> act(n) { control.tap(it) } } ?: lastError }

    val typeText = tool(spec(
        "type_text", "Type text into a text field by [id] (replaces its content; nothing is sent).",
        ToolSchema.obj(mapOf("id" to ToolSchema.integer("Text field id."), "text" to ToolSchema.string("The text.")), required = listOf("id", "text")),
    )) { a ->
        val node = node(a) ?: return@tool lastError
        if (!node.editable) return@tool ToolResult.Error("Element ${node.id} isn't a text field.")
        val text = a.str("text") ?: return@tool ToolResult.Error("Missing required argument 'text'.")
        act(node) { control.type(it, text) }
    }

    val scroll = tool(spec(
        "scroll", "Scroll a list (by [id], or the main one) down or up.",
        ToolSchema.obj(mapOf(
            "id" to ToolSchema.integer("Optional scrollable element id."),
            "direction" to ToolSchema.string("down or up.", enum = listOf("down", "up")),
        ), required = listOf("direction")),
    )) { a ->
        if (!ready()) return@tool lastError
        val node = a.str("id")?.let { node(a) ?: return@tool lastError }
        if (!control.scroll(node, forward = a.str("direction") != "up")) return@tool ToolResult.Error("Nothing scrolled.")
        settled()
    }

    val globalAction = tool(spec(
        "phone_action", "Press back or home, or open recents, notifications or quick settings.",
        ToolSchema.obj(mapOf("action" to ToolSchema.string("The action.", enum = GlobalAction.entries.map { it.wire })), required = listOf("action")),
    )) { a ->
        if (!ready()) return@tool lastError
        val action = GlobalAction.entries.firstOrNull { it.wire == a.str("action") } ?: return@tool ToolResult.Error("Unknown action.")
        if (!control.global(action)) return@tool ToolResult.Error("The phone refused that action.")
        settled()
    }

    val all: List<Tool> = listOf(readScreen, tap, tapConfirmed, typeText, scroll, globalAction)

    private var lastError = ToolResult.Error("")

    private fun ready(): Boolean {
        lastError = when {
            stop.stopped -> ToolResult.Error("The user stopped phone control for this conversation. Don't try again; tell them it's stopped.")
            !control.available -> ToolResult.Error("Phone control is off. The user can turn on Purple's accessibility service in Purple's settings.")
            else -> return true
        }
        return false
    }

    private suspend fun node(a: JsonObject): UiNode? {
        if (!ready()) return null
        val id = a.str("id")?.toDoubleOrNull()?.toInt() ?: return null.also { lastError = ToolResult.Error("Missing required argument 'id'.") }
        val snap = control.snapshot() ?: return null.also { lastError = ToolResult.Error("Can't read the screen right now.") }
        return snap.find(id) ?: null.also { lastError = ToolResult.Error("Element $id isn't on the screen any more; read_screen again.") }
    }

    private suspend fun act(node: UiNode, block: suspend (UiNode) -> Boolean): ToolResult {
        control.acting(node)
        try {
            if (stop.stopped) return ToolResult.Error("The user stopped phone control.")
            if (!block(node)) return ToolResult.Error("That didn't work on element ${node.id}.")
        } finally {
            control.acting(null)
        }
        return settled()
    }

    private suspend fun settled(): ToolResult {
        kotlinx.coroutines.delay(settleMs)
        return screen()
    }

    private suspend fun screen(): ToolResult {
        if (!ready()) return lastError
        val snap = control.snapshot() ?: return ToolResult.Error("Can't read the screen right now.")
        return ToolResult.Ok(buildJsonObject { put("screen", UiTreeText.render(snap)) })
    }

    private fun tool(spec: ToolSpec, body: suspend (JsonObject) -> ToolResult): Tool = object : Tool {
        override val spec = spec
        override suspend fun invoke(args: JsonObject) = body(args)
    }

    companion object {
        private val SIDE_EFFECT_WORDS = Regex(
            "\\b(send|pay|buy|purchase|order|checkout|delete|remove|erase|call|dial|post|publish|share|submit|transfer|confirm|book|subscribe|uninstall|reply)\\b",
            RegexOption.IGNORE_CASE,
        )

        fun looksSideEffecting(n: UiNode) = SIDE_EFFECT_WORDS.containsMatchIn(label(n))

        private fun label(n: UiNode) = listOfNotNull(n.text, n.description).joinToString(" ")
    }
}

private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.content?.trim()?.takeIf { it.isNotEmpty() }
