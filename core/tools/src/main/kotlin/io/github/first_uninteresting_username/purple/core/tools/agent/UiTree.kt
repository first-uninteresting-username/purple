package io.github.first_uninteresting_username.purple.core.tools.agent

/**
 * One accessibility node, platform-free. [id] is what the model sees and uses; it stays the same
 * for the same element across reads ([StableIds]). [handle] is the accessibility service's own
 * number for the node in its latest snapshot (what it acts on); by default the same as [id].
 */
data class UiNode(
    val id: Int,
    val className: String?,
    val text: String? = null,
    val description: String? = null,
    val hint: String? = null,
    val clickable: Boolean = false,
    val editable: Boolean = false,
    val scrollable: Boolean = false,
    val checked: Boolean? = null,
    val focused: Boolean = false,
    /** False for greyed-out controls: tapping them does nothing. */
    val enabled: Boolean = true,
    /** Selected tab, chip or list item. */
    val selected: Boolean = false,
    val longClickable: Boolean = false,
    /** Resource id without the package (`send_button`), when the app sets one. */
    val viewId: String? = null,
    /** left, top, right, bottom in screen pixels. */
    val bounds: IntArray = IntArray(4),
    val children: List<UiNode> = emptyList(),
    val handle: Int = id,
) {
    val centerX get() = (bounds[0] + bounds[2]) / 2
    val centerY get() = (bounds[1] + bounds[3]) / 2
    val width get() = bounds[2] - bounds[0]
    val height get() = bounds[3] - bounds[1]

    /** Text and description, for matching and messages. */
    val label: String get() = listOfNotNull(text, description).joinToString(" ")

    override fun equals(other: Any?) = other is UiNode && other.id == id && other.text == text && other.children == children
    override fun hashCode() = id
}

/**
 * A snapshot of the window the user is looking at. [window] is its bounds on screen (left, top,
 * right, bottom): x/y from 0 to 1000 in the tools are positions across it, in screenshots and in the
 * `@x,y` of [UiTreeText]. [title] is the window's title when the system has one (screen name,
 * "Notification shade"); [keyboard] = an on-screen keyboard is showing; [system] = a system window
 * (notification shade, quick settings) rather than an app.
 */
data class UiSnapshot(
    val packageName: String?,
    val root: UiNode,
    val window: IntArray? = null,
    val title: String? = null,
    val keyboard: Boolean = false,
    val system: Boolean = false,
) {
    fun find(id: Int): UiNode? {
        fun walk(n: UiNode): UiNode? = if (n.id == id) n else n.children.firstNotNullOfOrNull(::walk)
        return walk(root)
    }

    /** Every node, depth first. */
    fun all(): List<UiNode> = buildList {
        fun walk(n: UiNode) { add(n); n.children.forEach(::walk) }
        walk(root)
    }

    /** The window's bounds, else the root node's. */
    val area: IntArray get() = window ?: root.bounds

    /** Same app and window (title), so ids and positions carry over. */
    fun sameScreenAs(other: UiSnapshot?) = other != null && other.packageName == packageName && other.title == title && other.system == system

    override fun equals(other: Any?) = other is UiSnapshot && other.packageName == packageName && other.root == root &&
        other.title == title && other.keyboard == keyboard && other.system == system
    override fun hashCode() = root.hashCode()
}

/** x/y 0–1000 across [area] ↔ screen pixels. */
object Grid {
    fun toPixels(area: IntArray, x: Double, y: Double): Pair<Int, Int> {
        val w = area[2] - area[0]
        val h = area[3] - area[1]
        val px = area[0] + (x.coerceIn(0.0, 1000.0) / 1000.0 * (w - 1)).toInt()
        val py = area[1] + (y.coerceIn(0.0, 1000.0) / 1000.0 * (h - 1)).toInt()
        return px to py
    }

    /** The node's centre on the grid, or null when the area has no size (tests, odd windows). */
    fun of(area: IntArray, n: UiNode): Pair<Int, Int>? {
        val w = area[2] - area[0]
        val h = area[3] - area[1]
        if (w <= 0 || h <= 0 || (n.width <= 0 && n.height <= 0)) return null
        val x = ((n.centerX - area[0]) * 1000L / w).toInt().coerceIn(0, 1000)
        val y = ((n.centerY - area[1]) * 1000L / h).toInt().coerceIn(0, 1000)
        return x to y
    }
}

