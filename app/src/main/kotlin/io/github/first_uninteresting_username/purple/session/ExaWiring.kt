package io.github.first_uninteresting_username.purple.session

import io.github.first_uninteresting_username.purple.core.tools.exa.ExaClient
import io.github.first_uninteresting_username.purple.core.tools.exa.ExaSource
import io.github.first_uninteresting_username.purple.core.tools.exa.ExaTools
import io.github.first_uninteresting_username.purple.feature.sheet.SourceCard
import java.net.URI
import java.util.Locale
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient

/** Exa tools whose sources become sheet cards and whose costs go to the session's controller (N14). */
object ExaWiring {
    fun tools(
        http: OkHttpClient,
        apiKey: () -> String?,
        controller: () -> SessionController,
        baseUrl: HttpUrl = "https://api.exa.ai/".toHttpUrl(),
    ): ExaTools = ExaTools(
        ExaClient(http, apiKey = apiKey, baseUrl = baseUrl, onUsage = { u -> controller().recordExa(u.kind.name.lowercase(), u.dollars) }),
        onSources = { sources -> controller().showSources(sources.map(::card)) },
    )

    fun card(s: ExaSource): SourceCard {
        val host = runCatching { URI(s.url).host }.getOrNull()?.removePrefix("www.")
        return SourceCard(s.url, s.title, host ?: s.url)
    }

    /** Running cost of this conversation for the sheet; null until something was spent. */
    fun costLabel(usd: Double): String? = when {
        usd <= 0.0 -> null
        usd < 0.001 -> "<\$0.001 this conversation"
        else -> "\$" + String.format(Locale.ROOT, "%.3f", usd) + " this conversation"
    }
}
