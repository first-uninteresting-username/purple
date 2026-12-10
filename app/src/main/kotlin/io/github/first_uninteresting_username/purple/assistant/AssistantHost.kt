package io.github.first_uninteresting_username.purple.assistant

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.VibrationEffect
import android.os.Vibrator
import io.github.first_uninteresting_username.purple.AppContainer
import io.github.first_uninteresting_username.purple.core.live.state.Phase
import io.github.first_uninteresting_username.purple.core.live.state.SessionEffect
import io.github.first_uninteresting_username.purple.core.tools.Unlocker
import io.github.first_uninteresting_username.purple.session.SessionController
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Owns the one [SessionController] of the process, so a session outlives the assistant window
 * ("continues like a call", PLAN.md "Audio & lifecycle"): while a session is active the
 * [SessionForegroundService] runs, and lock-state changes are forwarded to the controller.
 */
class AssistantHost(private val context: Context, container: AppContainer) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val keyguard = context.getSystemService(KeyguardManager::class.java)
    private val vibrator = context.getSystemService(Vibrator::class.java)
    @Volatile private var pendingUnlock: CompletableDeferred<Boolean>? = null

    private val unlocker = Unlocker {
        if (!keyguard.isKeyguardLocked) return@Unlocker true
        val d = CompletableDeferred<Boolean>()
        pendingUnlock = d
        context.startActivity(Intent(context, UnlockActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        withTimeoutOrNull(60.seconds) { d.await() } ?: false
    }

    val controller: SessionController = container.newSessionController(scope, unlocker, ::perform)

    private val lockReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            when (intent.action) {
                // Screen off on a secure device: treat as locked right away (the keyguard may lock later).
                Intent.ACTION_SCREEN_OFF -> controller.onLockChanged(keyguard.isDeviceSecure || keyguard.isKeyguardLocked)
                Intent.ACTION_USER_PRESENT -> controller.onLockChanged(false)
            }
        }
    }

    init {
        scope.launch {
            controller.state.map { it.phase != Phase.Idle }.distinctUntilChanged().collect { active ->
                if (active) onSessionActive() else onSessionIdle()
            }
        }
    }

    fun unlockResult(unlocked: Boolean) {
        pendingUnlock?.complete(unlocked)
        pendingUnlock = null
    }

    private var receiverRegistered = false

    private fun onSessionActive() {
        SessionForegroundService.start(context)
        if (!receiverRegistered) {
            val filter = IntentFilter().apply { addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_USER_PRESENT) }
            context.registerReceiver(lockReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            receiverRegistered = true
        }
    }

    private fun onSessionIdle() {
        SessionForegroundService.stop(context)
        if (receiverRegistered) {
            context.unregisterReceiver(lockReceiver)
            receiverRegistered = false
        }
    }

    /** Haptics now; earcons (synthesized OGGs, PLAN.md "Sheet layout") are not built yet. */
    private fun perform(effect: SessionEffect) {
        when (effect) {
            SessionEffect.HapticTick -> vibrator?.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))
            is SessionEffect.Earcon -> vibrator?.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK))
            else -> Unit
        }
    }
}
