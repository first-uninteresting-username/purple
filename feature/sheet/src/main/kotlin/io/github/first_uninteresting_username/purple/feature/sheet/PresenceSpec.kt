package io.github.first_uninteresting_username.purple.feature.sheet

import io.github.first_uninteresting_username.purple.core.live.state.Presence

/** Which MaterialShapes polygon a presence uses (names match `MaterialShapes.*`). */
enum class PresenceShapeName { Circle, Cookie9Sided, SoftBurst, Clover4Leaf, Cookie12Sided, Sunny, Pill, Gem, Square }

/** How the shape moves in a state (PLAN.md "Soft & calm"). */
enum class PresenceMotion { SlowBreathe, SlowRotation, ScaleWithUser, FastSpinWavy, RotateWithOrbit, PulseWithModel, Drift, QuickBreathe, WavyOutline, Settle }

enum class ColorRole { Outline, Primary, Secondary, Tertiary, Error }

data class PresenceSpec(val shape: PresenceShapeName, val motion: PresenceMotion, val color: ColorRole) {
    /** Reacts to voice amplitude (±8% scale + slight rotation speed-up), unless reduced motion. */
    val reactsToVoice get() = motion == PresenceMotion.ScaleWithUser || motion == PresenceMotion.PulseWithModel

    /** Drawn as an outline instead of filled. */
    val outlined get() = motion == PresenceMotion.WavyOutline

    companion object {
        /** The "Soft & calm" table from PLAN.md, one row per presence. Hidden has no shape. */
        fun of(p: Presence): PresenceSpec? = when (p) {
            Presence.Hidden -> null
            Presence.Connecting -> PresenceSpec(PresenceShapeName.Circle, PresenceMotion.SlowBreathe, ColorRole.Outline)
            Presence.Listening -> PresenceSpec(PresenceShapeName.Cookie9Sided, PresenceMotion.SlowRotation, ColorRole.Primary)
            Presence.UserSpeaking -> PresenceSpec(PresenceShapeName.SoftBurst, PresenceMotion.ScaleWithUser, ColorRole.Primary)
            Presence.Thinking -> PresenceSpec(PresenceShapeName.Clover4Leaf, PresenceMotion.FastSpinWavy, ColorRole.Tertiary)
            Presence.Searching -> PresenceSpec(PresenceShapeName.Cookie12Sided, PresenceMotion.RotateWithOrbit, ColorRole.Secondary)
            Presence.Speaking -> PresenceSpec(PresenceShapeName.Sunny, PresenceMotion.PulseWithModel, ColorRole.Primary)
            Presence.Acting -> PresenceSpec(PresenceShapeName.Pill, PresenceMotion.Drift, ColorRole.Tertiary)
            Presence.Confirm -> PresenceSpec(PresenceShapeName.Gem, PresenceMotion.QuickBreathe, ColorRole.Tertiary)
            Presence.Reconnecting -> PresenceSpec(PresenceShapeName.Circle, PresenceMotion.WavyOutline, ColorRole.Outline)
            Presence.Error -> PresenceSpec(PresenceShapeName.Square, PresenceMotion.Settle, ColorRole.Error)
        }
    }
}

/** Motion parameters from PLAN.md ("morph spring damping 0.8 / stiffness 380", "±8%", "~80 ms"). */
object PresenceMotionSpec {
    const val MORPH_DAMPING = 0.8f
    const val MORPH_STIFFNESS = 380f
    const val VOICE_SCALE = 0.08f
    const val AMPLITUDE_SMOOTHING_MS = 80
    const val VOICE_ROTATION_BOOST = 0.35f

    /** Degrees per second for the idle rotation of each motion (0 = none). */
    fun rotationDegPerSec(m: PresenceMotion): Float = when (m) {
        PresenceMotion.SlowRotation -> 12f
        PresenceMotion.ScaleWithUser, PresenceMotion.PulseWithModel -> 8f
        PresenceMotion.FastSpinWavy -> 120f
        PresenceMotion.RotateWithOrbit -> 30f
        PresenceMotion.Drift -> 4f
        else -> 0f
    }

    /** Breathing scale amplitude and period (ms); 0 = none. */
    fun breathe(m: PresenceMotion): Pair<Float, Int> = when (m) {
        PresenceMotion.SlowBreathe -> 0.04f to 2400
        PresenceMotion.QuickBreathe -> 0.03f to 900
        PresenceMotion.WavyOutline -> 0.02f to 1200
        else -> 0f to 0
    }

    /**
     * Wavy edge: the outline is pushed in and out radially, [count] waves around, travelling at
     * [speedRadPerSec]. Thinking = a lively wavy edge on the spinning clover; Reconnecting = a slow
     * wave running around the outlined circle.
     */
    data class Wave(val amplitude: Float, val count: Int, val speedRadPerSec: Float)

    fun wave(m: PresenceMotion): Wave? = when (m) {
        PresenceMotion.FastSpinWavy -> Wave(amplitude = 0.035f, count = 16, speedRadPerSec = 6f)
        PresenceMotion.WavyOutline -> Wave(amplitude = 0.04f, count = 10, speedRadPerSec = 2.5f)
        else -> null
    }

    /**
     * Displaces a point of a unit-space outline (centre 0.5, 0.5) radially by the wave at
     * [phase]. Returns the new (x, y).
     */
    fun wavy(x: Float, y: Float, phase: Float, w: Wave): Pair<Float, Float> {
        val dx = x - 0.5f
        val dy = y - 0.5f
        val theta = kotlin.math.atan2(dy, dx)
        val k = 1f + w.amplitude * kotlin.math.sin(w.count * theta + phase)
        return (0.5f + dx * k) to (0.5f + dy * k)
    }

    /** Scale for a smoothed voice amplitude in 0..1. */
    fun voiceScale(amplitude: Float): Float = 1f + VOICE_SCALE * amplitude.coerceIn(0f, 1f)
}
