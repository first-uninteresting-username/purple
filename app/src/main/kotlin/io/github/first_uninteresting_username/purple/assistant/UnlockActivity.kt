package io.github.first_uninteresting_username.purple.assistant

import android.app.Activity
import android.app.KeyguardManager
import android.os.Bundle
import io.github.first_uninteresting_username.purple.PurpleApp

/** Invisible activity that asks the keyguard to dismiss for a personal tool (PLAN.md "Lock screen"). */
class UnlockActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        val host = (application as PurpleApp).container.host
        getSystemService(KeyguardManager::class.java).requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() { host.unlockResult(true); finish() }
            override fun onDismissCancelled() { host.unlockResult(false); finish() }
            override fun onDismissError() { host.unlockResult(false); finish() }
        })
    }
}
