package io.github.first_uninteresting_username.purple.assistant

import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import io.github.first_uninteresting_username.purple.core.tools.device.MediaAction
import io.github.first_uninteresting_username.purple.core.tools.notify.MediaInfo
import io.github.first_uninteresting_username.purple.core.tools.notify.NotificationAccess
import io.github.first_uninteresting_username.purple.core.tools.notify.NotificationItem

/**
 * Notification access (PLAN.md "Notifications"): lets the tools read every app's notifications
 * and see/control media sessions. It keeps recently removed notifications in memory only (last
 * day, at most [MAX_RECENT]) so "what did Ana send?" works after a swipe; nothing is stored or
 * sent until the model calls a tool.
 */
class PurpleNotificationListener : NotificationListenerService() {
    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
    }

    override fun onListenerDisconnected() {
        if (instance === this) instance = null
        super.onListenerDisconnected()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (!keep(sbn)) return
        val item = item(this, sbn, active = false) ?: return
        synchronized(removed) {
            removed.removeAll { it.first == sbn.key }
            removed.addLast(sbn.key to item)
            while (removed.size > MAX_RECENT) removed.removeFirst()
        }
    }

    private fun keep(sbn: StatusBarNotification): Boolean {
        val n = sbn.notification
        return sbn.packageName != packageName &&
            n.flags and Notification.FLAG_GROUP_SUMMARY == 0 &&
            n.category != Notification.CATEGORY_SERVICE &&
            n.category != Notification.CATEGORY_TRANSPORT // media: now_playing covers it
    }

    companion object {
        private const val MAX_RECENT = 200
        private const val DAY_MS = 24L * 60 * 60 * 1000
        @Volatile private var instance: PurpleNotificationListener? = null
        private val removed = ArrayDeque<Pair<String, NotificationItem>>()

        fun component(context: Context) = ComponentName(context, PurpleNotificationListener::class.java)

        /** The user allowed notification access (Settings), connected or not. */
        fun granted(context: Context) =
            context.getSystemService(NotificationManager::class.java).isNotificationListenerAccessGranted(component(context))

        private fun label(context: Context, pkg: String): String = runCatching {
            val pm = context.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0))).toString()
        }.getOrDefault(pkg)

        private fun item(context: Context, sbn: StatusBarNotification, active: Boolean): NotificationItem? {
            val e = sbn.notification.extras
            val title = (e.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE) ?: e.getCharSequence(Notification.EXTRA_TITLE))?.toString()
            val text = (e.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: e.getCharSequence(Notification.EXTRA_TEXT))?.toString()
            @Suppress("DEPRECATION")
            val lines = Notification.MessagingStyle.Message.getMessagesFromBundleArray(e.getParcelableArray(Notification.EXTRA_MESSAGES))
                .map { m -> listOfNotNull(m.senderPerson?.name?.toString(), m.text?.toString()).joinToString(": ") }
            if (title.isNullOrBlank() && text.isNullOrBlank() && lines.isEmpty()) return null
            return NotificationItem(label(context, sbn.packageName), sbn.packageName, title, text, sbn.postTime, active, lines)
        }

        /** [NotificationAccess] for the tools, over the connected listener. */
        fun access(context: Context): NotificationAccess = object : NotificationAccess {
            override val granted get() = granted(context) && instance != null

            override fun notifications(): List<NotificationItem> {
                val service = instance ?: return emptyList()
                val active = runCatching { service.activeNotifications.toList() }.getOrDefault(emptyList())
                    .filter(service::keep).mapNotNull { item(service, it, active = true) }
                val activeKeys = active.map { it.packageName to it.postedAtMs }.toSet()
                val cutoff = System.currentTimeMillis() - DAY_MS
                val recent = synchronized(removed) { removed.map { it.second } }
                    .filter { it.postedAtMs >= cutoff && (it.packageName to it.postedAtMs) !in activeKeys }
                return active + recent
            }

            private fun controllers(): List<MediaController> = runCatching {
                context.getSystemService(MediaSessionManager::class.java).getActiveSessions(component(context))
            }.getOrDefault(emptyList()).filter { it.packageName != context.packageName }

            override fun mediaSessions(): List<MediaInfo> = controllers().map { c ->
                val md = c.metadata
                val st = c.playbackState
                MediaInfo(
                    app = label(context, c.packageName),
                    packageName = c.packageName,
                    title = md?.getString(MediaMetadata.METADATA_KEY_TITLE),
                    artist = md?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: md?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST),
                    album = md?.getString(MediaMetadata.METADATA_KEY_ALBUM),
                    playing = st?.state == PlaybackState.STATE_PLAYING || st?.state == PlaybackState.STATE_BUFFERING,
                    positionMs = st?.position?.takeIf { it >= 0 },
                    durationMs = md?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.takeIf { it > 0 },
                )
            }

            override fun control(packageName: String, action: MediaAction): Boolean {
                val c = controllers().firstOrNull { it.packageName == packageName } ?: return false
                val t = c.transportControls
                when (action) {
                    MediaAction.Play -> t.play()
                    MediaAction.Pause -> t.pause()
                    MediaAction.PlayPause -> if (c.playbackState?.state == PlaybackState.STATE_PLAYING) t.pause() else t.play()
                    MediaAction.Next -> t.skipToNext()
                    MediaAction.Previous -> t.skipToPrevious()
                    MediaAction.Stop -> t.stop()
                }
                return true
            }
        }
    }
}
