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

/** A screenshot of the app in front: JPEG plus the window's screen bounds (left, top, right, bottom). */
class ScreenShot(val jpeg: ByteArray, val bounds: IntArray)

/** The accessibility service, as the agent tools see it (implemented by :a11yservice via :app). */
interface PhoneControl {
    /** The service is enabled and connected. */
    val available: Boolean
    /** The app in front (never Purple's own sheet or overlay). */
    suspend fun snapshot(): UiSnapshot?
    suspend fun tap(node: UiNode): Boolean
    /** Taps a screen pixel (gesture). */
    suspend fun tapAt(x: Int, y: Int): Boolean
    /** Drags a finger between two screen pixels. */
    suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long = 300): Boolean
    suspend fun type(node: UiNode, text: String): Boolean
    /** Accessibility scroll action on [node] (no gesture). */
    suspend fun scroll(node: UiNode, forward: Boolean): Boolean
    suspend fun global(action: GlobalAction): Boolean
    /** A screenshot of the app in front, or null (not possible, or the app blocks screenshots). */
    suspend fun screenshot(): ScreenShot? = null
    /** Called before every agent step: Purple's sheet must be out of the way of taps and gestures. */
    suspend fun beforeActing() {}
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
 *
 * Apps that expose little to accessibility (games, maps, canvases, some Flutter/web apps) are
 * driven by sight: `look_at_screen` sends a screenshot to the model ([sendImage]) and `tap` /
 * `swipe` take x, y from 0 to 1000 across that screenshot.
 */
