package io.github.first_uninteresting_username.purple.assistant

import android.app.PendingIntent
import android.content.Intent
import android.service.quicksettings.TileService

/** Quick Settings tile "Purple": opens the assistant sheet (PLAN.md "Entry points"). */
class TalkTileService : TileService() {
    override fun onClick() {
        val intent = Intent(this, TalkActivity::class.java)
            .setAction(TalkActivity.ACTION_TALK)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE))
    }
}
