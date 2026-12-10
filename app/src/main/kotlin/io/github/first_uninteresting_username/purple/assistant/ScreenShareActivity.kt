package io.github.first_uninteresting_username.purple.assistant

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import io.github.first_uninteresting_username.purple.PurpleApp

/** Asks for screen-capture consent (every time, PLAN.md "Modes") and hands the grant to the service. */
class ScreenShareActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            startActivityForResult(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent(), 1)
        }
    }

    @Deprecated("Activity result API on a plain Activity")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val host = (application as PurpleApp).container.host
        if (resultCode == RESULT_OK && data != null) SessionForegroundService.startProjection(this, resultCode, data)
        else host.controller.setScreenSharing(false)
        finish()
    }
}
