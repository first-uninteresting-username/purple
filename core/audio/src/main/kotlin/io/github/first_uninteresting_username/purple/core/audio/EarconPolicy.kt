package io.github.first_uninteresting_username.purple.core.audio

/** `AudioManager.getRingerMode()` reduced to what matters for earcons. */
enum class RingerMode { Normal, Vibrate, Silent }

/** What is true when an earcon is due. */
data class EarconConditions(
    /** The "Earcons" setting (on by default). */
    val enabled: Boolean,
    val ringer: RingerMode,
    val phoneMode: PhoneMode,
    /** The model's voice is playing right now. */
    val modelSpeaking: Boolean,
)

/**
 * Earcon rules (PLAN.md "Sheet layout"): quiet tones on the assistant stream, silent when off,
 * on vibrate/silent or in a call (haptics still fire; the caller does those regardless), and
 * ducked under the model's speech.
 */
object EarconPolicy {
    /** Playback volume (0..1, applied on top of the file's ~-18 dBFS) or null = don't play. */
    fun volume(c: EarconConditions): Float? = when {
        !c.enabled -> null
        c.ringer != RingerMode.Normal -> null
        c.phoneMode != PhoneMode.Normal -> null
        c.modelSpeaking -> DUCKED
        else -> FULL
    }

    const val FULL = 1f
    const val DUCKED = 0.4f
}
