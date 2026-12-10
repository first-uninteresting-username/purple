package io.github.first_uninteresting_username.purple.core.audio

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class EarconPolicyTest {
    private val normal = EarconConditions(enabled = true, ringer = RingerMode.Normal, phoneMode = PhoneMode.Normal, modelSpeaking = false)

    @Test fun `plays at full volume normally`() {
        assertThat(EarconPolicy.volume(normal)).isEqualTo(EarconPolicy.FULL)
    }

    @Test fun `silent when the setting is off`() {
        assertThat(EarconPolicy.volume(normal.copy(enabled = false))).isNull()
    }

    @Test fun `silent on vibrate and silent ringer`() {
        assertThat(EarconPolicy.volume(normal.copy(ringer = RingerMode.Vibrate))).isNull()
        assertThat(EarconPolicy.volume(normal.copy(ringer = RingerMode.Silent))).isNull()
    }

    @Test fun `silent in a call or while ringing`() {
        PhoneMode.entries.filter { it != PhoneMode.Normal }.forEach {
            assertThat(EarconPolicy.volume(normal.copy(phoneMode = it))).isNull()
        }
    }

    @Test fun `ducked under the model's speech`() {
        assertThat(EarconPolicy.volume(normal.copy(modelSpeaking = true))).isEqualTo(EarconPolicy.DUCKED)
    }
}