/**
 * Gives the same element the same [UiNode.id] across reads (PLAN.md "Phone control: agent
 * experience"): a node keeps the id of the node in the previous snapshot with the same class,
 * resource id, text and description (nearest position wins when several match). New elements get
 * new ids, and ids are never reused within a conversation: an id from a screen that's gone can't
 * hit something else. The service's own number moves to [UiNode.handle].
 */
class StableIds {
    private var previous: UiSnapshot? = null
    private var next = 1

    fun assign(fresh: UiSnapshot): UiSnapshot {
        val prev = previous?.takeIf { fresh.sameScreenAs(it) }
        val pool = prev?.all().orEmpty().groupBy(::signature).mapValues { it.value.toMutableList() }.toMutableMap()
        // Ids handed out in this snapshot: an id can't be reused even if two nodes look alike.
        val used = HashSet<Int>()

        fun reId(n: UiNode): UiNode {
            val candidates = pool[signature(n)]
            val match = candidates?.filter { it.id !in used }?.minByOrNull { distance(it, n) }
            val id = if (match != null) {
                candidates.remove(match)
                match.id
            } else next++
            used += id
            if (id >= next) next = id + 1
            return n.copy(id = id, handle = n.handle, children = n.children.map(::reId))
        }

        val result = fresh.copy(root = reId(fresh.root))
        previous = result
        return result
    }

    /** The last snapshot the model was given, in model ids. */
    val last: UiSnapshot? get() = previous

    fun reset() { previous = null; next = 1 }

    private fun signature(n: UiNode) = listOf(n.className, n.viewId, n.text, n.description, n.editable.toString()).joinToString("\u0000")

    private fun distance(a: UiNode, b: UiNode): Long =
        kotlin.math.abs(a.centerX - b.centerX).toLong() + kotlin.math.abs(a.centerY - b.centerY)
}

/**
 * Compact text of the UI tree for the model: one line per meaningful node, indented by depth,
 * `[id] Role "label" #view_id @x,y (actions)`. Layout-only containers are skipped (their children
 * kept). @x,y is the centre on the 0–1000 grid across the window, the same grid as look_at_screen,
 * tap and swipe use.
 */
object UiTreeText {
    private class Line(val text: String, val node: UiNode) {
        val interactive get() = node.clickable || node.editable || node.scrollable || node.checked != null || node.longClickable
    }

    fun render(s: UiSnapshot, maxLines: Int = 250): String {
        val lines = lines(s)
        val header = header(s)
        if (lines.size <= maxLines) return (listOf(header) + lines.map { it.text }).joinToString("\n")
        // Too long: keep every control (and the bottom bar or Send button that often comes last),
        // drop plain text lines first, from the middle out; say how many went.
        val keep = BooleanArray(lines.size) { lines[it].interactive }
        var room = maxLines - keep.count { it }
        if (room < 0) {
            // Even the controls don't fit: keep the first and last ones, drop from the middle.
            val idx = lines.indices.filter { keep[it] }
            val drop = idx.size - maxLines
            val start = (idx.size - drop) / 2
            idx.subList(start, start + drop).forEach { keep[it] = false }
            room = 0
        }
        val text = lines.indices.filter { !keep[it] && !lines[it].interactive }
        // Plain text nearest the top and bottom stays (titles, last messages).
        val order = text.sortedBy { minOf(it, lines.size - 1 - it) }
        order.take(room).forEach { keep[it] = true }
        val dropped = lines.size - keep.count { it }
        return buildList {
            add(header)
            lines.forEachIndexed { i, l -> if (keep[i]) add(l.text) }
            add("… ($dropped plain-text lines left out; read_screen with find to search them)")
        }.joinToString("\n")
    }

    /** Lines whose label, hint or view id contains [query] (case ignored), with the header. */
    fun find(s: UiSnapshot, query: String): String {
        val q = query.lowercase()
        val hits = lines(s).filter { l ->
            listOfNotNull(l.node.text, l.node.description, l.node.hint, l.node.viewId).any { it.lowercase().contains(q) }
        }
        val body = if (hits.isEmpty()) "(nothing on screen matches \"$query\")" else hits.joinToString("\n") { it.text.trimStart() }
        return header(s) + "\n" + body
    }

    /** Model-facing lines in reading order (for diffs). */
    fun lineTexts(s: UiSnapshot): List<String> = lines(s).map { it.text.trimStart() }

