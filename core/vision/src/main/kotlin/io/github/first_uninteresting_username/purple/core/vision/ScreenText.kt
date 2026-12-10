package io.github.first_uninteresting_username.purple.core.vision

/** A node of the assist structure, platform-free (text, content description, children). */
data class ScreenNode(val text: String?, val description: String?, val children: List<ScreenNode> = emptyList())

/**
 * Compact text of the screen from the assist structure (PLAN.md "Screen context"): visible texts
 * and content descriptions in reading order, de-duplicated, capped so it fits a tool response.
 */
object ScreenText {
    fun flatten(roots: List<ScreenNode>, maxChars: Int = 6000): String {
        val out = LinkedHashSet<String>()
        fun walk(n: ScreenNode) {
            listOfNotNull(n.text, n.description).map { it.trim().replace(Regex("\\s+"), " ") }.filter { it.isNotEmpty() }.forEach { out += it }
            n.children.forEach(::walk)
        }
        roots.forEach(::walk)
        val sb = StringBuilder()
        for (line in out) {
            if (sb.length + line.length + 1 > maxChars) { sb.append("…"); break }
            sb.append(line).append('\n')
        }
        return sb.toString().trim()
    }
}
