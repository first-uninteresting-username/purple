package io.github.first_uninteresting_username.purple.session

import android.content.Context
import androidx.javascriptengine.EvaluationFailedException
import androidx.javascriptengine.EvaluationResultSizeLimitExceededException
import androidx.javascriptengine.IsolateStartupParameters
import androidx.javascriptengine.IsolateTerminatedException
import androidx.javascriptengine.JavaScriptConsoleCallback
import androidx.javascriptengine.JavaScriptIsolate
import androidx.javascriptengine.JavaScriptSandbox
import androidx.javascriptengine.MemoryLimitExceededException
import androidx.javascriptengine.SandboxDeadException
import com.google.common.util.concurrent.ListenableFuture
import io.github.first_uninteresting_username.purple.core.tools.code.JsConsoleLevel
import io.github.first_uninteresting_username.purple.core.tools.code.JsEngine
import io.github.first_uninteresting_username.purple.core.tools.code.JsFailure
import io.github.first_uninteresting_username.purple.core.tools.code.JsIsolate
import java.util.concurrent.ExecutionException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * [JsEngine] on androidx.javascriptengine (PLAN.md "Code execution"): WebView's V8 in a separate
 * sandboxed process, no network or file access. Only one connected sandbox may exist per app, so
 * [io.github.first_uninteresting_username.purple.core.tools.code.CodeRunner] closes one before
 * connecting the next.
 */
class AndroidJsEngine private constructor(private val sandbox: JavaScriptSandbox) : JsEngine {
    override suspend fun newIsolate(maxHeapBytes: Long): JsIsolate {
        val params = IsolateStartupParameters().apply { setMaxHeapSizeBytes(maxHeapBytes) }
        return Isolate(sandbox.createIsolate(params))
    }

    override fun close() = sandbox.close()

    private class Isolate(private val isolate: JavaScriptIsolate) : JsIsolate {
        override fun onConsole(callback: (JsConsoleLevel, String) -> Unit) {
            isolate.setConsoleCallback(Runnable::run) { m: JavaScriptConsoleCallback.ConsoleMessage ->
                callback(level(m.level), m.message)
            }
        }

        override suspend fun evaluate(code: String): String = try {
            isolate.evaluateJavaScriptAsync(code).await()
        } catch (e: MemoryLimitExceededException) {
            throw JsFailure.MemoryLimit(e.message ?: "memory limit")
        } catch (e: SandboxDeadException) {
            throw JsFailure.SandboxDead(e.message ?: "sandbox dead")
        } catch (e: IsolateTerminatedException) {
            throw JsFailure.SandboxDead(e.message ?: "isolate terminated")
        } catch (e: EvaluationResultSizeLimitExceededException) {
            throw JsFailure.ResultTooLarge(e.message ?: "result too large")
        } catch (e: EvaluationFailedException) {
            throw JsFailure.Evaluation(e.message ?: "evaluation failed")
        } catch (e: androidx.javascriptengine.JavaScriptException) {
            throw JsFailure.Evaluation(e.message ?: "JavaScript error")
        }

        /** Closing stops a running evaluation (JS_FEATURE_ISOLATE_TERMINATION is required). */
        override fun close() = isolate.close()

        private fun level(l: Int) = when (l) {
            JavaScriptConsoleCallback.ConsoleMessage.LEVEL_ERROR -> JsConsoleLevel.Error
            JavaScriptConsoleCallback.ConsoleMessage.LEVEL_WARNING -> JsConsoleLevel.Warning
            JavaScriptConsoleCallback.ConsoleMessage.LEVEL_INFO -> JsConsoleLevel.Info
            JavaScriptConsoleCallback.ConsoleMessage.LEVEL_DEBUG -> JsConsoleLevel.Debug
            else -> JsConsoleLevel.Log
        }
    }

    companion object {
        /** Everything run_code relies on; without any of them the tool isn't declared. */
        val REQUIRED_FEATURES = listOf(
            JavaScriptSandbox.JS_FEATURE_PROMISE_RETURN,
            JavaScriptSandbox.JS_FEATURE_ISOLATE_MAX_HEAP_SIZE,
            JavaScriptSandbox.JS_FEATURE_CONSOLE_MESSAGING,
            JavaScriptSandbox.JS_FEATURE_ISOLATE_TERMINATION,
        )

        /** A connected sandbox with every required feature, or null (unsupported WebView, …). */
        suspend fun connect(context: Context): AndroidJsEngine? {
            if (!JavaScriptSandbox.isSupported()) return null
            val sandbox = runCatching { JavaScriptSandbox.createConnectedInstanceAsync(context.applicationContext).await() }.getOrNull() ?: return null
            if (REQUIRED_FEATURES.any { !sandbox.isFeatureSupported(it) }) {
                sandbox.close()
                return null
            }
            return AndroidJsEngine(sandbox)
        }

        /** Whether run_code can work here: connects once, checks the features, closes. */
        suspend fun probe(context: Context): Boolean = connect(context)?.let { it.close(); true } ?: false
    }
}

/** Await a ListenableFuture; cancelling the coroutine cancels the future. */
private suspend fun <T> ListenableFuture<T>.await(): T = suspendCancellableCoroutine { cont ->
    addListener({
        try {
            cont.resume(get())
        } catch (e: ExecutionException) {
            cont.resumeWithException(e.cause ?: e)
        } catch (e: Exception) {
            if (!cont.isCancelled) cont.resumeWithException(e)
        }
    }, Runnable::run)
    cont.invokeOnCancellation { cancel(true) }
}
