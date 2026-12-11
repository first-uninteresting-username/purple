package io.github.first_uninteresting_username.purple.core.tools.code

import com.google.common.truth.Truth.assertThat
import io.github.first_uninteresting_username.purple.core.tools.ToolResult
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Test

class CodeToolsTest {
    /** One scripted evaluation: console lines it logs, then what it returns or throws (null = hangs). */
    private class Script(val console: List<Pair<JsConsoleLevel, String>> = emptyList(), val result: (() -> String)?)

    private inner class FakeIsolate(val heap: Long) : JsIsolate {
        var closed = false
        var evaluated: String? = null
        private var console: (JsConsoleLevel, String) -> Unit = { _, _ -> }
        override fun onConsole(callback: (JsConsoleLevel, String) -> Unit) { console = callback }
        override suspend fun evaluate(code: String): String {
            evaluated = code
            val s = scripts.removeFirst()
            s.console.forEach { (l, m) -> console(l, m) }
            val r = s.result ?: awaitCancellation()
            return r()
        }
        override fun close() { closed = true }
    }

    private inner class FakeEngine : JsEngine {
        var closed = false
        val isolates = mutableListOf<FakeIsolate>()
        override suspend fun newIsolate(maxHeapBytes: Long) = FakeIsolate(maxHeapBytes).also { isolates += it }
        override fun close() { closed = true }
    }

    private val scripts = ArrayDeque<Script>()
    private val engines = mutableListOf<FakeEngine>()
    private var available = true
    private val runner = CodeRunner(
        engine = { if (available) FakeEngine().also { engines += it } else null },
        timeout = 5.seconds, maxHeapBytes = 64L shl 20, maxOutputChars = 200, consoleGrace = kotlin.time.Duration.ZERO,
    )
    private val tools = CodeTools(runner)

    private fun ok(value: String, type: String = "number") = buildJsonObject { put("ok", true); put("type", type); put("value", value) }.toString()
    private fun err(message: String) = buildJsonObject { put("ok", false); put("error", message) }.toString()
    private fun code(c: String) = JsonObject(mapOf("code" to JsonPrimitive(c)))

    @Test fun `allowed on the lock screen, never asks, steers away from mental math`() {
        val spec = tools.runCode.spec
        assertThat(spec.name).isEqualTo("run_code")
        assertThat(spec.lockScreenAllowed).isTrue()
        assertThat(spec.sideEffect.needsConfirmation).isFalse()
        assertThat(spec.description).contains("arithmetic")
        assertThat(spec.description).contains("currency")
        assertThat(spec.description).contains("date")
    }

    @Test fun `returns the value and console output, the code is wrapped, not run raw`() = runTest {
        scripts += Script(listOf(JsConsoleLevel.Log to "rate 4.31", JsConsoleLevel.Error to "careful"), { ok("431") })
        val r = tools.runCode.invoke(code("console.log('rate', 4.31); 100 * 4.31")) as ToolResult.Ok
        assertThat(r.value["value"]!!.jsonPrimitive.content).isEqualTo("431")
        assertThat(r.value["type"]!!.jsonPrimitive.content).isEqualTo("number")
        assertThat(r.value["console"]!!.jsonArray.map { it.jsonPrimitive.content }).containsExactly("rate 4.31", "error: careful").inOrder()
        val sent = engines.single().isolates.single().evaluated!!
        // The model's code travels as a JSON string literal inside the wrapper.
        assertThat(sent).contains(Json.encodeToString(JsonPrimitive.serializer(), JsonPrimitive("console.log('rate', 4.31); 100 * 4.31")))
        assertThat(sent).contains("JSON.stringify")
    }

    @Test fun `fresh isolate per call with the heap cap, one engine reused`() = runTest {
        scripts += Script(result = { ok("1") })
        scripts += Script(result = { ok("2") })
        tools.runCode.invoke(code("1"))
        tools.runCode.invoke(code("2"))
        val e = engines.single()
        assertThat(e.isolates).hasSize(2)
        assertThat(e.isolates.all { it.closed }).isTrue()
        assertThat(e.isolates.map { it.heap }.toSet()).containsExactly(64L shl 20)
    }

