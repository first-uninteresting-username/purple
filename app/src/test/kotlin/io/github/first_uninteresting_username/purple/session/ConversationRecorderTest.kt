package io.github.first_uninteresting_username.purple.session

import com.google.common.truth.Truth.assertThat
import io.github.first_uninteresting_username.purple.core.data.db.HistoryStore
import io.github.first_uninteresting_username.purple.core.data.db.SourceKind
import io.github.first_uninteresting_username.purple.core.data.db.Speaker
import io.github.first_uninteresting_username.purple.core.data.db.ToolCallStatus
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

class ConversationRecorderTest {
    private class FakeStore : HistoryStore {
        val log = mutableListOf<String>()
        override suspend fun startConversation(model: String, at: Long) = 7L.also { log += "start:$model" }
        override suspend fun addTurn(conversationId: Long, speaker: Speaker, text: String, at: Long) { log += "turn:$conversationId:$speaker:$text" }
        override suspend fun addSource(conversationId: Long, url: String, title: String?, kind: SourceKind, at: Long) { log += "source:$url" }
        override suspend fun toolStarted(conversationId: Long, callId: String, name: String, argsJson: String, at: Long) { log += "tool:$callId:$name" }
        override suspend fun toolFinished(conversationId: Long, callId: String, status: ToolCallStatus, resultJson: String?, at: Long) { log += "done:$callId:$status" }
        override suspend fun endConversation(conversationId: Long, at: Long, title: String?) { log += "end:$conversationId:$title" }
        override suspend fun prior(conversationId: Long) = null
    }

    @Test fun `records in order, titles from the first user line, dedupes sources`() = runTest {
        val store = FakeStore()
        val r = ConversationRecorder(backgroundScope, store, "gemini-4-live")
        r.turn(fromUser = true, text = "  What's the weather in Warsaw tomorrow?  ")
        r.turn(fromUser = false, text = "Cloudy, around three degrees.")
        r.source("https://a", "A")
        r.source("https://a", "A again")
        r.toolStarted("c1", "quick_search", "{}")
        r.toolFinished("c1", ToolCallStatus.OK, "{}")
        r.turn(fromUser = true, text = "thanks")
        r.end()
        runCurrent()
        assertThat(store.log).containsExactly(
            "start:gemini-4-live",
            "turn:7:USER:What's the weather in Warsaw tomorrow?",
            "turn:7:MODEL:Cloudy, around three degrees.",
            "source:https://a",
            "tool:c1:quick_search",
            "done:c1:OK",
            "turn:7:USER:thanks",
            "end:7:What's the weather in Warsaw tomorrow?",
        ).inOrder()
        assertThat(r.id).isEqualTo(7)
    }

    @Test fun `a continued conversation appends to its row and skips sources it already has`() = runTest {
        val store = FakeStore()
        val r = ConversationRecorder(backgroundScope, store, "gemini-4-live", continuing = 3L, knownSources = setOf("https://old"))
        assertThat(r.id).isEqualTo(3)
        r.turn(fromUser = true, text = "And on Sunday?")
        r.source("https://old", "Old")
        r.source("https://new", "New")
        r.end()
        runCurrent()
        assertThat(store.log).containsExactly("turn:3:USER:And on Sunday?", "source:https://new", "end:3:And on Sunday?").inOrder()
    }

    @Test fun `a continued conversation where nothing was said is left as it was`() = runTest {
        val store = FakeStore()
        val r = ConversationRecorder(backgroundScope, store, "m", continuing = 3L)
        r.end()
        runCurrent()
        assertThat(store.log).isEmpty()
    }

    @Test fun `a session with nothing said leaves no conversation`() = runTest {
        val store = FakeStore()
        val r = ConversationRecorder(backgroundScope, store, "m")
        r.turn(true, "   ")
        r.end()
        runCurrent()
        assertThat(store.log).isEmpty()
        assertThat(r.awaitId()).isNull()
    }

    @Test fun `long first lines are shortened for the title and nothing is written after end`() = runTest {
        val store = FakeStore()
        val r = ConversationRecorder(backgroundScope, store, "m")
        r.turn(true, "x".repeat(100))
        r.end()
        r.turn(true, "late")
        runCurrent()
        assertThat(store.log.last()).isEqualTo("end:7:" + "x".repeat(59) + "…")
        assertThat(store.log.none { it.contains("late") }).isTrue()
    }

    @Test fun `caption log hands finished lines to history`() {
        val done = mutableListOf<String>()
        val log = CaptionLog(onLineDone = { s, t -> done += "$s:$t" })
        log.append(io.github.first_uninteresting_username.purple.feature.sheet.Speaker.User, "hel")
        log.append(io.github.first_uninteresting_username.purple.feature.sheet.Speaker.User, "lo")
        log.append(io.github.first_uninteresting_username.purple.feature.sheet.Speaker.Model, "hi")
        assertThat(done).containsExactly("User:hello")
        log.endTurn()
        log.finish()
        assertThat(done).containsExactly("User:hello", "Model:hi").inOrder()
    }
}
