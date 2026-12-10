package io.github.first_uninteresting_username.purple.core.live.session

import io.github.first_uninteresting_username.purple.core.tools.ModelToolCaps

/**
 * What a Live model supports (PLAN.md "Models"). Known models ship profiles; unknown models get
 * [conservative] defaults: blocking tools, no thinking config, reconnect for changes.
 */
data class CapabilityProfile(
    val thinkingLevels: Set<ThinkingLevel>,
    val nonBlockingTools: Boolean,
    val responseScheduling: Boolean,
    val contextUpdate: Boolean,
    val proactiveVideo: Boolean,
    val voicesApi: Boolean,
) {
    fun supportsThinking(level: ThinkingLevel?) = level == null || level in thinkingLevels

    /** Tool rules for the effective thinking level (LOW+ = NON_BLOCKING only, no scheduling). */
    fun toolCaps(level: ThinkingLevel?): ModelToolCaps = when {
        !nonBlockingTools -> ModelToolCaps.Conservative
        isThinkingMode(level) -> ModelToolCaps.ThinkingMode
        else -> ModelToolCaps.FastMode.copy(schedulingSupported = responseScheduling)
    }

    companion object {
        val Gemini4Live = CapabilityProfile(
            thinkingLevels = ThinkingLevel.entries.toSet(),
            nonBlockingTools = true,
            responseScheduling = true,
            contextUpdate = true,
            proactiveVideo = true,
            voicesApi = true,
        )

        val conservative = CapabilityProfile(
            thinkingLevels = emptySet(), nonBlockingTools = false, responseScheduling = false, contextUpdate = false,
            proactiveVideo = false, voicesApi = false,
        )

        private val known = mapOf("gemini-4-live" to Gemini4Live)

        fun forModel(model: String): CapabilityProfile = known[model.removePrefix("models/")] ?: conservative

        fun isThinkingMode(level: ThinkingLevel?) = level != null && level != ThinkingLevel.MINIMAL
    }
}

/**
 * The sheet's thinking toggle: off = the configured default, on = one level above it (so it
 * always changes something). [label] is what the toggle shows.
 */
object ThinkingToggle {
    /** The level "Think harder" switches to from [default]; null = the model can't go higher. */
    fun harder(default: ThinkingLevel?, profile: CapabilityProfile): ThinkingLevel? {
        val order = listOf(ThinkingLevel.LOW, ThinkingLevel.MEDIUM, ThinkingLevel.HIGH)
        val from = default ?: ThinkingLevel.MINIMAL
        return order.firstOrNull { it.ordinal > from.ordinal && it in profile.thinkingLevels }
    }

    /**
     * The split button's main part: from the default, one level up; from any other level, back
     * to the default. Returns the default unchanged when the model can't go higher.
     */
    fun tap(current: ThinkingLevel?, default: ThinkingLevel?, profile: CapabilityProfile): ThinkingLevel? =
        if (raised(current, default)) default else harder(default, profile) ?: default

    /** The split button's menu: the thinking levels the model supports, lowest first. */
    fun menuLevels(profile: CapabilityProfile): List<ThinkingLevel> =
        listOf(ThinkingLevel.LOW, ThinkingLevel.MEDIUM, ThinkingLevel.HIGH).filter { it in profile.thinkingLevels }

    /** A level other than the configured default is in effect (the button shows filled). */
    fun raised(current: ThinkingLevel?, default: ThinkingLevel?): Boolean =
        (current ?: ThinkingLevel.MINIMAL) != (default ?: ThinkingLevel.MINIMAL)

    fun label(level: ThinkingLevel?): String = when (level) {
        null, ThinkingLevel.MINIMAL -> "Fast"
        ThinkingLevel.LOW -> "Think: low"
        ThinkingLevel.MEDIUM -> "Think: medium"
        ThinkingLevel.HIGH -> "Think: high"
    }
}

/** How to move a running session to another thinking level (docs/verify.md (b)). */
enum class ThinkingSwitch {
    /** Same mode (MINIMAL↔omitted, or among LOW/MEDIUM/HIGH): reconnect with the resumption handle. */
    Resume,
    /** Crossing MINIMAL↔thinking: the server refuses to resume; new session seeded with the transcript. */
    Reseed,
    None;

    companion object {
        fun plan(from: ThinkingLevel?, to: ThinkingLevel?): ThinkingSwitch = when {
            effective(from) == effective(to) -> None
            CapabilityProfile.isThinkingMode(from) == CapabilityProfile.isThinkingMode(to) -> Resume
            else -> Reseed
        }

        private fun effective(l: ThinkingLevel?) = l ?: ThinkingLevel.MINIMAL
    }
}
