package io.github.first_uninteresting_username.purple.session

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.AlarmClock
import android.provider.CalendarContract
import io.github.first_uninteresting_username.purple.assistant.openUrl
import io.github.first_uninteresting_username.purple.core.tools.device.AppEntry
import io.github.first_uninteresting_username.purple.core.tools.device.DeviceActions
import java.time.ZonedDateTime

/** [DeviceActions] with standard intents only (any clock/calendar/maps app; no Google services). */
class AndroidDeviceActions(private val context: Context) : DeviceActions {
    override fun now(): ZonedDateTime = ZonedDateTime.now()

    override fun setTimer(seconds: Int, label: String?) = start(
        Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            .apply { label?.let { putExtra(AlarmClock.EXTRA_MESSAGE, it) } },
    )

    override fun setAlarm(hour: Int, minute: Int, label: String?) = start(
        Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, hour)
            .putExtra(AlarmClock.EXTRA_MINUTES, minute)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            .apply { label?.let { putExtra(AlarmClock.EXTRA_MESSAGE, it) } },
    )

    override fun addCalendarReminder(title: String, at: ZonedDateTime): Boolean {
        val start = at.toInstant().toEpochMilli()
        return start(
            Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
                .putExtra(CalendarContract.Events.TITLE, title)
                .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, start)
                .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, start + 15 * 60_000)
                .putExtra(CalendarContract.Events.HAS_ALARM, 1),
        )
    }

    override fun launcherApps(): List<AppEntry> {
        val pm = context.packageManager
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(main, 0).map { AppEntry(it.loadLabel(pm).toString(), it.activityInfo.packageName) }
    }

    override fun openApp(packageName: String): Boolean {
        val intent = context.packageManager.getLaunchIntentForPackage(packageName) ?: return false
        return start(intent)
    }

    override fun openUrl(url: String): Boolean {
        openUrl(context, url)
        return true
    }

    override fun navigate(destination: String) = start(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(destination))))

    override fun copyToClipboard(text: String): Boolean = runCatching {
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return false
        clipboard.setPrimaryClip(ClipData.newPlainText("Purple", text))
    }.isSuccess

    private fun start(intent: Intent): Boolean = try {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}
