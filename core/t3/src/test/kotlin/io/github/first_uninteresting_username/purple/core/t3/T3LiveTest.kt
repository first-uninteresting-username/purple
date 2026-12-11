package io.github.first_uninteresting_username.purple.core.t3

import com.google.common.truth.Truth.assertThat
import kotlin.random.Random
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

class T3LiveTest {
    private fun thread(id: String, status: ThreadStatus, needsAnswer: Boolean = false) =
        T3Thread(id, "p", "T $id", status, needsAnswer, null, null, null, null, false)

    private class FakeLink : T3Link {
        val events = Channel<ShellEvent>(Channel.UNLIMITED)
        var closed = false
        val sent = mutableListOf<String>()
        override fun shell(): Flow<ShellEvent> = events.receiveAsFlow()
        override suspend fun launchThread(projectId: String, title: String, text: String, defaults: ThreadDefaults) = "new".also { sent += "launch:$text" }
        override suspend fun sendMessage(threadId: String, text: String) { sent += "send:$threadId:$text" }
        override suspend fun dispatch(command: kotlinx.serialization.json.JsonObject) { sent += "dispatch:$command" }
        override suspend fun call(method: String, payload: kotlinx.serialization.json.JsonObject): kotlinx.serialization.json.JsonElement = kotlinx.serialization.json.JsonObject(emptyMap())
        override fun close() { closed = true; events.close() }
    }

    private val noJitter = object : Random() { override fun nextBits(bitCount: Int) = 0; override fun nextDouble() = 0.5 }

    @Test fun `backoff doubles to a 30 s cap and resets`() {
        val b = Backoff(random = noJitter)
        assertThat((1..7).map { b.next().inWholeSeconds }).containsExactly(1L, 2L, 4L, 8L, 16L, 30L, 30L).inOrder()
        b.reset()
        assertThat(b.next().inWholeSeconds).isEqualTo(1)
    }

    @Test fun `notices only for watched threads`() = runTest {
        val link = FakeLink()
        val live = T3Live(backgroundScope, connect = { link }, backoff = Backoff(random = noJitter))
        val notices = mutableListOf<ThreadNotice>()
        backgroundScope.launch { live.notices.collect { notices += it } }
        live.watch("a")
        live.start()
        link.events.send(ShellEvent.Snapshot(T3Shell(1, emptyList(), listOf(thread("a", ThreadStatus.Running), thread("b", ThreadStatus.Running)))))
        runCurrent()
        assertThat(live.state.value).isEqualTo(T3LinkState.Connected)
        link.events.send(ShellEvent.ThreadUpdated(thread("b", ThreadStatus.Completed)))
        link.events.send(ShellEvent.ThreadUpdated(thread("a", ThreadStatus.Waiting, needsAnswer = true)))
        link.events.send(ShellEvent.ThreadUpdated(thread("a", ThreadStatus.Completed)))
        runCurrent()
        assertThat(notices.map { it::class.simpleName to it.thread.id }).containsExactly("NeedsAnswer" to "a", "Finished" to "a").inOrder()
        assertThat(live.shell.value!!.threads.first { it.id == "b" }.status).isEqualTo(ThreadStatus.Completed)
    }

    @Test fun `reconnects with backoff after a drop and resets after a snapshot`() = runTest {
        val links = mutableListOf<FakeLink>()
        var failures = 2
        val live = T3Live(backgroundScope, connect = {
            if (failures-- > 0) throw T3Exception(T3Failure.Network, "down")
            FakeLink().also { links += it }
        }, backoff = Backoff(random = noJitter))
        live.start()
        runCurrent()
        assertThat(live.state.value).isEqualTo(T3LinkState.Retrying("down", 1.seconds))
        advanceTimeBy(1001)
        assertThat(live.state.value).isEqualTo(T3LinkState.Retrying("down", 2.seconds))
        advanceTimeBy(2001)
        assertThat(live.state.value).isEqualTo(T3LinkState.Connecting)
        links.last().events.send(ShellEvent.Snapshot(T3Shell(1, emptyList(), emptyList())))
        runCurrent()
        assertThat(live.state.value).isEqualTo(T3LinkState.Connected)
        links.last().events.close() // server went away
        runCurrent()
        assertThat(live.state.value).isEqualTo(T3LinkState.Retrying("stream ended", 1.seconds))
        live.stop()
        assertThat(live.state.value).isEqualTo(T3LinkState.Idle)
    }

    @Test fun `unauthorized stops retrying and link() says to pair again`() = runTest {
        val live = T3Live(backgroundScope, connect = { throw T3Exception(T3Failure.Unauthorized, "401") })
        val e = runCatching { live.link() }.exceptionOrNull() as T3Exception
        assertThat(e.failure).isEqualTo(T3Failure.Unauthorized)
        assertThat(live.state.value).isEqualTo(T3LinkState.Unauthorized)
    }

    @Test fun `link waits for the connection`() = runTest {
        val link = FakeLink()
        val live = T3Live(backgroundScope, connect = { link })
        val got = backgroundScope.async { live.link() }
        runCurrent()
        assertThat(got.isCompleted).isFalse()
        link.events.send(ShellEvent.Snapshot(T3Shell(1, emptyList(), emptyList())))
        assertThat(got.await()).isSameInstanceAs(link)
    }
}

