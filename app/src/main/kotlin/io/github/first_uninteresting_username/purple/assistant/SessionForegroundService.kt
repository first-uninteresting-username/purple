package io.github.first_uninteresting_username.purple.assistant

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.IBinder
import android.view.KeyEvent
import io.github.first_uninteresting_username.purple.MainActivity
import io.github.first_uninteresting_username.purple.PurpleApp
import io.github.first_uninteresting_username.purple.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Keeps an active session running when the assistant window is gone or the phone locks
 * (foreground service type microphone) with an ongoing notification: Mute / End.
 */
class SessionForegroundService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val host get() = (application as PurpleApp).container.host

    private var media: MediaSession? = null

    override fun onBind(intent: Intent?): IBinder? = null

    /**
     * Headset / car media button while a session runs (see HeadsetButton). An active "playing"
     * media session makes Purple the media-button receiver until the session ends.
     */
    private fun startMediaSession() {
        media = MediaSession(this, "Purple").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
                    val key = mediaButtonIntent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java) ?: return false
                    if (key.action != KeyEvent.ACTION_UP || key.isLongPress) return key.keyCode in BUTTONS
                    if (key.keyCode !in BUTTONS) return false
                    host.controller.headsetButton()
                    return true
                }
            })
            setPlaybackState(
                PlaybackState.Builder()
                    .setActions(PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_STOP)
                    .setState(PlaybackState.STATE_PLAYING, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f)
                    .build(),
            )
            isActive = true
        }
        ownSession = media
    }

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.session_channel), NotificationManager.IMPORTANCE_LOW),
        )
        startForeground(ID, notification(muted = false), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        startMediaSession()
        scope.launch {
            host.controller.ui.map { it.muted }.distinctUntilChanged().collect { nm.notify(ID, notification(it)) }
        }
    }

    private var capturer: io.github.first_uninteresting_username.purple.core.vision.ScreenCapturer? = null

    /** Screen sharing: the service must hold the mediaProjection type before the projection is taken. */
    private fun startProjection(resultCode: Int, data: Intent) {
        capturer?.stop()
        startForeground(ID, notification(muted = host.controller.ui.value.muted), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        val projection = getSystemService(android.media.projection.MediaProjectionManager::class.java).getMediaProjection(resultCode, data)
            ?: run { host.controller.setScreenSharing(false); return }
        val metrics = resources.displayMetrics
        val bounds = getSystemService(android.view.WindowManager::class.java).maximumWindowMetrics.bounds
        capturer = io.github.first_uninteresting_username.purple.core.vision.ScreenCapturer(
            projection, bounds.width(), bounds.height(), metrics.densityDpi,
            onFrame = host.controller::onVideoFrame,
            onStopped = {
                capturer = null
                host.controller.setScreenSharing(false)
                runCatching { startForeground(ID, notification(host.controller.ui.value.muted), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) }
            },
        ).also { it.start() }
        host.controller.setScreenSharing(true)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PROJECTION -> {
                val data = intent.getParcelableExtra(EXTRA_DATA, Intent::class.java)
                if (data != null) startProjection(intent.getIntExtra(EXTRA_CODE, 0), data)
            }
            ACTION_STOP_SHARING -> capturer?.stop()
            ACTION_STOP_AGENT -> (application as PurpleApp).container.stopAgent()
            ACTION_TOGGLE_MUTE -> host.controller.setMuted(!host.controller.ui.value.muted)
            ACTION_END -> host.controller.end()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        capturer?.stop()
        if (ownSession === media) ownSession = null
        media?.run { isActive = false; release() }
        media = null
        scope.cancel()
        super.onDestroy()
    }

    private fun notification(muted: Boolean): Notification {
        fun action(action: String, code: Int) = PendingIntent.getService(
            this, code, Intent(this, SessionForegroundService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE,
        )
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.session_active))
            .setContentText(getString(if (muted) R.string.session_muted else R.string.session_listening))
            .setOngoing(true)
            .setContentIntent(open)
            .setCategory(Notification.CATEGORY_CALL)
            .addAction(Notification.Action.Builder(null, getString(if (muted) R.string.unmute else R.string.mute), action(ACTION_TOGGLE_MUTE, 1)).build())
            .addAction(Notification.Action.Builder(null, getString(R.string.end), action(ACTION_END, 2)).build())
            .apply {
                if (io.github.first_uninteresting_username.purple.a11yservice.PurpleAccessibilityService.Bridge.available) {
                    addAction(Notification.Action.Builder(null, getString(R.string.stop_agent), action(ACTION_STOP_AGENT, 4)).build())
                }
            }
            .apply { if (capturer != null) addAction(Notification.Action.Builder(null, getString(R.string.stop_sharing), action(ACTION_STOP_SHARING, 3)).build()) }
            .build()
    }

    companion object {
        private val BUTTONS = setOf(
            KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY,
            KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_STOP,
        )
        private const val CHANNEL = "session"
        private const val ID = 1
        private const val ACTION_TOGGLE_MUTE = "io.github.first_uninteresting_username.purple.MUTE"
        private const val ACTION_END = "io.github.first_uninteresting_username.purple.END"
        private const val ACTION_PROJECTION = "io.github.first_uninteresting_username.purple.PROJECTION"
        private const val ACTION_STOP_AGENT = "io.github.first_uninteresting_username.purple.STOP_AGENT"
        private const val ACTION_STOP_SHARING = "io.github.first_uninteresting_username.purple.STOP_SHARING"
        private const val EXTRA_CODE = "code"
        private const val EXTRA_DATA = "data"

        @Volatile private var ownSession: MediaSession? = null
        private val main = android.os.Handler(android.os.Looper.getMainLooper())
        private val reactivate = Runnable { ownSession?.isActive = true }

        /**
         * media_control: the system sends media keys to the session that played audio last, which
         * during a conversation is Purple's own (it catches the headset button). Step aside so the
         * key reaches the music app, then take the headset button back.
         */
        fun <T> mediaKeysToOtherApps(block: () -> T): T {
            main.removeCallbacks(reactivate)
            ownSession?.isActive = false
            try {
                return block()
            } finally {
                main.postDelayed(reactivate, 1500)
            }
        }

        fun startProjection(context: Context, resultCode: Int, data: Intent) {
            context.startForegroundService(
                Intent(context, SessionForegroundService::class.java).setAction(ACTION_PROJECTION).putExtra(EXTRA_CODE, resultCode).putExtra(EXTRA_DATA, data),
            )
        }

        fun stopSharing(context: Context) {
            context.startService(Intent(context, SessionForegroundService::class.java).setAction(ACTION_STOP_SHARING))
        }

        fun start(context: Context) {
            context.startForegroundService(Intent(context, SessionForegroundService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, SessionForegroundService::class.java))
        }
    }
}
