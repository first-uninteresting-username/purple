package io.github.first_uninteresting_username.purple.core.t3

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Test

class T3DetailsTest {
    private fun json(s: String) = Json.parseToJsonElement(s).jsonObject

    private val transcript = json("""
        {"items":[
          {"item":{"type":"user_message","text":"fix it"}},
          {"item":{"type":"approval_request","requestId":"r1","requestKind":"command","prompt":"rm -rf build","status":"completed"}},
          {"item":{"type":"file_change","fileName":"a.kt","additions":3,"deletions":1}},
          {"item":{"type":"file_change","fileName":"a.kt","additions":2,"deletions":0}},
          {"item":{"type":"user_input_request","requestId":"r2","questions":[
            {"id":"q1","header":"Scope","question":"Which module?","options":[{"label":"App","description":"the app"},{"label":"Core","description":"core","value":"core"}]},
            {"id":"q2","header":"Tests","question":"Which suites?","multiSelect":true,"options":[{"label":"Unit","description":"u"},{"label":"UI","description":"ui"}]}
          ]}}
        ]}
    """)

    @Test fun `finds the pending question by id with its options`() {
        val r = T3Details.pendingRequest(transcript, "r2") as PendingRequest.Questions
        assertThat(r.questions.map { it.question }).containsExactly("Which module?", "Which suites?").inOrder()
        assertThat(r.questions[0].options).containsExactly("App" to "App", "Core" to "core").inOrder()
        assertThat(r.questions[1].multiSelect).isTrue()
    }

    @Test fun `finds an approval and falls back to file changes when no checkpoint`() {
        val a = T3Details.pendingRequest(transcript, "r1") as PendingRequest.Approval
        assertThat(a.prompt).isEqualTo("rm -rf build")
        assertThat(a.kind).isEqualTo("command")
        assertThat(T3Details.changedFiles(transcript)).containsExactly(ChangedFile("a.kt", 5, 1))
    }

    @Test fun `checkpoint files win, biggest first`() {
        val t = json("""{"items":[{"item":{"type":"checkpoint","files":[
            {"path":"small.kt","kind":"modified","additions":1,"deletions":0},
            {"path":"big.kt","kind":"added","additions":40,"deletions":2}]}}]}""")
        assertThat(T3Details.changedFiles(t).map { it.path }).containsExactly("big.kt", "small.kt").inOrder()
    }

    private val config = json("""
        {"providers":[
          {"instanceId":"claudeAgent","driver":"claudeAgent","displayName":"Claude","enabled":true,"installed":true,"models":[
            {"slug":"claude-opus-5-5","name":"Claude Opus 5.5","isCustom":false,"isDefault":true,"aliases":["opus"],
             "capabilities":{"optionDescriptors":[{"id":"effort","label":"Effort","type":"select","role":"reasoning",
               "options":[{"id":"low","label":"Low"},{"id":"high","label":"High"},{"id":"xhigh","label":"Extra high"}]}]}},
            {"slug":"claude-sonnet-5-5","name":"Claude Sonnet 5.5","isCustom":false,"capabilities":null},
            {"slug":"old","name":"Old","isCustom":false,"isLegacy":true,"capabilities":null}]},
          {"instanceId":"codex","driver":"codex","enabled":false,"installed":true,"models":[{"slug":"gpt-x","name":"GPT X","isCustom":false,"capabilities":null}]}
        ]}
    """)

    @Test fun `models of enabled providers, matched by spoken name, with effort`() {
        val models = T3Details.models(config)
        assertThat(models.map { it.slug }).containsExactly("claude-opus-5-5", "claude-sonnet-5-5")
        val opus = T3Details.findModel(models, "opus")!!
        assertThat(opus.slug).isEqualTo("claude-opus-5-5")
        assertThat(T3Details.findModel(models, "sonnet 5.5")!!.slug).isEqualTo("claude-sonnet-5-5")
        assertThat(T3Details.findModel(models, "gpt")).isNull()
        assertThat(T3Details.findEffort(opus, "extra high")).isEqualTo("xhigh")
        assertThat(T3Details.modelSelection(opus, "high").toString())
            .isEqualTo("""{"instanceId":"claudeAgent","model":"claude-opus-5-5","options":[{"id":"effort","value":"high"}]}""")
    }

    @Test fun `withOption replaces in legacy object options too`() {
        val sel = json("""{"instanceId":"c","model":"m","options":{"effort":"low","fast":true}}""")
        assertThat(T3Details.withOption(sel, "effort", "high").toString())
            .isEqualTo("""{"instanceId":"c","model":"m","options":[{"id":"fast","value":true},{"id":"effort","value":"high"}]}""")
    }

    @Test fun `commands carry ids and the right shapes`() {
        val id = { "c1" }
        assertThat(T3Commands.stop("t1", id).toString()).isEqualTo("""{"type":"thread.stop","commandId":"c1","threadId":"t1","reason":"Stopped from Purple"}""")
        assertThat(T3Commands.approve("t1", "r1", "decline", "use gradle instead", id).toString())
            .isEqualTo("""{"type":"runtime-request.respond","commandId":"c1","threadId":"t1","requestId":"r1","decision":"decline","feedback":"use gradle instead"}""")
        assertThat(T3Commands.answer("t1", "r2", mapOf("q1" to listOf("core"), "q2" to listOf("Unit", "UI")), setOf("q2"), id).toString())
            .isEqualTo("""{"type":"runtime-request.respond","commandId":"c1","threadId":"t1","requestId":"r2","answers":{"q1":"core","q2":["Unit","UI"]}}""")
        assertThat(T3Commands.worktree("main", "fix/x", true).toString()).isEqualTo("""{"type":"worktree","baseRef":"main","branch":"fix/x","startFromOrigin":true}""")
    }

    @Test fun `shell thread carries run, request, branch and pull requests`() {
        val t = T3Json.thread(json("""{"id":"t1","projectId":"p","title":"x","status":"waiting","activeRunId":"run1",
            "pendingRuntimeRequest":{"id":"r9","kind":"user_input"},"branch":"fix/x","worktreePath":"/w",
            "pullRequests":[{"url":"https://github.com/o/r/pull/7"}],"linkedPullRequest":{"url":"https://github.com/o/r/pull/7"}}"""))
        assertThat(t.activeRunId).isEqualTo("run1")
        assertThat(t.pendingRequestId).isEqualTo("r9")
        assertThat(t.needsAnswer).isTrue()
        assertThat(t.branch).isEqualTo("fix/x")
        assertThat(t.pullRequests).containsExactly("https://github.com/o/r/pull/7")
    }

}
