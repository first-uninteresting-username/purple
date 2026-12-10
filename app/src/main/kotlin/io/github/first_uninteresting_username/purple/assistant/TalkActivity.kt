package io.github.first_uninteresting_username.purple.assistant

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import io.github.first_uninteresting_username.purple.MainActivity
import io.github.first_uninteresting_username.purple.PurpleApp
import io.github.first_uninteresting_username.purple.ui.PurpleTheme

/**
 * Entry points that open the assistant sheet without the launcher screen (PLAN.md "Entry points"):
 * headset / car voice button (`VOICE_COMMAND`), the Quick Settings tile, the "Talk" launcher
 * shortcut, and the share target (text or a link → ask about it). Shows over the lock screen like
 * the assistant gesture; personal tools still need an unlock.
 */
class TalkActivity : ComponentActivity(), AssistantHost.SheetWindow {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            // First run: the launcher screen asks for the microphone.
            startActivity(Intent(this, MainActivity::class.java))
            finish()
            return
        }
        val host = (application as PurpleApp).container.host
        if (savedInstanceState == null) host.controller.start(sharedText(intent))
        setContent {
            PurpleTheme {
                SessionOverlay(host.controller, onDismiss = { finish() }, onOpenUrl = { openUrl(this, it) })
            }
        }
    }

    override fun onStart() {
        super.onStart()
        (application as PurpleApp).container.host.sheetShown(this, fromAssistant = false)
    }

    override fun onDestroy() {
        (application as PurpleApp).container.host.sheetGone(this)
        super.onDestroy()
    }

    /** Phone control is acting: get out of the way (the session keeps running). */
    override fun collapse() = finish()

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        (application as PurpleApp).container.host.controller.start(sharedText(intent))
    }

    private fun sharedText(intent: Intent?): String? {
        if (intent?.action != Intent.ACTION_SEND) return null
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()
        val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)?.trim().orEmpty()
        return listOf(subject, text).filter { it.isNotEmpty() }.joinToString("\n").takeIf { it.isNotEmpty() }
    }

    companion object {
        const val ACTION_TALK = "io.github.first_uninteresting_username.purple.TALK"
    }
}
