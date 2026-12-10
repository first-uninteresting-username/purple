package io.github.first_uninteresting_username.purple.session

import android.Manifest
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.SystemClock
import android.provider.ContactsContract
import android.provider.Settings
import android.view.KeyEvent
import io.github.first_uninteresting_username.purple.core.tools.device.CallOutcome
import io.github.first_uninteresting_username.purple.core.tools.device.Contact
import io.github.first_uninteresting_username.purple.core.tools.device.ContactLookup
import io.github.first_uninteresting_username.purple.core.tools.device.DndOutcome
import io.github.first_uninteresting_username.purple.core.tools.device.MediaAction
import io.github.first_uninteresting_username.purple.core.tools.device.Panel
import io.github.first_uninteresting_username.purple.core.tools.device.PhoneActions
import io.github.first_uninteresting_username.purple.core.tools.device.PhoneNumber
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** [PhoneActions] on the platform; runtime permissions are asked the first time a tool needs one. */
class AndroidPhoneActions(
    private val context: Context,
    private val ensurePermissions: suspend (Array<String>) -> Boolean,
) : PhoneActions {
    private val audio = context.getSystemService(AudioManager::class.java)

    override suspend fun findContacts(query: String): ContactLookup {
        if (!ensurePermissions(arrayOf(Manifest.permission.READ_CONTACTS))) return ContactLookup.NoPermission
        return withContext(Dispatchers.IO) {
            val byName = linkedMapOf<String, MutableList<PhoneNumber>>()
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER, ContactsContract.CommonDataKinds.Phone.TYPE, ContactsContract.CommonDataKinds.Phone.LABEL),
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?", arrayOf("%$query%"), null,
            )?.use { c ->
                while (c.moveToNext() && byName.size < 20) {
                    val name = c.getString(0) ?: continue
                    val type = ContactsContract.CommonDataKinds.Phone.getTypeLabel(context.resources, c.getInt(2), c.getString(3)).toString().lowercase()
                    byName.getOrPut(name) { mutableListOf() } += PhoneNumber(c.getString(1) ?: continue, type)
                }
            }
            ContactLookup.Found(byName.map { (n, nums) -> Contact(n, nums) })
        }
    }

    override suspend fun call(number: String): CallOutcome {
        val uri = Uri.fromParts("tel", number, null)
        if (ensurePermissions(arrayOf(Manifest.permission.CALL_PHONE)) && start(Intent(Intent.ACTION_CALL, uri))) return CallOutcome.Calling
        return if (start(Intent(Intent.ACTION_DIAL, uri))) CallOutcome.DialerOpened else CallOutcome.Failed
    }

    override fun draftSms(number: String?, text: String) =
        start(Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + (number?.let(Uri::encode) ?: ""))).putExtra("sms_body", text))

    override fun share(text: String, packageName: String?): Boolean {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        return if (packageName != null) start(send.setPackage(packageName)) else start(Intent.createChooser(send, null))
    }

    override fun media(action: MediaAction): Boolean {
        val code = when (action) {
            MediaAction.PlayPause -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            MediaAction.Play -> KeyEvent.KEYCODE_MEDIA_PLAY
            MediaAction.Pause -> KeyEvent.KEYCODE_MEDIA_PAUSE
            MediaAction.Next -> KeyEvent.KEYCODE_MEDIA_NEXT
            MediaAction.Previous -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            MediaAction.Stop -> KeyEvent.KEYCODE_MEDIA_STOP
        }
        val t = SystemClock.uptimeMillis()
        io.github.first_uninteresting_username.purple.assistant.SessionForegroundService.mediaKeysToOtherApps {
            audio.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0))
            audio.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0))
        }
        return true
    }

    override fun volume(percent: Int?, delta: Int?): Int {
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val current = audio.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / max
        val target = percent ?: (current + (delta ?: 0)).coerceIn(0, 100)
        if (percent != null || delta != null) audio.setStreamVolume(AudioManager.STREAM_MUSIC, (target / 100.0 * max).roundToInt(), AudioManager.FLAG_SHOW_UI)
        return audio.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / max
    }

    override fun torch(on: Boolean): Boolean {
        val cm = context.getSystemService(CameraManager::class.java)
        val id = cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true } ?: return false
        return runCatching { cm.setTorchMode(id, on) }.isSuccess
    }

    override fun dnd(on: Boolean): DndOutcome {
        val nm = context.getSystemService(NotificationManager::class.java)
        if (!nm.isNotificationPolicyAccessGranted) {
            start(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
            return DndOutcome.NeedsAccess
        }
        return runCatching {
            nm.setInterruptionFilter(if (on) NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_ALL)
        }.fold({ DndOutcome.Done }, { DndOutcome.Failed })
    }

    override fun panel(panel: Panel) = start(
        Intent(
            when (panel) {
                Panel.Wifi -> Settings.Panel.ACTION_WIFI
                Panel.Internet -> Settings.Panel.ACTION_INTERNET_CONNECTIVITY
                Panel.Volume -> Settings.Panel.ACTION_VOLUME
                Panel.Nfc -> Settings.Panel.ACTION_NFC
                Panel.Bluetooth -> Settings.ACTION_BLUETOOTH_SETTINGS
            },
        ),
    )

    private fun start(intent: Intent): Boolean = try {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}
