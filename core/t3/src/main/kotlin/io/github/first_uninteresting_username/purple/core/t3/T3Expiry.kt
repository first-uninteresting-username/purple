package io.github.first_uninteresting_username.purple.core.t3

/**
 * How close a pairing is to its end (tokens last 30 days, no refresh: docs/t3code.md), for the
 * settings line and the daily check that notifies before Purple loses T3 Code.
 */
sealed interface T3Expiry {
    /** No expiry known (older pairing). */
    data object Unknown : T3Expiry
    data class Valid(val daysLeft: Int) : T3Expiry
    /** Within [WARN_DAYS] of expiry: pair again soon. */
    data class Soon(val daysLeft: Int) : T3Expiry
    data object Expired : T3Expiry

    /** Notification key: one notification per state (and per pairing), not one per check. */
    val notifyKey: String? get() = when (this) {
        is Soon -> "soon"
        Expired -> "expired"
        else -> null
    }

    companion object {
        const val WARN_DAYS = 3
        private const val DAY_MS = 24L * 60 * 60 * 1000

        fun of(creds: T3Credentials, nowMs: Long): T3Expiry {
            val at = creds.expiresAtEpochMs ?: return Unknown
            if (nowMs >= at) return Expired
            val days = ((at - nowMs) / DAY_MS).toInt()
            return if (days < WARN_DAYS) Soon(days) else Valid(days)
        }

        /** "expires in 12 days", "expires today", "expired". */
        fun label(e: T3Expiry): String? = when (e) {
            T3Expiry.Unknown -> null
            T3Expiry.Expired -> "expired, pair again"
            is Valid -> days(e.daysLeft)
            is Soon -> days(e.daysLeft) + ", pair again soon"
        }

        private fun days(d: Int) = when (d) {
            0 -> "expires today"
            1 -> "expires tomorrow"
            else -> "expires in $d days"
        }
    }
}
