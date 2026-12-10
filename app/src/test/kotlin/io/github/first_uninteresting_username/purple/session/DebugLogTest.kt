package io.github.first_uninteresting_username.purple.session

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class DebugLogTest {
    @Test fun `keeps the newest entries, truncated`() {
        var t = 0L
        val log = DebugLog(max = 2) { t++ }
        log.add("tool", "a"); log.add("tool", "b"); log.add("usage", "x".repeat(500))
        assertThat(log.entries.value.map { it.text.length }).containsExactly(1, 300).inOrder()
        assertThat(log.entries.value.first().text).isEqualTo("b")
    }
}
