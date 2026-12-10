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

    @Test fun `tap goes one level above the default, and back to the default from any other level`() {
        val p = CapabilityProfile.Gemini4Live
        assertThat(ThinkingToggle.tap(current = null, default = null, p)).isEqualTo(ThinkingLevel.LOW)
        assertThat(ThinkingToggle.tap(current = ThinkingLevel.MINIMAL, default = null, p)).isEqualTo(ThinkingLevel.LOW)
        assertThat(ThinkingToggle.tap(current = ThinkingLevel.LOW, default = null, p)).isNull()
        assertThat(ThinkingToggle.tap(current = ThinkingLevel.HIGH, default = ThinkingLevel.LOW, p)).isEqualTo(ThinkingLevel.LOW)
        assertThat(ThinkingToggle.tap(current = ThinkingLevel.HIGH, default = ThinkingLevel.HIGH, p)).isEqualTo(ThinkingLevel.HIGH)
    }

    @Test fun `menu offers the thinking levels the model supports`() {
        assertThat(ThinkingToggle.menuLevels(CapabilityProfile.Gemini4Live))
            .containsExactly(ThinkingLevel.LOW, ThinkingLevel.MEDIUM, ThinkingLevel.HIGH).inOrder()
        assertThat(ThinkingToggle.menuLevels(CapabilityProfile.Gemini4Live.copy(thinkingLevels = setOf(ThinkingLevel.MINIMAL, ThinkingLevel.LOW))))
            .containsExactly(ThinkingLevel.LOW)
        assertThat(ThinkingToggle.menuLevels(CapabilityProfile.conservative)).isEmpty()
    }

    @Test fun `raised means a level other than the default is in effect`() {
        assertThat(ThinkingToggle.raised(current = ThinkingLevel.MINIMAL, default = null)).isFalse()
        assertThat(ThinkingToggle.raised(current = ThinkingLevel.LOW, default = null)).isTrue()
        assertThat(ThinkingToggle.raised(current = ThinkingLevel.LOW, default = ThinkingLevel.MEDIUM)).isTrue()
    }
}
