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
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import android.os.Bundle
import android.os.SystemClock
import io.github.first_uninteresting_username.purple.a11yservice.PurpleAccessibilityService
import io.github.first_uninteresting_username.purple.core.live.state.ToolActivity
import io.github.first_uninteresting_username.purple.core.vision.FrameGate
import io.github.first_uninteresting_username.purple.core.vision.jpeg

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
                // Screen back on: the keyguard may not have locked yet (lock delay, Smart Lock), and
                // then no USER_PRESENT follows, so read the real state instead of keeping the guess.
                Intent.ACTION_SCREEN_ON -> controller.onLockChanged(keyguard.isKeyguardLocked)
                Intent.ACTION_USER_PRESENT -> controller.onLockChanged(false)
            }
        }
    }

    init {
        scope.launch { watchActing() }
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

    /** Share screen button. */
    fun setScreenShare(on: Boolean) {
        scope.launch { shareScreen(on) }
    }

    private var shareJob: Job? = null

    /**
     * Continuous screen sharing. With Purple's accessibility service on, frames are screenshots of
     * the app window (no system prompt, Purple's own sheet isn't in them); otherwise falls back to
     * MediaProjection, which asks every time. Returns why it can't, or null.
     */
    suspend fun shareScreen(on: Boolean): String? {
        if (!on) {
            shareJob?.cancel()
            shareJob = null
            SessionForegroundService.stopSharing(context)
            controller.setScreenSharing(false)
            return null
        }
        if (!controller.state.value.phase.isLive) return "No conversation is running."
        if (shareJob?.isActive == true) return null
        // Android's prompt (MediaProjection) when the user chose it in settings. Otherwise, with the
        // accessibility service, the first frame must come through before sharing counts as on; if
        // the service can't capture at all, the prompt is the fallback.
        val viaService = PurpleAccessibilityService.Bridge.available && !container.settings.current().screenShareWithPrompt
        val first = if (viaService) PurpleAccessibilityService.Bridge.captureForSharing() else null
        if (first == null) {
            context.startActivity(Intent(context, ScreenShareActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return null
        }
        controller.setScreenSharing(true)
        shareJob = scope.launch {
            // Frames are taken about once a second; a gate interval of exactly 1 s would drop every
            // other one to timing jitter.
            val gate = FrameGate(minIntervalMs = 800)
            var next: Pair<android.graphics.Bitmap, android.graphics.Rect>? = first
            var misses = 0
            try {
                while (isActive) {
                    val started = SystemClock.elapsedRealtime()
                    val shot = next ?: PurpleAccessibilityService.Bridge.captureForSharing()
                    next = null
                    if (shot == null) {
                        // Usually an app that blocks screenshots; say so once instead of going quiet.
                        if (++misses == 3) controller.showNotice("Can't see this screen (the app may block screenshots)")
                    } else {
                        misses = 0
                        val bitmap = shot.first
                        val pixels = IntArray(bitmap.width * bitmap.height)
                        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                        if (gate.offer(SystemClock.elapsedRealtime(), FrameGate.signature(pixels, bitmap.width, bitmap.height))) {
                            controller.onVideoFrame(jpeg(bitmap, 0))
                        }
                        bitmap.recycle()
                    }
                    delay((1000 - (SystemClock.elapsedRealtime() - started)).coerceAtLeast(200))
                }
            } finally {
                controller.setScreenSharing(false)
            }
        }
        return null
    }

    // The sheet while phone control acts (PLAN.md "Phone control"): it collapses to a small pill
    // (accessibility overlay) so taps and gestures reach the app, and comes back when the agent is
    // done or needs a confirmation.

    /** The window showing the sheet right now (the assistant session or TalkActivity). */
    interface SheetWindow {
        /** Hides the sheet; the session keeps running. */
        fun collapse()
    }

    @Volatile private var sheet: SheetWindow? = null
    @Volatile private var sheetFromAssistant = true
    @Volatile private var collapsed = false

    fun sheetShown(window: SheetWindow, fromAssistant: Boolean) {
        sheet = window
        sheetFromAssistant = fromAssistant
        if (collapsed) {
            collapsed = false
            PurpleAccessibilityService.Bridge.hideOverlay()
        }
    }

    fun sheetGone(window: SheetWindow) {
        if (sheet === window) sheet = null
    }

    /** Before each agent step: get the sheet out of the way (no-op when it isn't showing). */
    suspend fun collapseForActing() {
        val window = sheet ?: return
        withContext(Dispatchers.Main) {
            collapsed = true
            window.collapse()
            PurpleAccessibilityService.Bridge.showOverlay { c -> ActingPill.view(c, controller, onExpand = ::restoreSheet, onStop = { container.stopAgent(); restoreSheet() }) }
        }
        delay(350) // the window animates out before the agent reads or touches the screen
    }

    /** Brings the sheet back after acting (or when the pill is tapped). */
    fun restoreSheet() {
        if (!collapsed) return
        collapsed = false
        scope.launch(Dispatchers.Main) {
            PurpleAccessibilityService.Bridge.hideOverlay()
            if (!controller.state.value.phase.isLive) return@launch
            val service = PurpleInteractionService.instance
            if (sheetFromAssistant && service != null) {
                service.showSession(Bundle().apply { putBoolean(PurpleSession.EXTRA_RESTORE, true) }, 0)
            } else {
                context.startActivity(Intent(context, TalkActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
    }

    /** Restore when no agent step ran for a moment, or a confirmation needs the sheet. */
    private suspend fun watchActing() {
        controller.state.map { s -> (s.confirmation != null) to s.tools.values.any { it == ToolActivity.Acting } }
            .distinctUntilChanged()
            .collectLatest { (confirming, acting) ->
                if (!collapsed) return@collectLatest
                if (confirming) { restoreSheet(); return@collectLatest }
                if (!acting) {
                    delay(2500)
                    restoreSheet()
                }
            }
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
            val filter = IntentFilter().apply { addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_USER_PRESENT) }
            context.registerReceiver(lockReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            receiverRegistered = true
        }
    }

    private fun onSessionIdle() {
        screen = null
        shareJob?.cancel()
        shareJob = null
        if (collapsed) {
            collapsed = false
            scope.launch(Dispatchers.Main) { PurpleAccessibilityService.Bridge.hideOverlay() }
        }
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
