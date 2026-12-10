package io.github.first_uninteresting_username.purple.core.live.session

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ThinkingToggleTest {
    @Test fun `harder is one level above the default`() {
        val p = CapabilityProfile.Gemini4Live
        assertThat(ThinkingToggle.harder(null, p)).isEqualTo(ThinkingLevel.LOW)
        assertThat(ThinkingToggle.harder(ThinkingLevel.MINIMAL, p)).isEqualTo(ThinkingLevel.LOW)
        assertThat(ThinkingToggle.harder(ThinkingLevel.LOW, p)).isEqualTo(ThinkingLevel.MEDIUM)
        assertThat(ThinkingToggle.harder(ThinkingLevel.HIGH, p)).isNull()
        assertThat(ThinkingToggle.harder(null, CapabilityProfile.conservative)).isNull()
        assertThat(ThinkingToggle.label(null)).isEqualTo("Fast")
        assertThat(ThinkingToggle.label(ThinkingLevel.MEDIUM)).isEqualTo("Think: medium")
    }
}
