package io.github.first_uninteresting_username.purple.feature.sheet

import com.google.common.truth.Truth.assertThat
import io.github.first_uninteresting_username.purple.core.live.state.Presence
import org.junit.Test

class PresenceSpecTest {
    @Test fun `soft and calm table from the plan`() {
        val table = Presence.entries.associateWith { PresenceSpec.of(it) }
        assertThat(table[Presence.Hidden]).isNull()
        fun row(p: Presence) = table.getValue(p)!!.let { Triple(it.shape, it.motion, it.color) }
        assertThat(row(Presence.Connecting)).isEqualTo(Triple(PresenceShapeName.Circle, PresenceMotion.SlowBreathe, ColorRole.Outline))
        assertThat(row(Presence.Listening)).isEqualTo(Triple(PresenceShapeName.Cookie9Sided, PresenceMotion.SlowRotation, ColorRole.Primary))
        assertThat(row(Presence.UserSpeaking)).isEqualTo(Triple(PresenceShapeName.SoftBurst, PresenceMotion.ScaleWithUser, ColorRole.Primary))
        assertThat(row(Presence.Thinking)).isEqualTo(Triple(PresenceShapeName.Clover4Leaf, PresenceMotion.FastSpinWavy, ColorRole.Tertiary))
        assertThat(row(Presence.Searching)).isEqualTo(Triple(PresenceShapeName.Cookie12Sided, PresenceMotion.RotateWithOrbit, ColorRole.Secondary))
        assertThat(row(Presence.Speaking)).isEqualTo(Triple(PresenceShapeName.Sunny, PresenceMotion.PulseWithModel, ColorRole.Primary))
        assertThat(row(Presence.Acting)).isEqualTo(Triple(PresenceShapeName.Pill, PresenceMotion.Drift, ColorRole.Tertiary))
        assertThat(row(Presence.Confirm)).isEqualTo(Triple(PresenceShapeName.Gem, PresenceMotion.QuickBreathe, ColorRole.Tertiary))
        assertThat(row(Presence.Reconnecting)).isEqualTo(Triple(PresenceShapeName.Circle, PresenceMotion.WavyOutline, ColorRole.Outline))
        assertThat(row(Presence.Error)).isEqualTo(Triple(PresenceShapeName.Square, PresenceMotion.Settle, ColorRole.Error))
    }

    @Test fun `only the two voice states react to amplitude`() {
        val reacting = Presence.entries.filter { PresenceSpec.of(it)?.reactsToVoice == true }
        assertThat(reacting).containsExactly(Presence.UserSpeaking, Presence.Speaking)
    }

    @Test fun `voice scale is plus minus eight percent and clamped`() {
        assertThat(PresenceMotionSpec.voiceScale(0f)).isEqualTo(1f)
        assertThat(PresenceMotionSpec.voiceScale(1f)).isWithin(1e-6f).of(1.08f)
        assertThat(PresenceMotionSpec.voiceScale(5f)).isWithin(1e-6f).of(1.08f)
        assertThat(PresenceMotionSpec.MORPH_DAMPING).isEqualTo(0.8f)
        assertThat(PresenceMotionSpec.MORPH_STIFFNESS).isEqualTo(380f)
    }

    @Test fun `thinking and reconnecting have a wavy edge, nothing else does`() {
        val wavy = Presence.entries.filter { p -> PresenceSpec.of(p)?.let { PresenceMotionSpec.wave(it.motion) } != null }
        assertThat(wavy).containsExactly(Presence.Thinking, Presence.Reconnecting)
    }

    @Test fun `wave pushes points radially and keeps the centre`() {
        val w = PresenceMotionSpec.Wave(amplitude = 0.1f, count = 4, speedRadPerSec = 1f)
        // theta = 0, sin(pi/2) = 1 → 10% further out.
        val (x, y) = PresenceMotionSpec.wavy(1f, 0.5f, phase = (Math.PI / 2).toFloat(), w)
        assertThat(x).isWithin(1e-5f).of(1.05f)
        assertThat(y).isWithin(1e-5f).of(0.5f)
        // phase = -pi/2 → 10% further in.
        val (x2, _) = PresenceMotionSpec.wavy(1f, 0.5f, phase = (-Math.PI / 2).toFloat(), w)
        assertThat(x2).isWithin(1e-5f).of(0.95f)
        assertThat(PresenceMotionSpec.wavy(0.5f, 0.5f, 1f, w)).isEqualTo(0.5f to 0.5f)
    }
}
