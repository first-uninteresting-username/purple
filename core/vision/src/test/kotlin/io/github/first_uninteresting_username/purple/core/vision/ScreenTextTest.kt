package io.github.first_uninteresting_username.purple.core.vision

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ScreenTextTest {
    @Test fun `reading order, deduplicated, whitespace collapsed`() {
        val tree = ScreenNode(null, null, listOf(
            ScreenNode("Inbox", null),
            ScreenNode(null, "Compose", listOf(ScreenNode("  Ana:\n lunch at 1? ", null))),
            ScreenNode("Inbox", null),
        ))
        assertThat(ScreenText.flatten(listOf(tree))).isEqualTo("Inbox\nCompose\nAna: lunch at 1?")
    }

    @Test fun `long screens are cut`() {
        val tree = ScreenNode(null, null, (1..100).map { ScreenNode("line number $it", null) })
        val text = ScreenText.flatten(listOf(tree), maxChars = 50)
        assertThat(text.length).isAtMost(51)
        assertThat(text).endsWith("…")
    }
}
