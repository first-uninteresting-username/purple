package io.github.first_uninteresting_username.purple.core.tools.device

import io.github.first_uninteresting_username.purple.core.tools.ToolResult
import java.text.Normalizer

/**
 * Finds the installed app a spoken name means. Names come from speech and from the model, so
 * they rarely match the launcher label exactly: "Google Chrome" for "Chrome", "WhatsApp" for
 * "Whats App", "the camera app", "spotfy". Matching ignores case, accents, punctuation, spaces and
 * filler words, accepts the label inside the name and the name inside the label, then the package
 * name, then small misspellings. The best tier wins; several apps in it make the match ambiguous.
 */
object AppMatcher {
    sealed interface Match {
        data class Found(val app: AppEntry) : Match
        /** Several apps fit equally well; the model should ask which one. */
        data class Ambiguous(val apps: List<AppEntry>) : Match
        /** Nothing fits; [closest] are the nearest labels, for the model to offer or retry with. */
        data class None(val closest: List<AppEntry>) : Match
    }

    private val filler = setOf("app", "apps", "application", "the", "my", "open")

    fun match(apps: List<AppEntry>, name: String): Match {
        val q = Key(name)
        if (q.compact.isEmpty()) return Match.None(emptyList())
        val entries = apps.distinctBy { it.packageName }.map { it to Key(it.label) }
        for (tier in tiers(q)) {
            val hits = entries.filter { (app, key) -> tier(app, key) }.map { it.first }
            if (hits.size == 1) return Match.Found(hits[0])
            if (hits.size > 1) return Match.Ambiguous(hits.sortedBy { it.label.length }.take(MAX_LISTED))
        }
        val closest = entries.filter { it.second.compact.isNotEmpty() }
            .sortedBy { (_, key) -> distance(q.compact, key.compact).toDouble() / maxOf(q.compact.length, key.compact.length) }
            .take(MAX_LISTED).map { it.first }
        return Match.None(closest)
    }

    /** The tool error for a name that didn't resolve to one app. */
    fun error(name: String, match: Match): ToolResult.Error = when (match) {
        is Match.Found -> error("found")
        is Match.Ambiguous -> ToolResult.Error(
            "Several apps match “$name”: ${match.apps.joinToString { it.label }}. Ask the user which one, then call again with its exact name.",
        )
        is Match.None -> ToolResult.Error(
            "No installed app is called “$name”." +
                if (match.closest.isEmpty()) "" else " Closest names: ${match.closest.joinToString { it.label }}. If one of these is what the user meant, call again with it.",
        )
    }

    private fun tiers(q: Key): List<(AppEntry, Key) -> Boolean> = listOf(
        { _, k -> k.compact == q.compact },
        { _, k -> k.compact.startsWith(q.compact) || q.compact.startsWith(k.compact) && k.compact.length >= 3 },
        { _, k -> q.words.isNotEmpty() && q.words.all { w -> k.words.any { it.startsWith(w) } } },
        { _, k -> k.words.isNotEmpty() && k.compact.length >= 3 && k.words.all { w -> w in q.words } },
        { _, k -> q.compact.length >= 3 && (q.compact in k.compact || k.compact.length >= 3 && k.compact in q.compact) },
        { app, _ -> q.compact.length >= 4 && app.packageName.lowercase().split('.').any { it == q.compact || it.startsWith(q.compact) } },
        { _, k -> q.compact.length >= 4 && distance(q.compact, k.compact) <= maxOf(1, minOf(q.compact.length, k.compact.length) / 4) },
    )

    /** A name reduced to what matters for matching. */
    private class Key(raw: String) {
        val words: List<String>
        val compact: String

        init {
            val plain = Normalizer.normalize(raw, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").lowercase()
            val all = plain.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
            words = all.filter { it !in filler }.ifEmpty { all }
            compact = words.joinToString("")
        }
    }

    private fun distance(a: String, b: String): Int {
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1)
            cur[0] = i
            for (j in 1..b.length) {
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            }
            prev = cur
        }
        return prev[b.length]
    }

    private const val MAX_LISTED = 5
}