    @Test fun `a JavaScript error is reported with the console output`() = runTest {
        scripts += Script(listOf(JsConsoleLevel.Log to "before"), { err("TypeError: x is not a function") })
        val r = tools.runCode.invoke(code("x()")) as ToolResult.Error
        assertThat(r.message).contains("TypeError: x is not a function")
        assertThat(r.message).contains("before")
    }

    @Test fun `a script that runs too long is stopped and its isolate closed, the engine stays`() = runTest {
        scripts += Script(result = null)
        val r = tools.runCode.invoke(code("while(true){}")) as ToolResult.Error
        assertThat(r.message).contains("5 s")
        val e = engines.single()
        assertThat(e.isolates.single().closed).isTrue()
        assertThat(e.closed).isFalse()
        scripts += Script(result = { ok("3") })
        assertThat(tools.runCode.invoke(code("3"))).isInstanceOf(ToolResult.Ok::class.java)
        assertThat(engines).hasSize(1)
    }

    @Test fun `long values and console output are truncated`() = runTest {
        scripts += Script((1..50).map { JsConsoleLevel.Log to "line $it" }, { ok("x".repeat(1000), type = "string") })
        val r = tools.runCode.invoke(code("'x'.repeat(1000)")) as ToolResult.Ok
        val value = r.value["value"]!!.jsonPrimitive.content
        assertThat(value.length).isLessThan(260)
        assertThat(value).contains("truncated")
        val console = r.value["console"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertThat(console.joinToString("\n").length).isLessThan(300)
        assertThat(console.last()).contains("truncated")
    }

    @Test fun `running out of memory or a dead sandbox reconnects next time`() = runTest {
        scripts += Script(result = { throw JsFailure.MemoryLimit("heap") })
        assertThat((tools.runCode.invoke(code("new Array(1e9).fill(1)")) as ToolResult.Error).message).contains("memory")
        assertThat(engines.single().closed).isTrue()
        scripts += Script(result = { throw JsFailure.SandboxDead("gone") })
        assertThat((tools.runCode.invoke(code("1")) as ToolResult.Error).message).contains("try again")
        assertThat(engines).hasSize(2)
        assertThat(engines[1].closed).isTrue()
        scripts += Script(result = { ok("4") })
        assertThat(tools.runCode.invoke(code("4"))).isInstanceOf(ToolResult.Ok::class.java)
        assertThat(engines).hasSize(3)
    }

    @Test fun `evaluation failures and oversized results map to clear errors`() = runTest {
        scripts += Script(result = { throw JsFailure.Evaluation("SyntaxError: Unexpected token") })
        assertThat((tools.runCode.invoke(code("1 +")) as ToolResult.Error).message).contains("SyntaxError")
        scripts += Script(result = { throw JsFailure.ResultTooLarge("big") })
        assertThat((tools.runCode.invoke(code("big")) as ToolResult.Error).message).contains("too large")
        scripts += Script(result = { "not json" })
        assertThat(tools.runCode.invoke(code("x"))).isInstanceOf(ToolResult.Error::class.java)
    }

    @Test fun `blank code is refused and an unavailable engine says so`() = runTest {
        assertThat(tools.runCode.invoke(code("  "))).isInstanceOf(ToolResult.Error::class.java)
        available = false
        assertThat((tools.runCode.invoke(code("1")) as ToolResult.Error).message).contains("isn't available")
    }

    @Test fun `close ends the engine, the next call connects again`() = runTest {
        scripts += Script(result = { ok("1") })
        tools.runCode.invoke(code("1"))
        runner.close()
        assertThat(engines.single().closed).isTrue()
        scripts += Script(result = { ok("2") })
        tools.runCode.invoke(code("2"))
        assertThat(engines).hasSize(2)
    }
}
