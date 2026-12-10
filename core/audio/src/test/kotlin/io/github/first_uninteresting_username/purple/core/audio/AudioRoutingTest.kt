package io.github.first_uninteresting_username.purple.core.audio

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AudioRoutingTest {
    private val speaker = RouteDevice(1, RouteKind.BuiltinSpeaker, "Phone")
    private val earpiece = RouteDevice(2, RouteKind.Other, "Earpiece")
    private val sco = RouteDevice(3, RouteKind.BluetoothSco, "Car kit")
    private val ble = RouteDevice(4, RouteKind.BleHeadset, "Buds")
    private val wired = RouteDevice(5, RouteKind.WiredHeadset, "Headset")

    @Test fun `speaker alone plays on the assistant usage without a communication device`() {
        assertThat(AudioRouting.choose(listOf(earpiece, speaker))).isEqualTo(RouteDecision(speaker, false, false))
    }

    @Test fun `bluetooth headset is selected as communication device with voice usage`() {
        assertThat(AudioRouting.choose(listOf(speaker, sco))).isEqualTo(RouteDecision(sco, true, true))
    }

    @Test fun `LE audio beats SCO, wired beats both`() {
        assertThat(AudioRouting.choose(listOf(speaker, sco, ble)).device).isEqualTo(ble)
        assertThat(AudioRouting.choose(listOf(speaker, sco, ble, wired))).isEqualTo(RouteDecision(wired, false, false))
    }

    @Test fun `never picks the earpiece and copes with nothing`() {
        assertThat(AudioRouting.choose(listOf(earpiece)).device).isNull()
        assertThat(AudioRouting.choose(emptyList())).isEqualTo(RouteDecision(null, false, false))
    }

    @Test fun `mid-session changes are announced, the first route is not`() {
        assertThat(AudioRouting.changeNotice(null, sco)).isNull()
        assertThat(AudioRouting.changeNotice(speaker, sco)).isEqualTo("Audio moved to Car kit")
        assertThat(AudioRouting.changeNotice(sco, speaker)).isEqualTo("Audio moved to the phone speaker")
        assertThat(AudioRouting.changeNotice(sco, sco.copy(name = "x"))).isNull()
    }
}
