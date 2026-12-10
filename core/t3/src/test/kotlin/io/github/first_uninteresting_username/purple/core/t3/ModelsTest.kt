package io.github.first_uninteresting_username.purple.core.t3

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Test

fun fixture(name: String): String = ModelsTest::class.java.getResource("/t3/$name")!!.readText()

class ModelsTest {
    private val shell = T3Json.shell(Json.parseToJsonElement(fixture("shell_snapshot.json")).jsonObject["snapshot"]!!.jsonObject)

    @Test fun `parses projects and threads from a recorded snapshot`() {
        assertThat(shell.projects.map { it.title }).containsExactly("purple-verify-scratch", "website")
        assertThat(shell.threads.map { it.title to it.status }).containsExactly(
            "Fix the contact form" to ThreadStatus.Completed,
            "Migrate to the new router" to ThreadStatus.Running,
            "Write release notes" to ThreadStatus.Waiting,
        )
        assertThat(shell.threads.single { it.needsAnswer }.title).isEqualTo("Write release notes")
        assertThat(shell.threads.first().modelSelection!!["instanceId"].toString()).isEqualTo("\"claudeAgent\"")
        assertThat(shell.threads.first().runtimeMode).isEqualTo("approval-required")
    }

    @Test fun `transcript keeps user and assistant messages in order`() {
        val messages = T3Json.messages(Json.parseToJsonElement(fixture("transcript.json")).jsonObject)
        assertThat(messages.map { it.fromUser to it.text }).containsExactly(
            true to "Reply with exactly the word: pong. Do not use any tools.",
            false to "pong",
        ).inOrder()
    }

    @Test fun `non blocking questions do not count as needing an answer`() {
        val t = T3Json.thread(Json.parseToJsonElement("""{"id":"t","status":"running","pendingRuntimeRequest":{"id":"r","kind":"x","blocking":false}}""").jsonObject)
        assertThat(t.needsAnswer).isFalse()
        assertThat(T3Json.thread(Json.parseToJsonElement("""{"id":"t","status":"what"}""").jsonObject).status).isEqualTo(ThreadStatus.Unknown)
    }

    @Test fun `shell applies updates and removals`() {
        val updated = shell.threads[1].copy(status = ThreadStatus.Completed)
        val s = shell.apply(ShellEvent.ThreadUpdated(updated)).apply(ShellEvent.ThreadRemoved(shell.threads[0].id))
        assertThat(s.threads.map { it.status }).containsExactly(ThreadStatus.Waiting, ThreadStatus.Completed)
    }

    @Test fun `credentials round trip through their stored form and never print the token`() {
        val c = T3Credentials("https://t3.example.net", "SECRET", 1_800_000_000_000, "nisha")
        assertThat(T3Credentials.decode(c.encode())).isEqualTo(c)
        assertThat(T3Credentials.decode(T3Credentials("o", "t", null).encode())).isEqualTo(T3Credentials("o", "t", null))
        assertThat(T3Credentials.decode("garbage")).isNull()
        assertThat(c.toString()).doesNotContain("SECRET")
        assertThat(c.expired(1_800_000_000_000)).isTrue()
        assertThat(c.expired(1_700_000_000_000)).isFalse()
    }
}
