package io.github.first_uninteresting_username.purple.assistant

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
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

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.session_channel), NotificationManager.IMPORTANCE_LOW),
        )
        startForeground(ID, notification(muted = false), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        scope.launch {
            host.controller.ui.map { it.muted }.distinctUntilChanged().collect { nm.notify(ID, notification(it)) }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE_MUTE -> host.controller.setMuted(!host.controller.ui.value.muted)
            ACTION_END -> host.controller.end()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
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
            .build()
    }

    companion object {
        private const val CHANNEL = "session"
        private const val ID = 1
        private const val ACTION_TOGGLE_MUTE = "io.github.first_uninteresting_username.purple.MUTE"
        private const val ACTION_END = "io.github.first_uninteresting_username.purple.END"

        fun start(context: Context) {
            context.startForegroundService(Intent(context, SessionForegroundService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, SessionForegroundService::class.java))
        }
    }
}
