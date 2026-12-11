package io.github.first_uninteresting_username.purple.core.tools.device

import com.google.common.truth.Truth.assertThat
import io.github.first_uninteresting_username.purple.core.tools.ToolResult
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Test

class DeviceToolsTest {
    private val zone = ZoneId.of("Europe/Warsaw")
    private val now = ZonedDateTime.of(2026, 12, 10, 12, 0, 0, 0, zone)

    private class Fake(private val now: ZonedDateTime) : DeviceActions {
        val log = mutableListOf<String>()
        var handled = true
        override fun now() = now
        override fun setTimer(seconds: Int, label: String?) = handled.also { log += "timer:$seconds:$label" }
        override fun setAlarm(hour: Int, minute: Int, label: String?) = handled.also { log += "alarm:$hour:$minute:$label" }
        override fun addCalendarReminder(title: String, at: ZonedDateTime) = handled.also { log += "calendar:$title:${at.toLocalDateTime()}" }
        override fun launcherApps() = listOf(AppEntry("Signal", "org.thoughtcrime.securesms"), AppEntry("Settings", "com.android.settings"), AppEntry("Vanadium", "app.vanadium.browser"), AppEntry("Secure Camera", "app.grapheneos.camera"))
        override fun openApp(packageName: String) = handled.also { log += "app:$packageName" }
        override fun openUrl(url: String) = handled.also { log += "url:$url" }
        override fun navigate(destination: String) = handled.also { log += "geo:$destination" }
        override fun copyToClipboard(text: String) = handled.also { log += "clip:$text" }
    }

    private val fake = Fake(now)
    private val tools = DeviceTools(fake)
    private fun args(vararg kv: Pair<String, String>) = JsonObject(kv.associate { it.first to JsonPrimitive(it.second) })

    @Test fun `timers and alarms work locked without asking, the rest needs unlock`() {
        assertThat(tools.setTimer.spec.lockScreenAllowed).isTrue()
        assertThat(tools.setAlarm.spec.sideEffect.needsConfirmation).isFalse()
        assertThat(tools.openApp.spec.lockScreenAllowed).isFalse()
        assertThat(tools.setReminder.spec.sideEffect.needsConfirmation).isTrue()
    }

    @Test fun `copy to clipboard keeps the text as given, works locked, never asks`() = runTest {
        assertThat(tools.copyToClipboard.spec.lockScreenAllowed).isTrue()
        assertThat(tools.copyToClipboard.spec.sideEffect.needsConfirmation).isFalse()
        val r = tools.copyToClipboard.invoke(args("text" to "  line one\n  42 ")) as ToolResult.Ok
        assertThat(fake.log).containsExactly("clip:  line one\n  42 ")
        assertThat(r.value.toString()).contains("copied")
        assertThat(tools.copyToClipboard.invoke(args("text" to "   "))).isInstanceOf(ToolResult.Error::class.java)
        assertThat(tools.copyToClipboard.invoke(args("text" to "x".repeat(100_001)))).isInstanceOf(ToolResult.Error::class.java)
        fake.handled = false
        assertThat(tools.copyToClipboard.invoke(args("text" to "y"))).isInstanceOf(ToolResult.Error::class.java)
    }

    @Test fun `timer`() = runTest {
        val r = tools.setTimer.invoke(args("seconds" to "630", "label" to "pasta")) as ToolResult.Ok
        assertThat(fake.log).containsExactly("timer:630:pasta")
        assertThat(r.value.toString()).contains("10 minutes 30 seconds")
        assertThat(tools.setTimer.invoke(args("seconds" to "0"))).isInstanceOf(ToolResult.Error::class.java)
    }

    @Test fun `alarm parses 24h time`() = runTest {
        tools.setAlarm.invoke(args("time" to "7:05"))
        assertThat(fake.log).containsExactly("alarm:7:5:null")
        assertThat(tools.setAlarm.invoke(args("time" to "25:00"))).isInstanceOf(ToolResult.Error::class.java)
    }

    @Test fun `reminders soon become alarms, later ones calendar events`() = runTest {
        tools.setReminder.invoke(args("what" to "call mum", "at" to "2026-12-10T18:30"))
        tools.setReminder.invoke(args("what" to "dentist", "at" to "2026-12-14T09:00"))
        assertThat(fake.log).containsExactly("alarm:18:30:Reminder: call mum", "calendar:dentist:2026-12-14T09:00").inOrder()
        assertThat((tools.setReminder.invoke(args("what" to "x", "at" to "2026-12-09T09:00")) as ToolResult.Error).message).contains("passed")
    }

    @Test fun `apps match by name`() = runTest {
        tools.openApp.invoke(args("name" to "signal"))
        tools.openApp.invoke(args("name" to "camera"))
        assertThat(fake.log).containsExactly("app:org.thoughtcrime.securesms", "app:app.grapheneos.camera").inOrder()
        assertThat(DeviceTools.matchApp(fake.launcherApps(), "s")).isNull() // ambiguous
    }

    @Test fun `app names don't have to match exactly`() {
        val apps = listOf(
            AppEntry("Chrome", "com.android.chrome"), AppEntry("WhatsApp", "com.whatsapp"), AppEntry("Spotify", "com.spotify.music"),
            AppEntry("Secure Camera", "app.grapheneos.camera"), AppEntry("Firefox Nightly", "org.mozilla.fenix"),
            AppEntry("Google Maps", "com.google.android.apps.maps"), AppEntry("Clock", "com.android.deskclock"),
            AppEntry("Mapy.cz", "cz.seznam.mapy"), AppEntry("Uber Eats", "com.ubercab.eats"), AppEntry("Uber", "com.ubercab"),
        )
        fun m(name: String) = DeviceTools.matchApp(apps, name)?.label
        assertThat(m("Google Chrome")).isEqualTo("Chrome")
        assertThat(m("whats app")).isEqualTo("WhatsApp")
        assertThat(m("the Spotify app")).isEqualTo("Spotify")
        assertThat(m("spotfy")).isEqualTo("Spotify")
        assertThat(m("camera")).isEqualTo("Secure Camera")
        assertThat(m("firefox")).isEqualTo("Firefox Nightly")
        assertThat(m("maps")).isEqualTo("Google Maps")
        assertThat(m("mapy cz")).isEqualTo("Mapy.cz")
        assertThat(m("Uber")).isEqualTo("Uber") // exact beats "Uber Eats"
        assertThat(m("UBER EATS")).isEqualTo("Uber Eats")
        assertThat(m("fenix")).isEqualTo("Firefox Nightly") // package name
        assertThat(m("zegar")).isNull()
    }

    @Test fun `a name that doesn't resolve lists what's close`() = runTest {
        val err = tools.openApp.invoke(args("name" to "Sygnal messenger")) as ToolResult.Error
        assertThat(err.message).contains("Signal")
        val ambiguous = tools.openApp.invoke(args("name" to "s")) as ToolResult.Error
        assertThat(ambiguous.message).contains("Several apps")
    }

    @Test fun `links get https and maps use geo`() = runTest {
        tools.openUrl.invoke(args("url" to "grapheneos.org"))
        tools.navigate.invoke(args("destination" to "Warsaw Central"))
        assertThat(fake.log).containsExactly("url:https://grapheneos.org", "geo:Warsaw Central").inOrder()
        assertThat(tools.openUrl.invoke(args("url" to "not a url"))).isInstanceOf(ToolResult.Error::class.java)
    }

    @Test fun `nothing handled it`() = runTest {
        fake.handled = false
        assertThat((tools.navigate.invoke(args("destination" to "x")) as ToolResult.Error).message).contains("maps")
    }
}
