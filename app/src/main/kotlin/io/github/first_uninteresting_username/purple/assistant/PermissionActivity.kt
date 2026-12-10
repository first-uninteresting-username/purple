package io.github.first_uninteresting_username.purple.assistant

import android.app.Activity
import android.os.Bundle
import io.github.first_uninteresting_username.purple.PurpleApp

/**
 * Invisible activity that asks for runtime permissions the first time a feature needs them
 * (camera, contacts, …), since the assistant window can't. Result goes to [AssistantHost].
 */
class PermissionActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val perms = intent.getStringArrayExtra(EXTRA_PERMISSIONS).orEmpty()
        if (perms.isEmpty()) { finish(); return }
        if (savedInstanceState == null) requestPermissions(perms, 1)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        (application as PurpleApp).container.host.permissionResult(grantResults.isNotEmpty() && grantResults.all { it == android.content.pm.PackageManager.PERMISSION_GRANTED })
        finish()
    }

    companion object {
        const val EXTRA_PERMISSIONS = "permissions"
    }
}
