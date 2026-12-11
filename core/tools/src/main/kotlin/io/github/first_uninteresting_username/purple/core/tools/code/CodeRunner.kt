package io.github.first_uninteresting_username.purple.core.tools.code

import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject

enum class JsConsoleLevel { Log, Debug, Info, Warning, Error }

/** One JavaScript sandbox (on Android: androidx.javascriptengine, out of process, no network/files). */
interface JsEngine {
    suspend fun newIsolate(maxHeapBytes: Long): JsIsolate
    fun close()
}

interface JsIsolate {
    fun onConsole(callback: (JsConsoleLevel, String) -> Unit)
    /** The script's String result; throws [JsFailure]. */
    suspend fun evaluate(code: String): String
    /** Also stops a running evaluation. */
    fun close()
}

sealed class JsFailure(message: String) : Exception(message) {
    /** Syntax error or uncaught exception the wrapper couldn't catch. */
    class Evaluation(message: String) : JsFailure(message)
    /** Heap cap exceeded: the whole sandbox is gone. */
    class MemoryLimit(message: String) : JsFailure(message)
    class SandboxDead(message: String) : JsFailure(message)
    class ResultTooLarge(message: String) : JsFailure(message)
}

sealed interface CodeResult {
    data class Value(val value: String, val type: String, val console: List<String>) : CodeResult
    data class Failed(val message: String, val console: List<String>) : CodeResult
}

/**
 * Runs model-written JavaScript (PLAN.md "Code execution"): one engine per session, reused across
 * calls ([engine] connects it; null = not available on this phone), a fresh isolate per call with
 * a heap cap, a timeout that closes the isolate, and output cut to [maxOutputChars]. The code runs
 * inside a wrapper that awaits a returned Promise and reports the value or the error as JSON
 * (the engine itself only returns Strings).
 */
class CodeRunner(
    private val engine: suspend () -> JsEngine?,
    private val timeout: Duration = 5.seconds,
    private val maxHeapBytes: Long = 64L shl 20,
    private val maxOutputChars: Int = 4_000,
    /** Console messages arrive over IPC; wait this long after the result for stragglers. */
    private val consoleGrace: Duration = 50.milliseconds,
) {
    private val mutex = Mutex()
    private var current: JsEngine? = null
    private val json = Json { ignoreUnknownKeys = true }

    val timeoutLabel: String get() = "${timeout.inWholeSeconds} s"

    suspend fun run(code: String): CodeResult = mutex.withLock {
        val e = current ?: engine()?.also { current = it } ?: return CodeResult.Failed(UNAVAILABLE, emptyList())
        val console = mutableListOf<String>()
        val isolate = try {
            e.newIsolate(maxHeapBytes)
        } catch (x: CancellationException) {
            throw x
        } catch (x: Exception) {
            drop()
            return CodeResult.Failed("The JavaScript sandbox failed to start (${x.message}); try again.", emptyList())
        }
        isolate.onConsole { level, message -> synchronized(console) { console += line(level, message) } }
        try {
            val raw = withTimeout(timeout) { isolate.evaluate(wrap(code)) }
            if (consoleGrace.isPositive()) delay(consoleGrace)
            parse(raw, snapshot(console))
        } catch (x: TimeoutCancellationException) {
            CodeResult.Failed("The code took longer than $timeoutLabel and was stopped.", snapshot(console))
        } catch (x: JsFailure) {
            when (x) {
                is JsFailure.MemoryLimit -> { drop(); CodeResult.Failed("The code ran out of memory (${maxHeapBytes shr 20} MB limit).", snapshot(console)) }
                is JsFailure.SandboxDead -> { drop(); CodeResult.Failed("The JavaScript sandbox stopped; try again.", snapshot(console)) }
                is JsFailure.ResultTooLarge -> CodeResult.Failed("The result is too large; return a shorter value.", snapshot(console))
                is JsFailure.Evaluation -> CodeResult.Failed(x.message ?: "The code failed.", snapshot(console))
            }
        } finally {
            runCatching { isolate.close() }
        }
    }

    /** Session over: close the sandbox (the next call connects a new one). */
    fun close() {
        current?.let { runCatching { it.close() } }
        current = null
    }

    private fun drop() {
        current?.let { runCatching { it.close() } }
        current = null
    }

    private fun parse(raw: String, console: List<String>): CodeResult {
        val o = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
            ?: return CodeResult.Failed("The sandbox returned no result.", console)
        return if ((o["ok"] as? JsonPrimitive)?.booleanOrNull == true) {
            CodeResult.Value(cut(o.s("value") ?: "undefined"), o.s("type") ?: "undefined", console)
        } else {
            CodeResult.Failed(cut(o.s("error") ?: "The code failed."), console)
        }
    }

    private fun snapshot(console: MutableList<String>): List<String> {
        val lines = synchronized(console) { console.toList() }
        val out = mutableListOf<String>()
        var used = 0
        for ((i, l) in lines.withIndex()) {
            val budget = maxOutputChars - used
            if (budget <= 0 || l.length > budget) {
                out += "… (truncated, ${lines.size - i} more lines)"
                break
            }
            out += l
            used += l.length + 1
        }
        return out
    }

    private fun cut(s: String) = if (s.length <= maxOutputChars) s else s.take(maxOutputChars) + "… (truncated, ${s.length - maxOutputChars} more characters)"

    private fun line(level: JsConsoleLevel, message: String) = when (level) {
        JsConsoleLevel.Log, JsConsoleLevel.Info, JsConsoleLevel.Debug -> message
        JsConsoleLevel.Warning -> "warning: $message"
        JsConsoleLevel.Error -> "error: $message"
    }

    private fun JsonObject.s(key: String) = (this[key] as? JsonPrimitive)?.content

    companion object {
        const val UNAVAILABLE = "Code execution isn't available on this phone."

        /**
         * Evaluates [code] as a script (indirect eval: the value of its last expression), awaits a
         * Promise, and returns `{"ok":true,"type","value"}` or `{"ok":false,"error"}` as a String.
         */
        fun wrap(code: String): String {
            val literal = Json.encodeToString(JsonPrimitive.serializer(), JsonPrimitive(code))
            return """
(async () => {
  try {
    let v = (0, eval)($literal);
    if (v !== null && typeof v === "object" && typeof v.then === "function") v = await v;
    let s;
    if (v === undefined) s = "undefined";
    else if (typeof v === "string") s = v;
    else if (typeof v === "function" || typeof v === "symbol") s = String(v);
    else {
      try { s = JSON.stringify(v, (k, x) => typeof x === "bigint" ? x.toString() : x); } catch (e) { s = undefined; }
      if (s === undefined) s = String(v);
    }
    return JSON.stringify({ ok: true, type: typeof v, value: s });
  } catch (e) {
    const msg = (e && e.name) ? e.name + ": " + e.message : String(e);
    return JSON.stringify({ ok: false, error: msg });
  }
})()
""".trim()
        }
    }
}
