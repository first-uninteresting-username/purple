package io.github.first_uninteresting_username.purple.core.t3

/** Something the user should hear about a watched thread (PLAN.md "T3 Code"). */
sealed interface ThreadNotice {
    val thread: T3Thread
    data class Finished(override val thread: T3Thread) : ThreadNotice
    /** Failed, interrupted, cancelled or rolled back. */
    data class Stopped(override val thread: T3Thread) : ThreadNotice
    data class NeedsAnswer(override val thread: T3Thread) : ThreadNotice
}

object ThreadNotices {
    /** The notice for a thread changing from [before] to [after], if any (docs/t3code.md "Data model"). */
    fun between(before: T3Thread?, after: T3Thread): ThreadNotice? {
        if (before == null) return null
        if (after.needsAnswer && !before.needsAnswer) return ThreadNotice.NeedsAnswer(after)
        if (before.status.active && !after.status.active) {
            return when (after.status) {
                ThreadStatus.Completed, ThreadStatus.Idle -> ThreadNotice.Finished(after)
                ThreadStatus.Unknown -> null
                else -> ThreadNotice.Stopped(after)
            }
        }
        return null
    }
}
