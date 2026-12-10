package io.github.first_uninteresting_username.purple.assistant

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.VibrationEffect
import android.os.Vibrator
import io.github.first_uninteresting_username.purple.AppContainer
import io.github.first_uninteresting_username.purple.R
import io.github.first_uninteresting_username.purple.core.audio.device.EarconPlayer
import io.github.first_uninteresting_username.purple.core.live.state.EarconKind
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
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Owns the one [SessionController] of the process, so a session outlives the assistant window
 * ("continues like a call", PLAN.md "Audio & lifecycle"): while a session is active the
 * [SessionForegroundService] runs, and lock-state changes are forwarded to the controller.
 */
/** Screen captured at invoke: compact text, optional JPEG screenshot, foreground app package. */
class CapturedScreen(val text: String, val jpeg: ByteArray?, val app: String?)

class AssistantHost(private val context: Context, private val container: AppContainer) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val keyguard = context.getSystemService(KeyguardManager::class.java)
    private val vibrator = context.getSystemService(Vibrator::class.java)
    private val earcons = EarconPlayer(
        context,
        mapOf(
            EarconKind.ListenStart to R.raw.earcon_listen_start,
            EarconKind.SessionEnd to R.raw.earcon_session_end,
            EarconKind.ConfirmPrompt to R.raw.earcon_confirm_prompt,
            EarconKind.Error to R.raw.earcon_error,
        ),
    )
    private val earconsEnabled = container.settings.settings.map { it.earcons }
        .stateIn(scope, SharingStarted.Eagerly, true)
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

    @Volatile private var pendingPermission: CompletableDeferred<Boolean>? = null

    /** True when all [permissions] are granted, asking the user first if needed (PermissionActivity). */
    suspend fun ensurePermissions(vararg permissions: String): Boolean {
        val missing = permissions.filter { context.checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) return true
        val d = CompletableDeferred<Boolean>()
        pendingPermission?.complete(false)
        pendingPermission = d
        context.startActivity(
            Intent(context, PermissionActivity::class.java)
                .putExtra(PermissionActivity.EXTRA_PERMISSIONS, missing.toTypedArray())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        return withTimeoutOrNull(120.seconds) { d.await() } ?: false
    }

    fun permissionResult(granted: Boolean) {
        pendingPermission?.complete(granted)
        pendingPermission = null
    }

    /** Camera button: asks for the camera permission the first time. */
    fun setCamera(on: Boolean) {
        if (!on) { controller.setCamera(false); return }
        scope.launch { if (ensurePermissions(android.Manifest.permission.CAMERA)) controller.setCamera(true) }
    }

    /** Share screen button: consent every time, then the foreground service captures. */
    fun setScreenShare(on: Boolean) {
        if (on) context.startActivity(Intent(context, ScreenShareActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        else SessionForegroundService.stopSharing(context)
    }

    /** What was on screen at the last invoke (assist data); kept only for the running session. */
    @Volatile var screen: CapturedScreen? = null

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
        screen = null
        SessionForegroundService.stop(context)
        container.onSessionIdle()
        if (receiverRegistered) {
            context.unregisterReceiver(lockReceiver)
            receiverRegistered = false
        }
    }

    /**
     * Haptic tick on tool start; earcons (PLAN.md "Sheet layout") play the synthesized OGG when
     * [EarconPlayer]'s rules allow and always come with a haptic click (haptics fire even on
     * vibrate/silent or in a call).
     */
    private fun perform(effect: SessionEffect) {
        when (effect) {
            SessionEffect.HapticTick -> vibrator?.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))
            is SessionEffect.Earcon -> {
                vibrator?.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK))
                earcons.play(
                    effect.kind,
                    enabled = earconsEnabled.value,
                    modelSpeaking = controller.state.value.phase == Phase.ModelSpeaking,
                )
            }
            else -> Unit
        }
    }
}
