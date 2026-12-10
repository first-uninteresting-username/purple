package io.github.first_uninteresting_username.purple.core.tools.screen

import com.google.common.truth.Truth.assertThat
import io.github.first_uninteresting_username.purple.core.tools.ToolResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test

class ScreenToolsTest {
    private class Fake(var ctx: ScreenContext?) : ScreenAccess {
        var sent = 0
        override fun latest() = ctx
        override suspend fun sendScreenshot() = true.also { sent++ }
    }

    @Test fun `sends the screenshot only when called and returns the text`() = runTest {
        val fake = Fake(ScreenContext("Inbox\nAna: lunch?", hasScreenshot = true, app = "Mail"))
        val r = ScreenTools(fake).viewScreen.invoke(JsonObject(emptyMap())) as ToolResult.Ok
        assertThat(r.value["screen_text"]!!.jsonPrimitive.content).contains("lunch")
        assertThat(r.value["screenshot"]!!.jsonPrimitive.content).isEqualTo("sent as the next image")
        assertThat(fake.sent).isEqualTo(1)
    }

    @Test fun `no capture explains why`() = runTest {
        val r = ScreenTools(Fake(null)).viewScreen.invoke(JsonObject(emptyMap()))
        assertThat((r as ToolResult.Error).message).contains("No screen was captured")
        assertThat(ScreenTools(Fake(null)).viewScreen.spec.lockScreenAllowed).isFalse()
    }
}
