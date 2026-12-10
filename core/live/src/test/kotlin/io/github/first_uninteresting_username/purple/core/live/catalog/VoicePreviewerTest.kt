package io.github.first_uninteresting_username.purple.core.live.catalog

import com.google.common.truth.Truth.assertThat
import io.github.first_uninteresting_username.purple.core.live.session.FakeConnector
import io.github.first_uninteresting_username.purple.core.live.session.LiveEvent
import io.github.first_uninteresting_username.purple.core.live.session.LiveFailure
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VoicePreviewerTest {
    @get:Rule val tmp = TemporaryFolder()

    private val connector = FakeConnector()
    private fun previewer() = VoicePreviewer(connector, model = { "gemini-4-live" }, cache = FileVoicePreviewCache(tmp.root))

    @Test fun `generates a preview with a short Live session in that voice`() = runTest {
        val p = previewer()
        val r = async { p.preview("achird") }
        runCurrent()
        val s = connector.last
        assertThat(s.setup.voice).isEqualTo("achird")
        assertThat(s.setup.model).isEqualTo("gemini-4-live")
        assertThat(s.setup.tools.functions).isEmpty()
        assertThat(s.setup.transcription).isFalse()
        assertThat(s.sent).containsExactly("text:${VoicePreviewer.PREVIEW_TEXT}")
        s.emit(LiveEvent.Audio(byteArrayOf(1, 2)))
        s.emit(LiveEvent.Audio(byteArrayOf(3)))
        s.emit(LiveEvent.TurnComplete(null))
        assertThat(r.await()).isEqualTo(byteArrayOf(1, 2, 3))
        assertThat(s.closed).isTrue()
    }

    @Test fun `second preview of the same voice comes from the cache, even after restart`() = runTest {
        val first = async { previewer().preview("Puck") }
        runCurrent()
        connector.last.emit(LiveEvent.Audio(byteArrayOf(9)))
        connector.last.emit(LiveEvent.TurnComplete(null))
        first.await()

        assertThat(previewer().preview("Puck")).isEqualTo(byteArrayOf(9))
        assertThat(connector.sessions).hasSize(1)
    }

    @Test fun `a failed session throws and caches nothing`() = runTest {
        val p = previewer()
        val r = async { runCatching { p.preview("achird") } }
        runCurrent()
        connector.last.fail(LiveFailure.InvalidKey)
        assertThat(r.await().exceptionOrNull()).isInstanceOf(VoicePreviewException::class.java)
        assertThat(FileVoicePreviewCache(tmp.root).get("achird")).isNull()
    }

    @Test fun `a turn without audio is an error`() = runTest {
        val p = previewer()
        val r = async { runCatching { p.preview("achird") } }
        runCurrent()
        connector.last.emit(LiveEvent.TurnComplete(null))
        assertThat(r.await().exceptionOrNull()).isInstanceOf(VoicePreviewException::class.java)
    }

    @Test fun `cache file names are safe for any voice id`() {
        val c = FileVoicePreviewCache(tmp.root)
        c.put("../evil/Voice Name", byteArrayOf(5))
        assertThat(c.get("../evil/Voice Name")).isEqualTo(byteArrayOf(5))
        assertThat(tmp.root.listFiles()!!.map { it.name }).containsExactly("_evil_voice_name.pcm")
    }

    @Test fun `connect failure maps to a preview exception`() = runTest {
        connector.connectFailures += LiveFailure.Network
        assertThat(runCatching { previewer().preview("x") }.exceptionOrNull()).isInstanceOf(VoicePreviewException::class.java)
    }
}
