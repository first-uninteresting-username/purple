package io.github.first_uninteresting_username.purple.core.tools.agent

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext

/**
 * Who may drive the phone (PLAN.md "Sub-agent"): while a delegated task holds it, only calls made
 * by that helper (running inside [HelperCall]) get through; Purple's own phone-control calls are
 * refused, so the two never tap over each other.
 */
class PhoneLock {
    /** The task holding the phone, for the refusal message; null = free. */
    @Volatile var heldFor: String? = null
        private set

    fun hold(task: String) { heldFor = task }
    fun release() { heldFor = null }

    /** Why this call may not use the phone now, or null if it may. */
    suspend fun refusal(): String? {
        val task = heldFor ?: return null
        if (currentCoroutineContext()[HelperCall] != null) return null
        return "The helper is using the phone for a delegated task (\"${task.take(80)}\"). Use check_task to see how it's going, " +
            "or cancel_task to stop it and take over."
    }
}

/** Marks tool calls made by the sub-agent (they may use the phone while it's held for it). */
class HelperCall : AbstractCoroutineContextElement(HelperCall) {
    companion object Key : CoroutineContext.Key<HelperCall>
}
