package io.github.first_uninteresting_username.purple.core.live.text

import com.google.common.truth.Truth.assertThat
import io.github.first_uninteresting_username.purple.core.live.text.Markdown.Block
import io.github.first_uninteresting_username.purple.core.live.text.Markdown.Span
import org.junit.Test

class MarkdownTest {
    private fun plain(s: String) = listOf(Span(s))

    @Test fun `paragraphs join wrapped lines and split on blank lines`() {
        assertThat(Markdown.parse("One line\ncontinued.\n\nSecond.")).containsExactly(
            Block.Paragraph(plain("One line continued.")),
            Block.Paragraph(plain("Second.")),
        ).inOrder()
    }

    @Test fun `headings`() {
        assertThat(Markdown.parse("# Title\n### Small")).containsExactly(
            Block.Heading(1, plain("Title")),
            Block.Heading(3, plain("Small")),
        ).inOrder()
    }

    @Test fun `bold, italic, inline code and links`() {
        assertThat(Markdown.inline("a **b** _c_ `d()` [e](https://x.org) *f*")).containsExactly(
            Span("a "), Span("b", bold = true), Span(" "), Span("c", italic = true), Span(" "),
            Span("d()", code = true), Span(" "), Span("e", link = "https://x.org"), Span(" "), Span("f", italic = true),
        ).inOrder()
    }

    @Test fun `unclosed markers stay as text`() {
        assertThat(Markdown.inline("2 * 3 = 6 and **oops")).containsExactly(Span("2 * 3 = 6 and **oops"))
    }

    @Test fun `bullet and numbered lists with nesting`() {
        val md = "- one\n- two\n  - two a\n* three\n\n1. first\n2) second\n10. tenth"
        assertThat(Markdown.parse(md)).containsExactly(
            Block.ListBlock(ordered = false, items = listOf(
                Block.Item(0, plain("one"), null), Block.Item(0, plain("two"), null),
                Block.Item(1, plain("two a"), null), Block.Item(0, plain("three"), null),
            )),
            Block.ListBlock(ordered = true, items = listOf(
                Block.Item(0, plain("first"), 1), Block.Item(0, plain("second"), 2), Block.Item(0, plain("tenth"), 10),
            )),
        ).inOrder()
    }

    @Test fun `fenced code keeps its text exactly`() {
        val md = "Run:\n```kotlin\nfun main() {\n    println(\"**hi**\")\n}\n```\nDone."
        assertThat(Markdown.parse(md)).containsExactly(
            Block.Paragraph(plain("Run:")),
            Block.Code("kotlin", "fun main() {\n    println(\"**hi**\")\n}"),
            Block.Paragraph(plain("Done.")),
        ).inOrder()
    }

    @Test fun `an unclosed fence runs to the end`() {
        assertThat(Markdown.parse("```\na\nb")).containsExactly(Block.Code(null, "a\nb"))
    }

    @Test fun `tables, quotes and rules`() {
        val md = "| Unit | Value |\n|---|:--:|\n| km | **5** |\n| mi | 3.1 |\n\n> quoted\n> more\n\n---"
        assertThat(Markdown.parse(md)).containsExactly(
            Block.Table(
                header = listOf(plain("Unit"), plain("Value")),
                rows = listOf(listOf(plain("km"), listOf(Span("5", bold = true))), listOf(plain("mi"), plain("3.1"))),
            ),
            Block.Quote(plain("quoted more")),
            Block.Rule,
        ).inOrder()
    }

    @Test fun `plain text without markdown is one paragraph`() {
        assertThat(Markdown.parse("It is 5 km.")).containsExactly(Block.Paragraph(plain("It is 5 km.")))
        assertThat(Markdown.parse("  \n")).isEmpty()
    }

    @Test fun `isPlain - one unformatted paragraph only`() {
        assertThat(Markdown.isPlain("It is 5 km away.")).isTrue()
        assertThat(Markdown.isPlain("Wrapped\nline.")).isTrue()
        assertThat(Markdown.isPlain("One.\n\nTwo.")).isFalse()
        assertThat(Markdown.isPlain("It is **5 km**.")).isFalse()
        assertThat(Markdown.isPlain("- a\n- b")).isFalse()
        assertThat(Markdown.isPlain("```\ncode\n```")).isFalse()
    }
}
