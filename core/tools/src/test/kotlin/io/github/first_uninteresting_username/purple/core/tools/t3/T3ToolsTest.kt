package io.github.first_uninteresting_username.purple.core.tools.t3

import com.google.common.truth.Truth.assertThat
import io.github.first_uninteresting_username.purple.core.t3.T3Exception
import io.github.first_uninteresting_username.purple.core.t3.T3Failure
import io.github.first_uninteresting_username.purple.core.t3.T3Project
import io.github.first_uninteresting_username.purple.core.t3.T3Shell
import io.github.first_uninteresting_username.purple.core.t3.T3Thread
import io.github.first_uninteresting_username.purple.core.t3.ThreadDefaults
import io.github.first_uninteresting_username.purple.core.t3.ThreadStatus
import io.github.first_uninteresting_username.purple.core.tools.SideEffect
import io.github.first_uninteresting_username.purple.core.tools.ToolResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test

class T3ToolsTest {
    private val model = JsonObject(mapOf("instanceId" to JsonPrimitive("claudeAgent"), "model" to JsonPrimitive("claude-opus-5-5")))
    private fun thread(id: String, project: String, title: String, status: ThreadStatus, updated: String, needsAnswer: Boolean = false, error: String? = null) =
        T3Thread(id, project, title, status, needsAnswer, error, model, "full-access", updated, false, pendingRequestId = if (needsAnswer) "r1" else null)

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
        var transcriptJson = """{"items":[{"item":{"type":"user_message","text":"please fix"}},{"item":{"type":"assistant_message","text":"Fixed: the token was expired."}}]}"""
        var configJson = """{"providers":[]}"""
        override suspend fun transcript(threadId: String) = Json.parseToJsonElement(transcriptJson).jsonObject
        override suspend fun launchThread(projectId: String, title: String, text: String, defaults: ThreadDefaults) = "new".also {
            log += "launch:$projectId:$title:$text:${defaults.runtimeMode}"
            launched = defaults
        }
        var launched: ThreadDefaults? = null
        override suspend fun sendMessage(threadId: String, text: String) { log += "send:$threadId:$text" }
        override suspend fun dispatch(command: JsonObject) { log += "dispatch:$command" }
        override suspend fun serverConfig() = Json.parseToJsonElement(configJson).jsonObject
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

    private val approval = """{"items":[{"item":{"type":"approval_request","requestId":"r1","requestKind":"command","prompt":"npm publish"}}]}"""
    private val questions = """{"items":[{"item":{"type":"user_input_request","requestId":"r1","questions":[
        {"id":"q1","header":"Env","question":"Which environment?","options":[{"label":"Staging","description":"s","value":"stg"},{"label":"Prod","description":"p"}]},
        {"id":"q2","header":"Checks","question":"Which checks?","multiSelect":true,"options":[{"label":"Lint","description":"l"},{"label":"Tests","description":"t"}]}]}}]}"""
    private val config = """{"providers":[{"instanceId":"claudeAgent","displayName":"Claude","enabled":true,"installed":true,"models":[
        {"slug":"claude-opus-5-5","name":"Claude Opus 5.5","isCustom":false,"isDefault":true,
         "capabilities":{"optionDescriptors":[{"id":"effort","label":"Effort","type":"select","role":"reasoning","options":[{"id":"low","label":"Low"},{"id":"high","label":"High"}]}]}},
        {"slug":"claude-sonnet-5-5","name":"Claude Sonnet 5.5","isCustom":false,"capabilities":null}]}]}"""
    private fun argsJ(json: String) = Json.parseToJsonElement(json).jsonObject

    @Test fun `every thread-changing tool confirms and delete is a delete`() {
        listOf(tools.answer, tools.stopThread, tools.archiveThread, tools.deleteThread, tools.configureThread).forEach {
            assertThat(it.spec.sideEffect.needsConfirmation).isTrue()
            assertThat(it.spec.lockScreenAllowed).isFalse()
        }
        assertThat(tools.deleteThread.spec.sideEffect).isEqualTo(SideEffect.Deletes)
        assertThat(tools.listModels.spec.sideEffect).isEqualTo(SideEffect.None)
        assertThat(tools.answer.spec.confirmSummary!!(argsJ("""{"thread":"contact form","decision":"accept"}""")))
            .isEqualTo("Answer the T3 thread “contact form”: approve?")
    }

