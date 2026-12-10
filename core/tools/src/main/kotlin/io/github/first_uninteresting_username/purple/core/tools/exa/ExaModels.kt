package io.github.first_uninteresting_username.purple.core.tools.exa

enum class ExaSearchType(val wire: String) { Lite("lite"), Auto("auto") }

data class ExaSearchRequest(
    val query: String,
    val type: ExaSearchType = ExaSearchType.Lite,
    val numResults: Int = 5,
    /** auto only (lite rejects it): company, research paper, news, pdf, github, personal site, … */
    val category: String? = null,
    val includeDomains: List<String> = emptyList(),
    val excludeDomains: List<String> = emptyList(),
    /** ISO date or date-time. */
    val startPublishedDate: String? = null,
    val endPublishedDate: String? = null,
)

data class ExaResult(
    val url: String,
    val title: String?,
    val highlights: List<String>,
    val publishedDate: String?,
    val author: String?,
    val image: String?,
)

data class ExaSearchResponse(val requestId: String?, val results: List<ExaResult>, val costDollars: Double)

data class ExaPage(val url: String, val title: String?, val text: String)

data class ExaContentsResponse(val pages: List<ExaPage>, val failed: List<String>, val costDollars: Double)

/** A source card (search result, page or agent citation). */
data class ExaSource(val url: String, val title: String?)

data class ExaAgentResult(val runId: String?, val text: String, val citations: List<ExaSource>, val costDollars: Double)

enum class ExaCallKind { Lite, Auto, Contents, Agent }

/** One billed Exa call, for the cost tracker. [priced] = taken from the response, not the price table. */
data class ExaUsage(val kind: ExaCallKind, val dollars: Double, val priced: Boolean)

/** Fallback prices (USD per call; contents per page) when a response carries no cost (PLAN.md, 2026-12-09). */
data class ExaPrices(val lite: Double, val auto: Double, val contentsPerPage: Double, val agentMinimal: Double) {
    companion object {
        val Default = ExaPrices(lite = 0.004, auto = 0.007, contentsPerPage = 0.001, agentMinimal = 0.012)
    }
}

/** Result of [ExaClient.checkKey]. */
enum class ExaKeyStatus { Valid, Invalid, OutOfCredits, RateLimited, ServerError, Network }

enum class ExaFailure { NoKey, InvalidKey, OutOfCredits, RateLimited, BadRequest, Server, Network, AgentFailed }

class ExaException(val failure: ExaFailure, message: String, cause: Throwable? = null) : Exception(message, cause)
