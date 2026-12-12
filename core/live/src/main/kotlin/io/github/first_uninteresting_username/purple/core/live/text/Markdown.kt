package io.github.first_uninteresting_username.purple.core.live.text

/**
 * The small markdown subset `show_formatted` cards use (PLAN.md "Modes", text mode): headings,
 * paragraphs, bullet/numbered lists (nested by indent), fenced code, tables, quotes, rules;
 * inline bold, italic, code and links. Anything else stays as plain text. No HTML.
 */
object Markdown {
    data class Span(
        val text: String,
        val bold: Boolean = false,
        val italic: Boolean = false,
        val code: Boolean = false,
        val link: String? = null,
    )

    sealed interface Block {
        data class Heading(val level: Int, val spans: List<Span>) : Block
        data class Paragraph(val spans: List<Span>) : Block
        /** [number] is set for numbered items; [depth] 0 = top level. */
        data class Item(val depth: Int, val spans: List<Span>, val number: Int?)
        data class ListBlock(val ordered: Boolean, val items: List<Item>) : Block
        data class Code(val language: String?, val text: String) : Block
        data class Table(val header: List<List<Span>>, val rows: List<List<List<Span>>>) : Block
        data class Quote(val spans: List<Span>) : Block
        data object Rule : Block
    }

    private val heading = Regex("""^(#{1,6})\s+(.*?)\s*#*\s*$""")
    private val bullet = Regex("""^(\s*)[-*+]\s+(.*)$""")
    private val numbered = Regex("""^(\s*)(\d{1,9})[.)]\s+(.*)$""")
    private val fence = Regex("""^\s*(```|~~~)\s*([\w+#.-]*)\s*$""")
    private val rule = Regex("""^\s*([-*_])(\s*\1){2,}\s*$""")
    private val tableSeparator = Regex("""^\s*\|?\s*:?-{2,}:?\s*(\|\s*:?-{2,}:?\s*)*\|?\s*$""")

    /** Plain text: one paragraph, no formatting at all (shown as an ordinary line, not a card). */
    fun isPlain(text: String): Boolean {
        val blocks = parse(text)
        if (blocks.size > 1) return false
        val p = blocks.singleOrNull() as? Block.Paragraph ?: return blocks.isEmpty()
        return p.spans.none { it.bold || it.italic || it.code || it.link != null }
    }

    fun parse(text: String): List<Block> {
        val lines = text.replace("\r\n", "\n").split('\n')
        val out = mutableListOf<Block>()
        val para = StringBuilder()
        fun flushPara() {
            if (para.isNotBlank()) out += Block.Paragraph(inline(para.toString().trim()))
            para.clear()
        }
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val f = fence.matchEntire(line)
            when {
                f != null -> {
                    flushPara()
                    val marker = f.groupValues[1]
                    val body = mutableListOf<String>()
                    i++
                    while (i < lines.size && !lines[i].trim().startsWith(marker)) body += lines[i++]
                    out += Block.Code(f.groupValues[2].ifEmpty { null }, body.joinToString("\n"))
                }
                line.isBlank() -> flushPara()
                heading.matchEntire(line) != null -> {
                    flushPara()
                    val m = heading.matchEntire(line)!!
                    out += Block.Heading(m.groupValues[1].length, inline(m.groupValues[2]))
                }
                rule.matches(line) -> { flushPara(); out += Block.Rule }
                line.trimStart().startsWith("|") && i + 1 < lines.size && tableSeparator.matches(lines[i + 1]) -> {
                    flushPara()
                    val header = cells(line)
                    i += 2
                    val rows = mutableListOf<List<List<Span>>>()
                    while (i < lines.size && lines[i].trimStart().startsWith("|")) rows += cells(lines[i++])
                    out += Block.Table(header, rows)
                    continue
                }
                line.trimStart().startsWith(">") -> {
                    flushPara()
                    val quote = mutableListOf<String>()
                    while (i < lines.size && lines[i].trimStart().startsWith(">")) quote += lines[i++].trimStart().removePrefix(">").trim()
                    out += Block.Quote(inline(quote.joinToString(" ")))
                    continue
                }
                bullet.matches(line) || numbered.matches(line) -> {
                    flushPara()
                    val ordered = numbered.matches(line)
                    val items = mutableListOf<Block.Item>()
                    while (i < lines.size) {
                        val l = lines[i]
                        val b = bullet.matchEntire(l)
                        val n = numbered.matchEntire(l)
                        val top = (b ?: n)?.groupValues?.get(1)?.length == 0
                        // A top-level item of the other kind starts a new list.
                        if (b == null && n == null || top && (n != null) != ordered) break
                        items += if (n != null) Block.Item(depth(n.groupValues[1]), inline(n.groupValues[3]), n.groupValues[2].toInt())
                        else Block.Item(depth(b!!.groupValues[1]), inline(b.groupValues[2]), null)
                        i++
                    }
                    out += Block.ListBlock(ordered, items)
                    continue
                }
                else -> para.append(line.trim()).append(' ')
            }
            i++
        }
        flushPara()
        return out
    }

    private fun depth(indent: String) = indent.replace("\t", "    ").length / 2

    private fun cells(row: String): List<List<Span>> =
        row.trim().removePrefix("|").removeSuffix("|").split('|').map { inline(it.trim()) }

    /** Inline markup; unclosed markers are kept as text. */
    fun inline(text: String): List<Span> {
        val out = mutableListOf<Span>()
        val plain = StringBuilder()
        fun flush() {
            if (plain.isNotEmpty()) out += Span(plain.toString())
            plain.clear()
        }
        var i = 0
        while (i < text.length) {
            val c = text[i]
            val rest = text.substring(i)
            val match: Pair<Span, Int>? = when {
                c == '`' -> close(text, i + 1, "`")?.let { e -> Span(text.substring(i + 1, e), code = true) to e + 1 }
                rest.startsWith("**") || rest.startsWith("__") -> {
                    val m = rest.substring(0, 2)
                    close(text, i + 2, m)?.takeIf { it > i + 2 }?.let { e -> Span(text.substring(i + 2, e), bold = true) to e + 2 }
                }
                (c == '*' || c == '_') && i + 1 < text.length && !text[i + 1].isWhitespace() && (i == 0 || !text[i - 1].isLetterOrDigit()) ->
                    close(text, i + 1, c.toString())?.takeIf { e -> e > i + 1 && !text[e - 1].isWhitespace() && (e + 1 >= text.length || !text[e + 1].isLetterOrDigit()) }
                        ?.let { e -> Span(text.substring(i + 1, e), italic = true) to e + 1 }
                c == '[' -> {
                    val endLabel = close(text, i + 1, "](")
                    val endUrl = endLabel?.let { close(text, it + 2, ")") }
                    if (endLabel != null && endUrl != null) Span(text.substring(i + 1, endLabel), link = text.substring(endLabel + 2, endUrl)) to endUrl + 1 else null
                }
                else -> null
            }
            if (match != null) {
                flush()
                out += match.first
                i = match.second
            } else {
                plain.append(c)
                i++
            }
        }
        flush()
        return out
    }

    private fun close(text: String, from: Int, marker: String): Int? = text.indexOf(marker, from).takeIf { it >= 0 }
}
