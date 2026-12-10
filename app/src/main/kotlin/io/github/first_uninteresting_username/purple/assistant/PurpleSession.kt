package io.github.first_uninteresting_username.purple.assistant

import android.app.assist.AssistStructure
import android.content.Context
import android.graphics.Bitmap
import io.github.first_uninteresting_username.purple.core.vision.ScreenNode
import io.github.first_uninteresting_username.purple.core.vision.ScreenText
import io.github.first_uninteresting_username.purple.core.vision.jpeg
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import android.service.voice.VoiceInteractionSession
import io.github.first_uninteresting_username.purple.PurpleApp
import io.github.first_uninteresting_username.purple.ui.PurpleTheme

/**
 * The assistant window: the sheet over the current app. Showing it starts a session; hiding it
 * (tap outside, home) leaves the session running in [SessionForegroundService].
 */
class PurpleSession(context: Context) : VoiceInteractionSession(context), LifecycleOwner, SavedStateRegistryOwner, ViewModelStoreOwner,
    AssistantHost.SheetWindow {
    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedState = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedState.savedStateRegistry
    override val viewModelStore = ViewModelStore()

    private val host get() = (context.applicationContext as PurpleApp).container.host

    override fun onCreate() {
        super.onCreate()
        savedState.performRestore(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        // Text mode: the keyboard's insets reach the sheet, which pads itself above it.
        window.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }

    override fun onCreateContentView(): View = ComposeView(context).apply {
        setViewTreeLifecycleOwner(this@PurpleSession)
        setViewTreeSavedStateRegistryOwner(this@PurpleSession)
        setViewTreeViewModelStoreOwner(this@PurpleSession)
        setContent {
            PurpleTheme {
                SessionOverlay(host.controller, onDismiss = { hide() }, onOpenUrl = { url -> openUrl(context, url) })
            }
        }
    }

    override fun onPrepareShow(args: Bundle?, showFlags: Int) {
        super.onPrepareShow(args, showFlags)
        // A new invoke captures a new screen; bringing the sheet back after phone control doesn't.
        if (args?.getBoolean(EXTRA_RESTORE) != true) host.screen = null
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        host.sheetShown(this, fromAssistant = true)
        host.controller.start()
    }

    /** Phone control is acting: get out of the way (the session keeps running). */
    override fun collapse() = hide()

    /** Assist data (PLAN.md "Screen context"): kept locally; sent only through view_screen. */
    override fun onHandleAssist(state: AssistState) {
        val structure = state.assistStructure ?: return
        val roots = (0 until structure.windowNodeCount).map { node(structure.getWindowNodeAt(it).rootViewNode) }
        val previous = host.screen
        host.screen = CapturedScreen(ScreenText.flatten(roots), previous?.jpeg, structure.activityComponent?.packageName)
    }

    override fun onHandleScreenshot(screenshot: Bitmap?) {
        val jpeg = screenshot?.let { jpeg(it, 0) }
        val previous = host.screen
        host.screen = CapturedScreen(previous?.text.orEmpty(), jpeg, previous?.app)
    }

    private fun node(v: AssistStructure.ViewNode, depth: Int = 0): ScreenNode = ScreenNode(
        text = v.text?.toString(),
        description = v.contentDescription?.toString(),
        children = if (depth > 40) emptyList() else (0 until v.childCount).map { node(v.getChildAt(it), depth + 1) },
    )

    override fun onHide() {
        host.sheetGone(this)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        super.onHide()
    }

    companion object {
        /** showSession arg: the sheet comes back after phone control (not a new invoke). */
        const val EXTRA_RESTORE = "io.github.first_uninteresting_username.purple.RESTORE"
    }

    override fun onDestroy() {
        host.sheetGone(this)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        viewModelStore.clear()
        super.onDestroy()
    }
}
