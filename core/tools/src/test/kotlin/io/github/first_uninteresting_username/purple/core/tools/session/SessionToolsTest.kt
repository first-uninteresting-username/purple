package io.github.first_uninteresting_username.purple.core.tools.session

import com.google.common.truth.Truth.assertThat
import io.github.first_uninteresting_username.purple.core.tools.SideEffect
import io.github.first_uninteresting_username.purple.core.tools.ToolResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Test

class SessionToolsTest {
    private class Fake : SessionControls {
        val log = mutableListOf<String>()
        var refuse: String? = null
        override fun endAfterReply() { log += "end" }
        override suspend fun setScreenSharing(on: Boolean) = refuse.also { if (it == null) log += "share:$on" }
    }

    private val fake = Fake()
    private val tools = SessionTools(fake)

    @Test fun `end_conversation closes after the reply and works on the lock screen`() = runTest {
        assertThat(tools.endConversation.invoke(JsonObject(emptyMap()))).isInstanceOf(ToolResult.Ok::class.java)
        assertThat(fake.log).containsExactly("end")
        assertThat(tools.endConversation.spec.lockScreenAllowed).isTrue()
        assertThat(tools.all.all { it.spec.sideEffect == SideEffect.None }).isTrue()
    }

    @Test fun `share_screen toggles, needs unlock, and reports refusals`() = runTest {
        tools.shareScreen.invoke(JsonObject(mapOf("on" to JsonPrimitive(true))))
        tools.shareScreen.invoke(JsonObject(mapOf("on" to JsonPrimitive(false))))
        assertThat(fake.log).containsExactly("share:true", "share:false").inOrder()
        assertThat(tools.shareScreen.spec.lockScreenAllowed).isFalse()
        fake.refuse = "Phone control is off"
        assertThat((tools.shareScreen.invoke(JsonObject(mapOf("on" to JsonPrimitive(true)))) as ToolResult.Error).message).contains("off")
        assertThat(tools.shareScreen.invoke(JsonObject(emptyMap()))).isInstanceOf(ToolResult.Error::class.java)
    }
}
