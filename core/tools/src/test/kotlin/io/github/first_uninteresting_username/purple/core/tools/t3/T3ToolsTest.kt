package io.github.first_uninteresting_username.purple.core.tools.t3

import com.google.common.truth.Truth.assertThat
import io.github.first_uninteresting_username.purple.core.t3.T3Exception
import io.github.first_uninteresting_username.purple.core.t3.T3Failure
import io.github.first_uninteresting_username.purple.core.t3.T3Message
import io.github.first_uninteresting_username.purple.core.t3.T3Project
import io.github.first_uninteresting_username.purple.core.t3.T3Shell
import io.github.first_uninteresting_username.purple.core.t3.T3Thread
import io.github.first_uninteresting_username.purple.core.t3.ThreadDefaults
import io.github.first_uninteresting_username.purple.core.t3.ThreadStatus
import io.github.first_uninteresting_username.purple.core.tools.SideEffect
import io.github.first_uninteresting_username.purple.core.tools.ToolResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test

class T3ToolsTest {
    private val model = JsonObject(mapOf("instanceId" to JsonPrimitive("claudeAgent"), "model" to JsonPrimitive("claude-opus-5-5")))
    private fun thread(id: String, project: String, title: String, status: ThreadStatus, updated: String, needsAnswer: Boolean = false, error: String? = null) =
        T3Thread(id, project, title, status, needsAnswer, error, model, "full-access", updated, false)

    private val shell = T3Shell(
        1,
        listOf(T3Project("p1", "purple", "/home/user/Agents/purple", null), T3Project("p2", "Website", "/home/user/site", null)),
        listOf(
            thread("t1", "p1", "Fix the login bug", ThreadStatus.Completed, "2026-12-10T10:00:00Z"),
            thread("t2", "p1", "Add earcons", ThreadStatus.Running, "2026-12-10T11:00:00Z"),
            thread("t3", "p2", "Fix the contact form", ThreadStatus.Waiting, "2026-12-10T09:00:00Z", needsAnswer = true),
            thread("t4", "p2", "Broken deploy", ThreadStatus.Failed, "2026-12-10T08:00:00Z", error = "npm ERR! missing script"),
        ),
    )

    private inner class Fake : T3Access {
        val log = mutableListOf<String>()
        val watched = mutableListOf<String>()
        var failure: T3Exception? = null
        override suspend fun shell(): T3Shell { failure?.let { throw it }; return shell }
        override suspend fun messages(threadId: String) = listOf(T3Message(true, "please fix", null), T3Message(false, "Fixed: the token was expired.", null))
        override suspend fun launchThread(projectId: String, title: String, text: String, defaults: ThreadDefaults) = "new".also { log += "launch:$projectId:$title:$text:${defaults.runtimeMode}" }
        override suspend fun sendMessage(threadId: String, text: String) { log += "send:$threadId:$text" }
        override fun watch(threadId: String) { watched += threadId }
    }

    private val fake = Fake()
    private val cards = mutableListOf<Pair<String, String>>()
    private val tools = T3Tools(fake) { title, text -> cards += title to text }
    private fun args(vararg kv: Pair<String, String>) = JsonObject(kv.associate { it.first to JsonPrimitive(it.second) })

    @Test fun `reads are silent and allowed locked, writes confirm and need unlock`() {
        assertThat(tools.listThreads.spec.sideEffect).isEqualTo(SideEffect.None)
        assertThat(tools.readThread.spec.lockScreenAllowed).isTrue()
        assertThat(tools.sendMessage.spec.sideEffect.needsConfirmation).isTrue()
        assertThat(tools.sendMessage.spec.lockScreenAllowed).isFalse()
        assertThat(tools.startThread.spec.sideEffect.needsConfirmation).isTrue()
        assertThat(tools.startThread.spec.lockScreenAllowed).isFalse()
        assertThat(tools.sendMessage.spec.confirmSummary!!(args("thread" to "login", "message" to "ship it")))
            .isEqualTo("Send “ship it” to the T3 thread “login”?")
    }

    @Test fun `list threads newest first with spoken status`() = runTest {
        val r = tools.listThreads.invoke(JsonObject(emptyMap())) as ToolResult.Ok
        val threads = r.value["threads"]!!.jsonArray.map { it.jsonObject["title"]!!.jsonPrimitive.content to it.jsonObject["status"]!!.jsonPrimitive.content }
        assertThat(threads).containsExactly(
            "Add earcons" to "working",
            "Fix the login bug" to "done",
            "Fix the contact form" to "waiting for your answer",
            "Broken deploy" to "failed: npm ERR! missing script",
        ).inOrder()
        assertThat(r.value["note"]).isNotNull()
    }

    @Test fun `list filtered by project name, case-insensitively`() = runTest {
        val r = tools.listThreads.invoke(args("project" to "website")) as ToolResult.Ok
        assertThat(r.value["threads"]!!.jsonArray).hasSize(2)
        val e = tools.listThreads.invoke(args("project" to "nope")) as ToolResult.Error
        assertThat(e.message).contains("“purple”")
    }

    @Test fun `read thread gives the latest reply, shows a card and watches it`() = runTest {
        val r = tools.readThread.invoke(args("thread" to "login bug")) as ToolResult.Ok
        assertThat(r.value["latest_reply"]!!.jsonPrimitive.content).isEqualTo("Fixed: the token was expired.")
        assertThat(cards).containsExactly("Fix the login bug" to "Fixed: the token was expired.")
        assertThat(fake.watched).containsExactly("t1")
    }

    @Test fun `ambiguous thread name lists candidates`() = runTest {
        val e = tools.readThread.invoke(args("thread" to "fix")) as ToolResult.Error
        assertThat(e.message).contains("No single T3 thread matches")
        // "fix the" is a prefix of exactly one title.
        assertThat(T3Tools.resolveThread(shell, "Fix the contact")!!.id).isEqualTo("t3")
    }

    @Test fun `send message resolves the thread and watches it`() = runTest {
        val r = tools.sendMessage.invoke(args("thread" to "earcons", "message" to "also add haptics")) as ToolResult.Ok
        assertThat(fake.log).containsExactly("send:t2:also add haptics")
        assertThat(fake.watched).containsExactly("t2")
        assertThat(r.value["note"]!!.jsonPrimitive.content).contains("busy")
    }

    @Test fun `start thread copies the newest thread's model and mode and titles it`() = runTest {
        tools.startThread.invoke(args("project" to "Purple", "message" to "Write the release notes"))
        assertThat(fake.log).containsExactly("launch:p1:Write the release notes:Write the release notes:full-access")
        assertThat(fake.watched).containsExactly("new")
    }

    @Test fun `project matches its folder name too`() {
        assertThat(T3Tools.resolveProject(shell, "site")!!.id).isEqualTo("p2")
    }

    @Test fun `server problems become spoken errors`() = runTest {
        fake.failure = T3Exception(T3Failure.Unauthorized, "401")
        assertThat((tools.listThreads.invoke(JsonObject(emptyMap())) as ToolResult.Error).message).contains("pair again")
        fake.failure = T3Exception(T3Failure.Network, "down")
        assertThat((tools.readThread.invoke(args("thread" to "x")) as ToolResult.Error).message).contains("Can't reach")
    }
}
