package io.github.first_uninteresting_username.purple.core.tools.agent

/** One accessibility node, platform-free. [id] is stable within one snapshot. */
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
    /** left, top, right, bottom in screen pixels. */
    val bounds: IntArray = IntArray(4),
    val children: List<UiNode> = emptyList(),
) {
    val centerX get() = (bounds[0] + bounds[2]) / 2
    val centerY get() = (bounds[1] + bounds[3]) / 2
    val width get() = bounds[2] - bounds[0]
    val height get() = bounds[3] - bounds[1]

    override fun equals(other: Any?) = other is UiNode && other.id == id && other.text == text && other.children == children
    override fun hashCode() = id
}

/** A snapshot of the foreground window. */
data class UiSnapshot(val packageName: String?, val root: UiNode) {
    fun find(id: Int): UiNode? {
        fun walk(n: UiNode): UiNode? = if (n.id == id) n else n.children.firstNotNullOfOrNull(::walk)
        return walk(root)
    }

    /** Every node, depth first. */
    fun all(): List<UiNode> = buildList {
        fun walk(n: UiNode) { add(n); n.children.forEach(::walk) }
        walk(root)
    }
}

/**
 * Compact text of the UI tree for the model (PLAN.md M7): one line per meaningful node, indented
 * by depth, `[id] Role "text" (actions)`. Layout-only containers are skipped (their children kept).
 */
object UiTreeText {
    fun render(s: UiSnapshot, maxLines: Int = 250): String {
        val lines = mutableListOf("app: ${s.packageName ?: "unknown"}")
        fun walk(n: UiNode, depth: Int) {
            if (lines.size > maxLines) return
            val meaningful = n.text != null || n.description != null || n.clickable || n.editable || n.scrollable || n.checked != null
            val nextDepth = if (meaningful) {
                lines += "  ".repeat(depth) + line(n)
                depth + 1
            } else depth
            n.children.forEach { walk(it, nextDepth) }
        }
        walk(s.root, 0)
        if (lines.size > maxLines) return lines.take(maxLines).joinToString("\n") + "\n… (screen continues; scroll to see more)"
        return lines.joinToString("\n")
    }

    private fun line(n: UiNode): String {
        val role = role(n)
        val label = listOfNotNull(n.text?.clean(), n.description?.clean()?.takeIf { it != n.text?.clean() }).joinToString(" / ")
        val actions = listOfNotNull(
            "tap".takeIf { n.clickable }, "type".takeIf { n.editable }, "scroll".takeIf { n.scrollable },
            n.checked?.let { if (it) "checked" else "unchecked" }, "focused".takeIf { n.focused },
        )
        return buildString {
            append("[${n.id}] $role")
            if (label.isNotEmpty()) append(" \"").append(label.take(120)).append('"')
            if (n.editable && n.text.isNullOrEmpty() && n.hint != null) append(" hint=\"").append(n.hint.clean().take(60)).append('"')
            if (actions.isNotEmpty()) append(" (").append(actions.joinToString(",")).append(')')
        }
    }

    private fun role(n: UiNode): String {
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