    @Test fun `reading a waiting thread tells what it asks`() = runTest {
        fake.transcriptJson = approval
        val r = tools.readThread.invoke(args("thread" to "t3")) as ToolResult.Ok
        assertThat(r.value["waiting_for"]!!.jsonPrimitive.content).contains("npm publish")
        assertThat(cards.single().second).contains("npm publish")
    }

    @Test fun `answer an approval with a decision and feedback`() = runTest {
        fake.transcriptJson = approval
        tools.answer.invoke(argsJ("""{"thread":"contact form","decision":"decline","feedback":"dry run first"}""")) as ToolResult.Ok
        assertThat(fake.log.single()).contains(""""type":"runtime-request.respond"""")
        assertThat(fake.log.single()).contains(""""threadId":"t3","requestId":"r1","decision":"decline","feedback":"dry run first"""")
    }

    @Test fun `answer questions in order, options by label, multi-select as a list`() = runTest {
        fake.transcriptJson = questions
        val e = tools.answer.invoke(argsJ("""{"thread":"contact form","answers":["staging"]}""")) as ToolResult.Error
        assertThat(e.message).contains("2 question")
        tools.answer.invoke(argsJ("""{"thread":"contact form","answers":["staging","Lint | tests"]}""")) as ToolResult.Ok
        assertThat(fake.log.single()).contains(""""answers":{"q1":"stg","q2":["Lint","Tests"]}""")
    }

    @Test fun `answer refuses a thread that isn't waiting`() = runTest {
        val e = tools.answer.invoke(argsJ("""{"thread":"login bug","decision":"accept"}""")) as ToolResult.Error
        assertThat(e.message).contains("isn't waiting")
        assertThat(fake.log).isEmpty()
    }

    @Test fun `stop, archive and delete dispatch their commands`() = runTest {
        tools.stopThread.invoke(args("thread" to "earcons"))
        tools.archiveThread.invoke(args("thread" to "t1"))
        tools.deleteThread.invoke(args("thread" to "broken deploy"))
        assertThat(fake.log.map { Json.parseToJsonElement(it.removePrefix("dispatch:")).jsonObject.let { o -> o["type"]!!.jsonPrimitive.content + ":" + o["threadId"]!!.jsonPrimitive.content } })
            .containsExactly("thread.stop:t2", "thread.archive:t1", "thread.delete:t4").inOrder()
    }

    @Test fun `start thread with a chosen model, effort, mode, plan and worktree`() = runTest {
        fake.configJson = config
        tools.startThread.invoke(argsJ("""{"project":"purple","message":"Refactor audio","model":"opus 5.5","effort":"high",
            "runtime_mode":"auto","plan_first":true,"worktree":true,"base_branch":"main","branch":"refactor/audio"}""")) as ToolResult.Ok
        val d = fake.launched!!
        assertThat(d.modelSelection.toString()).isEqualTo("""{"instanceId":"claudeAgent","model":"claude-opus-5-5","options":[{"id":"effort","value":"high"}]}""")
        assertThat(d.runtimeMode).isEqualTo("auto")
        assertThat(d.interactionMode).isEqualTo("plan")
        assertThat(d.workspace.toString()).isEqualTo("""{"type":"worktree","baseRef":"main","branch":"refactor/audio"}""")
    }

    @Test fun `unknown model lists the real ones`() = runTest {
        fake.configJson = config
        val e = tools.startThread.invoke(argsJ("""{"project":"purple","message":"x","model":"gpt"}""")) as ToolResult.Error
        assertThat(e.message).contains("Claude Opus 5.5")
        assertThat(fake.log).isEmpty()
    }

    @Test fun `configure effort alone keeps the thread's model`() = runTest {
        fake.configJson = config
        tools.configureThread.invoke(argsJ("""{"thread":"earcons","effort":"low","runtime_mode":"full-access"}""")) as ToolResult.Ok
        assertThat(fake.log).hasSize(2)
        assertThat(fake.log[0]).contains(""""type":"thread.model-selection.set"""")
        assertThat(fake.log[0]).contains(""""model":"claude-opus-5-5","options":[{"id":"effort","value":"low"}]""")
        assertThat(fake.log[1]).contains(""""runtimeMode":"full-access"""")
    }

    @Test fun `list models with effort levels`() = runTest {
        fake.configJson = config
        val r = tools.listModels.invoke(JsonObject(emptyMap())) as ToolResult.Ok
        val first = r.value["models"]!!.jsonArray[0].jsonObject
        assertThat(first["name"]!!.jsonPrimitive.content).isEqualTo("Claude Opus 5.5")
        assertThat(first["effort_levels"]!!.jsonPrimitive.content).isEqualTo("Low, High")
    }
}
