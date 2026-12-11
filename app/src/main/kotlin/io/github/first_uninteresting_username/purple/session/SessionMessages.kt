package io.github.first_uninteresting_username.purple.session

import io.github.first_uninteresting_username.purple.core.data.cost.CapCrossing
import io.github.first_uninteresting_username.purple.core.data.cost.CapLevel
import io.github.first_uninteresting_username.purple.core.live.session.LiveFailure
import io.github.first_uninteresting_username.purple.core.live.state.ErrorReason
import io.github.first_uninteresting_username.purple.core.live.state.NoticeKind
import java.util.Locale

/** User-facing texts for session failures and notices (PLAN.md "Failures"). */
object SessionMessages {
    /** First message when the user shares text/a link into Purple (share target). */
    fun shared(text: String) =
        "The user shared this with you and wants to talk about it (ask what they want if unclear): " + text.take(8000)

    /** Sheet notice for a watched T3 Code thread. */
    fun t3Notice(n: io.github.first_uninteresting_username.purple.core.t3.ThreadNotice): String = when (n) {
        is io.github.first_uninteresting_username.purple.core.t3.ThreadNotice.Finished -> "T3: “${n.thread.title}” finished"
        is io.github.first_uninteresting_username.purple.core.t3.ThreadNotice.Stopped -> "T3: “${n.thread.title}” stopped"
        is io.github.first_uninteresting_username.purple.core.t3.ThreadNotice.NeedsAnswer -> "T3: “${n.thread.title}” needs your answer"
    }

    fun reason(f: LiveFailure): ErrorReason = when (f) {
        LiveFailure.InvalidKey -> ErrorReason.InvalidKey
        LiveFailure.ModelUnavailable -> ErrorReason.ModelUnavailable
        LiveFailure.QuotaExceeded -> ErrorReason.RateLimited
        LiveFailure.NoNetworkPermission -> ErrorReason.NoNetworkPermission
        LiveFailure.Network, LiveFailure.ResumeRejected -> ErrorReason.Network
        LiveFailure.Protocol, LiveFailure.Server -> ErrorReason.Unknown
    }

    fun error(r: ErrorReason): String = when (r) {
        ErrorReason.Network -> "Can't reach Gemini. Check your connection."
        ErrorReason.NoNetworkPermission -> "Purple has no network permission. Allow Network in Purple's app settings."
        ErrorReason.InvalidKey -> "Gemini rejected the API key. Check it in Purple's settings."
        ErrorReason.RateLimited -> "Gemini rate limit or quota reached. Try again in a minute."
        ErrorReason.ModelUnavailable -> "This Live model isn't available for your key. Pick another in settings."
        ErrorReason.ExaError -> "Exa search failed."
        ErrorReason.ExaOutOfCredits -> "Exa is out of credits."
        ErrorReason.Unknown -> "Something went wrong."
    }

    fun notice(k: NoticeKind): String = when (k) {
        NoticeKind.Reconnecting -> "Reconnecting…"
        NoticeKind.Reconnected -> "Reconnected"
    }

    fun cap(c: CapCrossing): String {
        val total = String.format(Locale.ROOT, "%.2f", c.monthTotalUsd)
        val cap = String.format(Locale.ROOT, "%.2f", c.capUsd)
        return when (c.level) {
            CapLevel.Reached -> "Monthly cap reached: \$$total of \$$cap"
            else -> "80% of monthly cap used: \$$total of \$$cap"
        }
    }

    const val NO_GEMINI_KEY = "Add your Gemini API key in Purple's settings."
    const val NO_MIC = "Purple needs the microphone permission."
    const val UNLOCK_TO_CONTINUE = "Unlock your phone to continue this conversation."
    const val CONVERSATION_GONE = "That conversation is no longer in your history."
}
