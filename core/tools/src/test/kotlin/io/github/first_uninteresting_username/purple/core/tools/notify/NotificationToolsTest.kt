package io.github.first_uninteresting_username.purple.core.tools.notify

import com.google.common.truth.Truth.assertThat
import io.github.first_uninteresting_username.purple.core.tools.ToolResult
import io.github.first_uninteresting_username.purple.core.tools.device.MediaAction
import io.github.first_uninteresting_username.purple.core.tools.device.PhoneActions
import io.github.first_uninteresting_username.purple.core.tools.device.PhoneTools
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test

class NotificationToolsTest {
    private val now = 1_000_000_000L

    private class Fake : NotificationAccess {
        override var granted = true
        var items = listOf<NotificationItem>()
        var media = listOf<MediaInfo>()
        val log = mutableListOf<String>()
        override fun notifications() = items
        override fun mediaSessions() = media
        override fun control(packageName: String, action: MediaAction) = true.also { log += "$packageName:${action.wire}" }
    }

    private val fake = Fake().apply {
        items = listOf(
            NotificationItem("Signal", "org.thoughtcrime.securesms", "Ana", "running late", now - 5 * 60_000, active = true, lines = listOf("Ana: running late")),
            NotificationItem("Gmail", "com.google.android.gm", "Invoice", "Your invoice…", now - 3 * 3_600_000, active = false),
            NotificationItem("Signal", "org.thoughtcrime.securesms", "Bob", "hi", now - 30_000, active = true),
        )
        media = listOf(
            MediaInfo("Spotify", "com.spotify.music", "Song", "Artist", "Album", playing = false),
            MediaInfo("Music", "org.music", "Other", null, null, playing = true, positionMs = 61_000, durationMs = 200_000),
        )
    }
    private val tools = NotificationTools(fake, now = { now })
    private fun args(vararg kv: Pair<String, String>) = JsonObject(kv.associate { it.first to JsonPrimitive(it.second) })

    @Test fun `reads all apps newest first, filters by app, needs unlock`() = runTest {
        val r = tools.readNotifications.invoke(JsonObject(emptyMap())) as ToolResult.Ok
        val list = r.value["notifications"]!!.jsonArray.map { it.jsonObject }
        assertThat(list.map { it["title"]!!.jsonPrimitive.content }).containsExactly("Bob", "Ana", "Invoice").inOrder()
        assertThat(list[1]["when"]!!.jsonPrimitive.content).isEqualTo("5 min ago")
        assertThat(list[2]["removed"]!!.jsonPrimitive.content).isEqualTo("true")
        val signal = (tools.readNotifications.invoke(args("app" to "signal")) as ToolResult.Ok).value["notifications"]!!.jsonArray
        assertThat(signal).hasSize(2)
        assertThat(tools.readNotifications.spec.lockScreenAllowed).isFalse()
        assertThat(tools.nowPlaying.spec.lockScreenAllowed).isTrue()
    }

    @Test fun `now playing lists the playing app first`() = runTest {
        val r = tools.nowPlaying.invoke(JsonObject(emptyMap())) as ToolResult.Ok
        val first = r.value["media"]!!.jsonArray.first().jsonObject
        assertThat(first["app"]!!.jsonPrimitive.content).isEqualTo("Music")
        assertThat(first["progress"]!!.jsonPrimitive.content).isEqualTo("1:01 of 3:20")
    }

    @Test fun `no access is explained`() = runTest {
        fake.granted = false
        assertThat((tools.readNotifications.invoke(JsonObject(emptyMap())) as ToolResult.Error).message).contains("notification access")
        assertThat(tools.controlMedia(MediaAction.Pause, null)).isNull()
        assertThat(tools.controlMedia(MediaAction.Pause, "Spotify")).isInstanceOf(ToolResult.Error::class.java)
    }

    @Test fun `media_control targets the playing app or the named one, else media keys`() = runTest {
        val keys = mutableListOf<String>()
        val phone = object : PhoneActions {
            override suspend fun findContacts(query: String) = throw UnsupportedOperationException()
            override suspend fun call(number: String) = throw UnsupportedOperationException()
            override fun draftSms(number: String?, text: String) = false
            override fun share(text: String, packageName: String?) = false
            override fun media(action: MediaAction) = true.also { keys += action.wire }
            override fun volume(percent: Int?, delta: Int?) = 0
            override fun torch(on: Boolean) = false
            override fun dnd(on: Boolean) = throw UnsupportedOperationException()
            override fun panel(panel: io.github.first_uninteresting_username.purple.core.tools.device.Panel) = false
        }
        val media = PhoneTools(phone, notifications = tools).mediaControl
        media.invoke(args("action" to "pause"))
        media.invoke(args("action" to "next", "app" to "spotify"))
        assertThat(fake.log).containsExactly("org.music:pause", "com.spotify.music:next").inOrder()
        assertThat(media.invoke(args("action" to "play", "app" to "Tidal"))).isInstanceOf(ToolResult.Error::class.java)
        fake.granted = false
        media.invoke(args("action" to "play"))
        assertThat(keys).containsExactly("play")
    }
}
