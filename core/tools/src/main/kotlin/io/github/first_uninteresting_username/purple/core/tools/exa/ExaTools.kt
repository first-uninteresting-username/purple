package io.github.first_uninteresting_username.purple.core.tools.exa

import io.github.first_uninteresting_username.purple.core.tools.ResultScheduling
import io.github.first_uninteresting_username.purple.core.tools.SideEffect
import io.github.first_uninteresting_username.purple.core.tools.Tool
import io.github.first_uninteresting_username.purple.core.tools.ToolBehavior
import io.github.first_uninteresting_username.purple.core.tools.ToolPresentation
import io.github.first_uninteresting_username.purple.core.tools.ToolResult
import io.github.first_uninteresting_username.purple.core.tools.ToolSchema
import io.github.first_uninteresting_username.purple.core.tools.ToolSpec
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * The four Exa tools from PLAN.md "Search tools". All are reads (no confirmation), allowed on the
 * lock screen, NON_BLOCKING with results scheduled WHEN_IDLE. [onSources] feeds the source-card
 * carousel.
 */
class ExaTools(
    private val client: ExaClient,
    private val onSources: (List<ExaSource>) -> Unit = {},
    private val maxPageChars: Int = 6000,
) {
    private fun spec(name: String, description: String, params: JsonObject) = ToolSpec(
        name = name, description = description, parameters = params,
        behavior = ToolBehavior.NonBlocking, sideEffect = SideEffect.None, lockScreenAllowed = true,
        presentation = ToolPresentation.Search, scheduling = ResultScheduling.WhenIdle,
    )

    val quickSearch: Tool = tool(
        spec(
            "quick_search",
            "Fast web search (~0.2 s). Default for any question needing current or factual web info.",
            ToolSchema.obj(mapOf("query" to ToolSchema.string("What to search for, as a natural query.")), required = listOf("query")),
        ),
    ) { args ->
        val q = args.string("query") ?: return@tool missing("query")
        searchResult(client.search(ExaSearchRequest(q, type = ExaSearchType.Lite, numResults = 5)))
    }

    val search: Tool = tool(
        spec(
            "search",
            "Thorough web search (~1 s) with filters: category, date range, domains. Use when quick_search " +
                "isn't enough or filters are needed.",
            ToolSchema.obj(
                mapOf(
                    "query" to ToolSchema.string("What to search for."),
                    "category" to ToolSchema.string(
                        "Optional result type.",
                        enum = listOf("company", "research paper", "news", "pdf", "github", "personal site", "financial report", "people"),
                    ),
                    "since" to ToolSchema.string("Optional: only results published on/after this ISO date (YYYY-MM-DD)."),
                    "until" to ToolSchema.string("Optional: only results published on/before this ISO date."),
                    "domains" to ToolSchema.array("Optional: only these domains.", ToolSchema.string("domain, e.g. bbc.com")),
                    "exclude_domains" to ToolSchema.array("Optional: skip these domains.", ToolSchema.string("domain")),
                    "num_results" to ToolSchema.integer("How many results (1-10, default 5)."),
                ),
                required = listOf("query"),
            ),
        ),
    ) { args ->
        val q = args.string("query") ?: return@tool missing("query")
        searchResult(
            client.search(
                ExaSearchRequest(
                    q, type = ExaSearchType.Auto,
                    numResults = (args.string("num_results")?.toIntOrNull() ?: 5).coerceIn(1, 10),
                    category = args.string("category"),
                    includeDomains = args.strings("domains"),
                    excludeDomains = args.strings("exclude_domains"),
                    startPublishedDate = args.string("since"),
                    endPublishedDate = args.string("until"),
                ),
            ),
        )
    }

    val readUrl: Tool = tool(
        spec(
            "read_url",
            "Read the text of a web page: a search result, a link on screen, or a URL the user said.",
            ToolSchema.obj(mapOf("url" to ToolSchema.string("The page URL (https://…).")), required = listOf("url")),
        ),
    ) { args ->
        val raw = args.string("url") ?: return@tool missing("url")
        val url = normalizeUrl(raw) ?: return@tool ToolResult.Error("'$raw' is not a web URL.")
        val r = client.contents(listOf(url), maxPageChars)
        val page = r.pages.firstOrNull()
        if (page == null || r.failed.any { it.removeSuffix("/") == url.removeSuffix("/") }) return@tool ToolResult.Error("Couldn't read $url.")
        onSources(listOf(ExaSource(page.url, page.title)))
        ToolResult.Ok(buildJsonObject {
            put("url", page.url)
            page.title?.let { put("title", it) }
            put("text", page.text)
        })
    }

    val research: Tool = tool(
        spec(
            "research",
            "Multi-step web research that takes several seconds. Keep talking to the user meanwhile; the " +
                "answer arrives later. Use for questions that need comparing several sources.",
            ToolSchema.obj(mapOf("question" to ToolSchema.string("The research question.")), required = listOf("question")),
        ),
    ) { args ->
        val q = args.string("question") ?: return@tool missing("question")
        val r = client.agentRun(q, onSource = { onSources(listOf(it)) })
        if (r.citations.isNotEmpty()) onSources(r.citations)
        ToolResult.Ok(buildJsonObject {
            put("answer", r.text)
            putJsonArray("sources") {
                r.citations.forEach { c -> add(buildJsonObject { put("url", c.url); c.title?.let { put("title", it) } }) }
            }
        })
    }

    val all: List<Tool> = listOf(quickSearch, search, readUrl, research)

    private fun searchResult(r: ExaSearchResponse): ToolResult {
        onSources(r.results.map { ExaSource(it.url, it.title) })
        return ToolResult.Ok(buildJsonObject {
            putJsonArray("results") {
                r.results.forEach { res ->
                    add(buildJsonObject {
                        res.title?.let { put("title", it) }
                        put("url", res.url)
                        res.publishedDate?.let { put("published", it.take(10)) }
                        put("text", res.highlights.joinToString(" … "))
                    })
                }
            }
        })
    }

    private fun tool(spec: ToolSpec, body: suspend (JsonObject) -> ToolResult): Tool = object : Tool {
        override val spec = spec
        override suspend fun invoke(args: JsonObject): ToolResult = try {
            body(args)
        } catch (e: CancellationException) {
            throw e
        } catch (e: ExaException) {
            ToolResult.Error(friendly(e))
        }
    }

    private fun friendly(e: ExaException) = when (e.failure) {
        ExaFailure.NoKey -> "No Exa API key is set in Purple's settings."
        ExaFailure.InvalidKey -> "The Exa API key was rejected."
        ExaFailure.OutOfCredits -> "Exa is out of credits; the user needs to top up their Exa account."
        ExaFailure.RateLimited -> "Exa rate limit hit; try again in a moment."
        ExaFailure.Network -> "Couldn't reach Exa (network)."
        else -> e.message ?: "Exa error."
    }

    private fun missing(name: String) = ToolResult.Error("Missing required argument '$name'.")
}

private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.content?.trim()?.takeIf { it.isNotEmpty() }
private fun JsonObject.strings(key: String): List<String> =
    (this[key] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content?.trim()?.takeIf(String::isNotEmpty) }

/** Accepts http(s) URLs and bare spoken domains ("example.com/a" → https://example.com/a). */
internal fun normalizeUrl(raw: String): String? {
    val s = raw.trim()
    if (s.contains(' ')) return null
    val withScheme = if (Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:").containsMatchIn(s)) s else "https://$s"
    val url = withScheme.toHttpUrlOrNull() ?: return null
    if (!url.host.contains('.')) return null
    return url.toString()
}
