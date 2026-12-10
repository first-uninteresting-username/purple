package io.github.first_uninteresting_username.purple.core.tools.code

import io.github.first_uninteresting_username.purple.core.tools.ResultScheduling
import io.github.first_uninteresting_username.purple.core.tools.SideEffect
import io.github.first_uninteresting_username.purple.core.tools.Tool
import io.github.first_uninteresting_username.purple.core.tools.ToolBehavior
import io.github.first_uninteresting_username.purple.core.tools.ToolResult
import io.github.first_uninteresting_username.purple.core.tools.ToolSchema
import io.github.first_uninteresting_username.purple.core.tools.ToolSpec
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * `run_code` (PLAN.md "Code execution"): Live has no built-in code execution, so the model gets a
 * JavaScript sandbox for exact answers. No network, no files, nothing to confirm; works locked.
 */
class CodeTools(private val runner: CodeRunner) {
    val runCode: Tool = object : Tool {
        override val spec = ToolSpec(
            name = "run_code",
            description = "Run JavaScript and get the value of its last expression (a returned Promise is awaited) plus console output. " +
                "Use it instead of mental math for arithmetic, unit and currency conversion (get current rates with search first, " +
                "then compute here), date and time calculations, and text processing (counting, sorting, reformatting). " +
                "No network or files; about ${runner.timeoutLabel} and 64 MB per run. Say the result in words.",
            parameters = ToolSchema.obj(mapOf("code" to ToolSchema.string("JavaScript source. The last expression is the result.")), required = listOf("code")),
            behavior = ToolBehavior.Blocking,
            sideEffect = SideEffect.None,
            lockScreenAllowed = true,
            scheduling = ResultScheduling.WhenIdle,
        )

        override suspend fun invoke(args: JsonObject): ToolResult {
            val code = (args["code"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
                ?: return ToolResult.Error("Missing required argument 'code'.")
            return when (val r = runner.run(code)) {
                is CodeResult.Value -> ToolResult.Ok(buildJsonObject {
                    put("value", r.value)
                    put("type", r.type)
                    if (r.console.isNotEmpty()) put("console", JsonArray(r.console.map(::JsonPrimitive)))
                })
                is CodeResult.Failed -> ToolResult.Error(
                    if (r.console.isEmpty()) r.message else r.message + "\nConsole output:\n" + r.console.joinToString("\n"),
                )
            }
        }
    }

    val all: List<Tool> = listOf(runCode)
}