    fun header(s: UiSnapshot): String = buildString {
        append(if (s.system) "system: " else "app: ").append(s.packageName ?: "unknown")
        s.title?.takeIf { it.isNotBlank() }?.let { append(" — \"").append(it.clean().take(60)).append('"') }
        if (s.keyboard) append(" · keyboard open")
    }

    private fun lines(s: UiSnapshot): List<Line> {
        val out = mutableListOf<Line>()
        val area = s.area
        fun walk(n: UiNode, depth: Int) {
            val meaningful = n.text != null || n.description != null || n.clickable || n.editable || n.scrollable ||
                n.checked != null || n.longClickable || (n.viewId != null && n.className?.contains("Image") == true)
            val nextDepth = if (meaningful) {
                out += Line("  ".repeat(depth) + line(n, area), n)
                depth + 1
            } else depth
            n.children.forEach { walk(it, nextDepth) }
        }
        walk(s.root, 0)
        return out
    }

    private fun line(n: UiNode, area: IntArray): String {
        val role = role(n)
        val label = listOfNotNull(n.text?.clean(), n.description?.clean()?.takeIf { it != n.text?.clean() }).joinToString(" / ")
        val actions = listOfNotNull(
            "tap".takeIf { n.clickable && n.enabled }, "type".takeIf { n.editable && n.enabled }, "scroll".takeIf { n.scrollable },
            "long-press".takeIf { n.longClickable && n.enabled },
            n.checked?.let { if (it) "checked" else "unchecked" }, "selected".takeIf { n.selected },
            "focused".takeIf { n.focused }, "disabled".takeIf { !n.enabled },
        )
        return buildString {
            append("[${n.id}] $role")
            if (label.isNotEmpty()) append(" \"").append(label.take(120)).append('"')
            if (n.editable && n.text.isNullOrEmpty() && n.hint != null) append(" hint=\"").append(n.hint.clean().take(60)).append('"')
            // The view id names unlabelled icons ("send_button"); labelled ones don't need it.
            if (label.isEmpty() && n.viewId != null) append(" #").append(n.viewId)
            Grid.of(area, n)?.let { (x, y) -> append(" @").append(x).append(',').append(y) }
            if (actions.isNotEmpty()) append(" (").append(actions.joinToString(",")).append(')')
        }
    }

    /** The role word the screen text uses (Button, Text, TextField…). */
    fun role(n: UiNode): String {
        val c = n.className?.substringAfterLast('.') ?: "View"
        return when {
            n.editable -> "TextField"
            c.contains("Button") -> "Button"
            c.contains("CheckBox") || c.contains("Switch") -> c
            c.contains("Image") -> "Image"
            c.contains("Text") -> "Text"
            n.scrollable -> "List"
            else -> c
        }
    }

    private fun String.clean() = replace(Regex("\\s+"), " ").trim()
}

/**
 * What an action did to the screen, for the model: a new screen gets the whole tree; an update of
 * the same screen gets only the lines that appeared or went, when that's shorter.
 */
object ScreenChange {
    fun describe(before: UiSnapshot?, after: UiSnapshot, maxLines: Int = 250): Map<String, String> {
        if (before == null || !after.sameScreenAs(before)) {
            return mapOf("change" to "new screen", "screen" to UiTreeText.render(after, maxLines))
        }
        val old = UiTreeText.lineTexts(before)
        val new = UiTreeText.lineTexts(after)
        val headerChanged = UiTreeText.header(before) != UiTreeText.header(after)
        if (old == new && !headerChanged) return mapOf("change" to "nothing changed on screen")
        val oldSet = old.toHashSet()
        val newSet = new.toHashSet()
        val gone = old.filter { it !in newSet }
        val added = new.filter { it !in oldSet }
        val diff = gone.size + added.size
        if (diff == 0 && headerChanged) return mapOf("change" to "same screen", "screen" to UiTreeText.header(after))
        // More change lines than the screen has: the whole screen is shorter and clearer.
        if (diff > 40 || diff > new.size) {
            return mapOf("change" to "screen updated", "screen" to UiTreeText.render(after, maxLines))
        }
        val text = buildList {
            add(UiTreeText.header(after))
            gone.forEach { add("- $it") }
            added.forEach { add("+ $it") }
        }.joinToString("\n")
        return mapOf("change" to "screen updated (only the lines that went (-) or appeared (+); the rest is as before)", "changes" to text)
    }
}
