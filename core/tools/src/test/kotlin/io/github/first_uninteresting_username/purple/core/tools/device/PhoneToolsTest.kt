package io.github.first_uninteresting_username.purple.core.tools.device

import com.google.common.truth.Truth.assertThat
import io.github.first_uninteresting_username.purple.core.tools.SideEffect
import io.github.first_uninteresting_username.purple.core.tools.ToolResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Test

class PhoneToolsTest {
    private class Fake : PhoneActions {
        val log = mutableListOf<String>()
        var contacts: ContactLookup = ContactLookup.Found(listOf(
            Contact("Ana Nowak", listOf(PhoneNumber("+48 600 100 200", "mobile"), PhoneNumber("+48 22 100 200", "work"))),
            Contact("Ben", listOf(PhoneNumber("123456", null))),
        ))
        var callOutcome = CallOutcome.Calling
        var vol = 40
        override suspend fun findContacts(query: String): ContactLookup = when (val c = contacts) {
            is ContactLookup.Found -> ContactLookup.Found(c.contacts.filter { it.name.contains(query, ignoreCase = true) })
            else -> c
        }
        override suspend fun call(number: String) = callOutcome.also { log += "call:$number" }
        override fun draftSms(number: String?, text: String) = true.also { log += "sms:$number:$text" }
        override fun share(text: String, packageName: String?) = true.also { log += "share:$packageName:$text" }
        override fun media(action: MediaAction) = true.also { log += "media:${action.wire}" }
        override fun volume(percent: Int?, delta: Int?): Int { vol = percent ?: (vol + (delta ?: 0)).coerceIn(0, 100); return vol }
        override fun torch(on: Boolean) = true.also { log += "torch:$on" }
        override fun dnd(on: Boolean) = DndOutcome.NeedsAccess
        override fun panel(panel: Panel) = true.also { log += "panel:${panel.wire}" }
    }

    private val fake = Fake()
    private val tools = PhoneTools(fake) { listOf(AppEntry("Signal", "org.signal")) }
    private fun args(vararg kv: Pair<String, String>) = JsonObject(kv.associate { it.first to JsonPrimitive(it.second) })

    @Test fun `calling confirms and needs unlock, media works locked`() {
        assertThat(tools.call.spec.sideEffect).isEqualTo(SideEffect.Calls)
        assertThat(tools.call.spec.lockScreenAllowed).isFalse()
        assertThat(tools.call.spec.confirmSummary!!(args("who" to "Ana"))).isEqualTo("Call Ana?")
        assertThat(tools.mediaControl.spec.lockScreenAllowed).isTrue()
        assertThat(tools.findContact.spec.lockScreenAllowed).isFalse()
    }

    @Test fun `calls a contact's mobile, or the requested type`() = runTest {
        tools.call.invoke(args("who" to "ana"))
        tools.call.invoke(args("who" to "Ana", "number_type" to "work"))
        tools.call.invoke(args("who" to "+48 600 999 000"))
        assertThat(fake.log).containsExactly("call:+48 600 100 200", "call:+48 22 100 200", "call:+48600999000").inOrder()
    }

    @Test fun `missing contacts are 'not visible', refused permission explained`() = runTest {
        assertThat((tools.call.invoke(args("who" to "Zed")) as ToolResult.Error).message).contains("visible to Purple")
        fake.contacts = ContactLookup.NoPermission
        assertThat((tools.findContact.invoke(args("name" to "Ana")) as ToolResult.Error).message).contains("isn't allowed")
    }

    @Test fun `dialer fallback is reported`() = runTest {
        fake.callOutcome = CallOutcome.DialerOpened
        val r = tools.call.invoke(args("who" to "Ben")) as ToolResult.Ok
        assertThat(r.value.toString()).contains("dialer_opened")
    }

    @Test fun `drafts, shares, media, volume, torch, panels`() = runTest {
        tools.draftMessage.invoke(args("to" to "Ben", "text" to "running late"))
        tools.shareToApp.invoke(args("text" to "https://x", "app" to "signal"))
        tools.mediaControl.invoke(args("action" to "next"))
        tools.flashlight.invoke(args("on" to "true"))
        tools.settingsPanel.invoke(args("panel" to "wifi"))
        assertThat(fake.log).containsExactly("sms:123456:running late", "share:org.signal:https://x", "media:next", "torch:true", "panel:wifi").inOrder()
        assertThat((tools.setVolume.invoke(args("change" to "-10")) as ToolResult.Ok).value.toString()).contains("30")
        assertThat((tools.doNotDisturb.invoke(args("on" to "true")) as ToolResult.Error).message).contains("access")
    }

    @Test fun `ambiguous numbers ask which`() {
        val nums = listOf(PhoneNumber("1", "home"), PhoneNumber("2", "work"))
        assertThat(PhoneTools.pickNumber(nums, null)).isNull()
        assertThat(PhoneTools.pickNumber(nums, "Work")!!.number).isEqualTo("2")
    }
}