class AgentTools(
    private val control: PhoneControl,
    private val stop: AgentStop,
    private val sendImage: suspend (ByteArray) -> Boolean = { false },
    private val settleMs: Long = 600,
) {
    private fun spec(name: String, description: String, params: JsonObject, sideEffect: SideEffect = SideEffect.None, confirm: ((JsonObject) -> String)? = null) = ToolSpec(
        name = name, description = description, parameters = params, behavior = ToolBehavior.Blocking,
        sideEffect = sideEffect, lockScreenAllowed = false, presentation = ToolPresentation.Acting,
        scheduling = ResultScheduling.WhenIdle, confirmSummary = confirm,
    )

    private val target = mapOf(
        "id" to ToolSchema.integer("Element id from read_screen."),
        "x" to ToolSchema.integer("Instead of id: horizontal position 0-1000 across the last look_at_screen screenshot (0 = left)."),
        "y" to ToolSchema.integer("Instead of id: vertical position 0-1000 (0 = top)."),
    )

    val readScreen = tool(spec(
        "read_screen",
        "Read the UI of the app in front (accessibility tree: [id] role \"label\" (actions)). Use before acting in other apps.",
        ToolSchema.obj(emptyMap()),
    )) { _ -> if (!ready()) lastError else screen() }

    val lookAtScreen = tool(spec(
        "look_at_screen",
        "See the app in front as a screenshot (sent to you as the next image). Use when read_screen shows little or " +
            "nothing useful (games, maps, drawings, apps without labels), then tap or swipe with x/y (0-1000).",
        ToolSchema.obj(emptyMap()),
    )) { _ ->
        if (!ready()) return@tool lastError
        val shot = control.screenshot() ?: return@tool ToolResult.Error("Can't take a screenshot of this app (it may block screenshots). Use read_screen.")
        lastShot = shot.bounds
        if (!sendImage(shot.jpeg)) return@tool ToolResult.Error("Couldn't send the screenshot.")
        ToolResult.Ok(buildJsonObject {
            put("screenshot", "sent as the next image")
            put("coordinates", "x and y from 0 to 1000 across that image; (0,0) is the top left")
        })
    }

    val tap = tool(spec(
        "tap",
        "Tap an element by its [id] from read_screen, or a point (x, y 0-1000) from look_at_screen, for ordinary steps " +
            "(open, navigate, select). Taps that send, pay, buy, delete, call, post or share must use tap_confirmed instead.",
        ToolSchema.obj(target),
    )) { a ->
        if (a.str("id") == null) return@tool tapPoint(a)
        val node = node(a) ?: return@tool lastError
        if (looksSideEffecting(node)) return@tool ToolResult.Error("“${label(node)}” looks like it sends, pays or deletes something: use tap_confirmed so the user is asked first.")
        act(node) { control.tap(it) }
    }

    val tapConfirmed = tool(spec(
        "tap_confirmed",
        "Tap an element (id) or point (x, y) whose effect matters (send, pay, buy, delete, call, post, share). The user is asked first.",
        ToolSchema.obj(target + mapOf(
            "what" to ToolSchema.string("What this tap will do, for the confirmation, e.g. \"send 'running late' to Ana in Signal\"."),
        ), required = listOf("what")),
        SideEffect.Sends,
        confirm = { a -> (a.str("what") ?: "Tap element ${a.str("id")}").replaceFirstChar { it.uppercase() } + "?" },
    )) { a ->
        if (a.str("id") == null) return@tool tapPoint(a)
        node(a)?.let { n -> act(n) { control.tap(it) } } ?: lastError
    }

    val typeText = tool(spec(
        "type_text", "Type text into a text field by [id], or into the focused field when id is left out (replaces its content; nothing is sent).",
        ToolSchema.obj(mapOf("id" to ToolSchema.integer("Text field id; omit for the focused field."), "text" to ToolSchema.string("The text.")), required = listOf("text")),
    )) { a ->
        val text = a.str("text") ?: return@tool ToolResult.Error("Missing required argument 'text'.")
        if (!ready()) return@tool lastError
        val snap = control.snapshot() ?: return@tool ToolResult.Error("Can't read the screen right now.")
        val fields = snap.all().filter { it.editable }
        val id = a.str("id")?.toDoubleOrNull()?.toInt()
        val node = if (id != null) {
            val picked = snap.find(id) ?: return@tool ToolResult.Error("Element $id isn't on the screen any more; read_screen again.")
            // The model often picks the field's label, hint or container rather than the field itself.
            editableFor(picked, fields) ?: return@tool ToolResult.Error("Element ${picked.id} isn't a text field." + fieldList(fields))
        } else {
            fields.firstOrNull { it.focused } ?: fields.singleOrNull()
                ?: return@tool ToolResult.Error(
                    if (fields.isEmpty()) "There's no text field on the screen. Tap the place to type first (e.g. a search icon), then type."
                    else "No text field is focused; give the id of the one to type in." + fieldList(fields),
                )
        }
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
        val forward = a.str("direction") != "up"
        val before = control.snapshot() ?: return@tool ToolResult.Error("Can't read the screen right now.")
        val node = if (a.str("id") != null) node(a) ?: return@tool lastError else mainScrollable(before)
        val beforeText = UiTreeText.render(before)
        // 1) the accessibility scroll action; 2) if nothing moved, a swipe gesture over the list.
        if (node != null && act(node, settle = false) { control.scroll(it, forward) } is ToolResult.Ok) {
            kotlinx.coroutines.delay(settleMs)
            val after = control.snapshot()
            if (after != null && UiTreeText.render(after) != beforeText) return@tool ToolResult.Ok(rendered(after))
        }
        val b = node?.bounds?.takeIf { it[2] > it[0] && it[3] > it[1] } ?: before.root.bounds
        val x = (b[0] + b[2]) / 2
        val h = b[3] - b[1]
        val (from, to) = (b[1] + h * 3 / 4) to (b[1] + h / 4)
        control.acting(node)
        val swiped = try { control.swipe(x, if (forward) from else to, x, if (forward) to else from) } finally { control.acting(null) }
        if (!swiped) return@tool ToolResult.Error("Nothing scrolled.")
        kotlinx.coroutines.delay(settleMs)
        val after = control.snapshot() ?: return@tool ToolResult.Error("Can't read the screen right now.")
        if (UiTreeText.render(after) == beforeText) {
            return@tool ToolResult.Error("The screen didn't change: the list may be at its end, or this app needs look_at_screen and swipe.")
        }
        ToolResult.Ok(rendered(after))
    }

    val swipe = tool(spec(
        "swipe",
        "Drag a finger from (x1, y1) to (x2, y2), positions 0-1000 across the last look_at_screen screenshot. For maps, " +
            "carousels, games, or scrolling apps where scroll doesn't work.",
        ToolSchema.obj(mapOf(
            "x1" to ToolSchema.integer("Start x, 0-1000."), "y1" to ToolSchema.integer("Start y, 0-1000."),
            "x2" to ToolSchema.integer("End x, 0-1000."), "y2" to ToolSchema.integer("End y, 0-1000."),
        ), required = listOf("x1", "y1", "x2", "y2")),
    )) { a ->
        if (!ready()) return@tool lastError
        val from = point(a, "x1", "y1") ?: return@tool lastError
        val to = point(a, "x2", "y2") ?: return@tool lastError
        if (!control.swipe(from.first, from.second, to.first, to.second)) return@tool ToolResult.Error("The swipe didn't go through.")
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

    /** [picked] if it's a text field, else the field inside it, or the field it sits on (a label over the field). */
    private fun editableFor(picked: UiNode, fields: List<UiNode>): UiNode? {
        if (picked.editable) return picked
        fun inside(n: UiNode): UiNode? = n.children.firstNotNullOfOrNull { if (it.editable) it else inside(it) }
        inside(picked)?.let { return it }
        val (x, y) = picked.centerX to picked.centerY
        return fields.filter { f -> x in f.bounds[0]..f.bounds[2] && y in f.bounds[1]..f.bounds[3] }.minByOrNull { it.width.toLong() * it.height }
    }

    private fun fieldList(fields: List<UiNode>): String =
        if (fields.isEmpty()) "" else " Text fields: " + fields.joinToString { f -> "[${f.id}] " + (f.text ?: f.hint ?: f.description ?: "unlabelled") } + "."

    val all: List<Tool> = listOf(readScreen, lookAtScreen, tap, tapConfirmed, typeText, scroll, swipe, globalAction)

    private var lastError = ToolResult.Error("")

    /** Window bounds of the last screenshot; x/y (0-1000) map onto it. */
    @Volatile private var lastShot: IntArray? = null

    private suspend fun ready(): Boolean {
        lastError = when {
            stop.stopped -> ToolResult.Error("The user stopped phone control for this conversation. Don't try again; tell them it's stopped.")
            !control.available -> ToolResult.Error("Phone control is off. The user can turn on Purple's accessibility service in Purple's settings.")
            else -> {
                control.beforeActing()
                return true
            }
        }
        return false
    }

    private suspend fun node(a: JsonObject): UiNode? {
        if (!ready()) return null
        val id = a.str("id")?.toDoubleOrNull()?.toInt() ?: return null.also { lastError = ToolResult.Error("Give an element id, or x and y.") }
        val snap = control.snapshot() ?: return null.also { lastError = ToolResult.Error("Can't read the screen right now.") }
        return snap.find(id) ?: null.also { lastError = ToolResult.Error("Element $id isn't on the screen any more; read_screen again.") }
    }

    /** x/y (0-1000) → screen pixels over the last screenshot's window (else the app's root bounds). */
    private suspend fun point(a: JsonObject, xKey: String = "x", yKey: String = "y"): Pair<Int, Int>? {
        val x = a.str(xKey)?.toDoubleOrNull()
        val y = a.str(yKey)?.toDoubleOrNull()
        if (x == null || y == null) return null.also { lastError = ToolResult.Error("Give an element id, or both $xKey and $yKey (0-1000).") }
        val b = lastShot ?: control.snapshot()?.root?.bounds ?: return null.also { lastError = ToolResult.Error("Can't read the screen right now.") }
        return toPixels(b, x, y)
    }

    private suspend fun tapPoint(a: JsonObject): ToolResult {
        if (!ready()) return lastError
        val (x, y) = point(a) ?: return lastError
        val marker = UiNode(id = 0, className = null, bounds = intArrayOf(x, y, x, y))
        return act(marker) { control.tapAt(x, y) }
    }

    private suspend fun act(node: UiNode, settle: Boolean = true, block: suspend (UiNode) -> Boolean): ToolResult {
        control.acting(node)
        try {
            if (stop.stopped) return ToolResult.Error("The user stopped phone control.")
            if (!block(node)) return ToolResult.Error("That didn't work on element ${node.id}.")
        } finally {
            control.acting(null)
        }
        return if (settle) settled() else ToolResult.Ok(buildJsonObject { })
    }

    private suspend fun settled(): ToolResult {
        kotlinx.coroutines.delay(settleMs)
        return screen()
    }

    private suspend fun screen(): ToolResult {
        val snap = control.snapshot() ?: return ToolResult.Error("Can't read the screen right now.")
        return ToolResult.Ok(rendered(snap))
    }

    private fun rendered(snap: UiSnapshot) = buildJsonObject {
        put("screen", UiTreeText.render(snap))
        if (sparse(snap)) put("hint", "This app shows little to accessibility: use look_at_screen, then tap/swipe with x and y.")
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

        /** The list to scroll when none is named: the largest scrollable node, taller ones first. */
        fun mainScrollable(s: UiSnapshot): UiNode? = s.all().filter { it.scrollable }
            .maxWithOrNull(compareBy<UiNode>({ it.height > it.width }, { it.width.toLong() * it.height }))

        /** Fewer than 3 labelled or actionable nodes: the model should look instead of read. */
        fun sparse(s: UiSnapshot) = s.all().count { it.text != null || it.description != null || it.editable } < 3

        fun toPixels(bounds: IntArray, x: Double, y: Double): Pair<Int, Int> {
            val w = bounds[2] - bounds[0]
            val h = bounds[3] - bounds[1]
            val px = bounds[0] + (x.coerceIn(0.0, 1000.0) / 1000.0 * (w - 1)).toInt()
            val py = bounds[1] + (y.coerceIn(0.0, 1000.0) / 1000.0 * (h - 1)).toInt()
            return px to py
        }
    }
}

private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.content?.trim()?.takeIf { it.isNotEmpty() }
