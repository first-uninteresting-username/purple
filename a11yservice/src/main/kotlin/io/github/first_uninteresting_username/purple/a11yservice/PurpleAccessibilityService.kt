package io.github.first_uninteresting_username.purple.a11yservice

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import io.github.first_uninteresting_username.purple.core.tools.agent.ScreenShot
import java.io.ByteArrayOutputStream
import io.github.first_uninteresting_username.purple.core.tools.agent.GlobalAction
import io.github.first_uninteresting_username.purple.core.tools.agent.PhoneControl
import io.github.first_uninteresting_username.purple.core.tools.agent.UiNode
import io.github.first_uninteresting_username.purple.core.tools.agent.UiSnapshot
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/**
 * Purple's accessibility service (kept in its own module so it's easy to audit, PLAN.md
 * "Architecture"). It does nothing on its own: it only reads the window and acts when the
 * assistant's agent tools ask during a conversation, through [Bridge].
 */
class PurpleAccessibilityService : AccessibilityService() {
    override fun onServiceConnected() {
        super.onServiceConnected()
        Bridge.service = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    override fun onDestroy() {
        hideOverlay()
        if (Bridge.service === this) Bridge.service = null
        super.onDestroy()
    }

    /**
     * The window the user is looking at, never Purple's own (the assistant sheet is a window of this
     * package and must never be read, tapped or captured): the top application window, or a big
     * system window above it (notification shade, quick settings), so the agent reads and acts on
     * what's really in front, not on an app hidden under the shade.
     */
    private fun frontWindow(): AccessibilityWindowInfo? {
        val others = windows.filter { it.root?.packageName?.toString() != packageName }
        val app = others.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }.maxByOrNull { it.layer }
        val dm = resources.displayMetrics
        val screen = dm.widthPixels.toLong() * dm.heightPixels
        val system = others.filter { w ->
            w.type == AccessibilityWindowInfo.TYPE_SYSTEM && (app == null || w.layer > app.layer) &&
                Rect().also(w::getBoundsInScreen).let { it.width().toLong() * it.height() } * 3 >= screen
        }.maxByOrNull { it.layer }
        return system ?: app
    }

    /** Kept for screen sharing: the window in front. */
    private fun appWindow(): AccessibilityWindowInfo? = frontWindow()

    /** Screenshot of the app window only (API 34): Purple's sheet and overlay aren't in it. */
    internal suspend fun captureAppWindow(): Pair<Bitmap, Rect>? {
        val window = appWindow() ?: return null
        val bounds = Rect().also(window::getBoundsInScreen)
        val bitmap = suspendCancellableCoroutine<Bitmap?> { cont ->
            takeScreenshotOfWindow(window.id, mainExecutor, object : TakeScreenshotCallback {
                override fun onSuccess(result: ScreenshotResult) {
                    val hw = result.hardwareBuffer
                    val copy = Bitmap.wrapHardwareBuffer(hw, result.colorSpace)?.copy(Bitmap.Config.ARGB_8888, false)
                    hw.close()
                    if (cont.isActive) cont.resume(copy)
                }
                override fun onFailure(errorCode: Int) { if (cont.isActive) cont.resume(null) }
            })
        } ?: return null
        return bitmap to bounds
    }

    /**
     * Screenshot of the whole display (API 30), for screen sharing when the app window can't be
     * captured on its own (no app window found, or the window capture failed). Purple's sheet may
     * be in it.
     */
    internal suspend fun captureDisplay(): Pair<Bitmap, Rect>? {
        val bitmap = suspendCancellableCoroutine<Bitmap?> { cont ->
            takeScreenshot(android.view.Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
                override fun onSuccess(result: ScreenshotResult) {
                    val hw = result.hardwareBuffer
                    val copy = Bitmap.wrapHardwareBuffer(hw, result.colorSpace)?.copy(Bitmap.Config.ARGB_8888, false)
                    hw.close()
                    if (cont.isActive) cont.resume(copy)
                }
                override fun onFailure(errorCode: Int) { if (cont.isActive) cont.resume(null) }
            })
        } ?: return null
        return bitmap to Rect(0, 0, bitmap.width, bitmap.height)
    }

    // Overlay (the "Purple is acting" pill): TYPE_ACCESSIBILITY_OVERLAY needs no extra permission.
    private var overlay: View? = null
    private var overlayParams: WindowManager.LayoutParams? = null

    internal fun showOverlay(factory: (Context) -> View) {
        if (overlay != null) return
        val wm = getSystemService(WindowManager::class.java)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = (resources.displayMetrics.density * 40).toInt()
        }
        val view = factory(this)
        runCatching { wm.addView(view, params) }.onSuccess { overlay = view; overlayParams = params }
    }

    internal fun hideOverlay() {
        val view = overlay ?: return
        overlay = null
        overlayParams = null
        runCatching { getSystemService(WindowManager::class.java).removeView(view) }
    }

    /** Gestures pass through the pill while they run (it sits over the app). */
    private inline fun <T> passThrough(block: () -> T): T {
        val view = overlay
        val params = overlayParams
        val wm = getSystemService(WindowManager::class.java)
        if (view != null && params != null) {
            params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            runCatching { wm.updateViewLayout(view, params) }
        }
        try {
            return block()
        } finally {
            if (view != null && params != null && overlay === view) {
                params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
                runCatching { wm.updateViewLayout(view, params) }
            }
        }
    }

    /** Node infos of the last snapshot by handle ([UiNode.handle]), so tools act on what was read. */
    private var lastNodes: Map<Int, AccessibilityNodeInfo> = emptyMap()

    internal fun snapshot(): UiSnapshot? {
        val window = frontWindow()
        val root = window?.root ?: rootInActiveWindow?.takeIf { it.packageName?.toString() != packageName } ?: return null
        val nodes = HashMap<Int, AccessibilityNodeInfo>()
        var next = 1
        fun convert(n: AccessibilityNodeInfo, depth: Int): UiNode? {
            if (!n.isVisibleToUser) return null
            val id = next++
            nodes[id] = n
            val r = Rect().also(n::getBoundsInScreen)
            val children = if (depth > 50) emptyList() else (0 until n.childCount).mapNotNull { i -> n.getChild(i)?.let { convert(it, depth + 1) } }
            return UiNode(
                id = id, className = n.className?.toString(), text = n.text?.toString()?.takeIf { it.isNotBlank() && !n.isPassword },
                description = n.contentDescription?.toString()?.takeIf { it.isNotBlank() }, hint = n.hintText?.toString(),
                clickable = n.isClickable, editable = n.isEditable, scrollable = n.isScrollable,
                checked = if (n.isCheckable) n.isChecked else null, focused = n.isFocused,
                enabled = n.isEnabled, selected = n.isSelected, longClickable = n.isLongClickable,
                viewId = n.viewIdResourceName?.substringAfter(":id/")?.takeIf { it.isNotBlank() },
                bounds = intArrayOf(r.left, r.top, r.right, r.bottom), children = children,
            )
        }
        val tree = convert(root, 0) ?: return null
        lastNodes = nodes
        val bounds = window?.let { w -> Rect().also(w::getBoundsInScreen) }
        return UiSnapshot(
            packageName = root.packageName?.toString(),
            root = tree,
            window = bounds?.let { intArrayOf(it.left, it.top, it.right, it.bottom) },
            title = window?.title?.toString(),
            keyboard = windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD },
            system = window?.type == AccessibilityWindowInfo.TYPE_SYSTEM,
        )
    }

    /** The node as it is now (null if it's gone from the screen). */
    private fun live(node: UiNode): AccessibilityNodeInfo? = lastNodes[node.handle]?.takeIf { it.refresh() && it.isVisibleToUser }

    internal suspend fun tap(node: UiNode): Boolean {
        val info = live(node) ?: return false
        if (clickableAncestor(info)?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) return true
        // No click action (or the app ignored it): a real tap where the element is now.
        val r = Rect().also(info::getBoundsInScreen)
        return !r.isEmpty && tapAt(r.centerX(), r.centerY())
    }

    internal suspend fun longPress(node: UiNode): Boolean {
        val info = live(node) ?: return false
        var cur: AccessibilityNodeInfo? = info
        while (cur != null && !cur.isLongClickable) cur = cur.parent
        if (cur?.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK) == true) return true
        val r = Rect().also(info::getBoundsInScreen)
        return !r.isEmpty && swipe(r.centerX(), r.centerY(), r.centerX(), r.centerY(), 700)
    }

    /** The keyboard's Enter / Search key for this field (API 30 IME action). */
    internal fun submit(node: UiNode): Boolean {
        val info = live(node) ?: return false
        val ime = AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id
        return info.actionList.any { it.id == ime } && info.performAction(ime)
    }

    internal suspend fun tapAt(x: Int, y: Int): Boolean =
        gesture(Path().apply { moveTo(x.toFloat(), y.toFloat()) }, 60)

    internal suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): Boolean =
        gesture(Path().apply { moveTo(x1.toFloat(), y1.toFloat()); lineTo(x2.toFloat(), y2.toFloat()) }, durationMs)

    private fun clickableAncestor(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var cur: AccessibilityNodeInfo? = n
        while (cur != null && !cur.isClickable) cur = cur.parent
        return cur
    }

    /**
     * Replaces the field's text. ACTION_SET_TEXT first; it can fail or be undone by the app (some
     * Flutter, React Native and web fields), so the result is checked and, if the text isn't there,
     * it is pasted instead: select all, then paste from the clipboard.
     */
    internal suspend fun type(node: UiNode, text: String): Boolean {
        val info = live(node) ?: return false
        info.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        if (info.refresh() && !info.isFocused) info.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        val set = info.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (set && hasText(info, text)) return true
        return paste(info, text) || set
    }

    /** The field shows [text] (after the app had a moment to react). */
    private suspend fun hasText(info: AccessibilityNodeInfo, text: String): Boolean {
        kotlinx.coroutines.delay(150)
        if (!info.refresh()) return false
        val now = info.text?.toString() ?: return false
        return now == text || (info.isPassword && now.length == text.length) || now.contains(text.trim())
    }

    private suspend fun paste(info: AccessibilityNodeInfo, text: String): Boolean {
        val clipboard = getSystemService(android.content.ClipboardManager::class.java) ?: return false
        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Purple", text))
        val current = info.text?.length ?: 0
        if (current > 0) {
            val sel = Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, current)
            }
            info.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, sel)
        }
        return info.performAction(AccessibilityNodeInfo.ACTION_PASTE) && hasText(info, text)
    }

    /** Directional scroll when the list offers it (down/up), else forward/backward. */
    internal fun scroll(node: UiNode, forward: Boolean): Boolean {
        val target = live(node) ?: return false
        val directional = if (forward) AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN else AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP
        if (target.actionList.any { it.id == directional.id } && target.performAction(directional.id)) return true
        val action = if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        return target.performAction(action)
    }

    internal fun global(action: GlobalAction) = performGlobalAction(
        when (action) {
            GlobalAction.Back -> GLOBAL_ACTION_BACK
            GlobalAction.Home -> GLOBAL_ACTION_HOME
            GlobalAction.Recents -> GLOBAL_ACTION_RECENTS
            GlobalAction.Notifications -> GLOBAL_ACTION_NOTIFICATIONS
            GlobalAction.QuickSettings -> GLOBAL_ACTION_QUICK_SETTINGS
        },
    )

    private suspend fun gesture(path: Path, durationMs: Long): Boolean = passThrough {
        suspendCancellableCoroutine { cont ->
            val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, durationMs)).build()
            val ok = dispatchGesture(g, object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) { if (cont.isActive) cont.resume(true) }
                override fun onCancelled(gestureDescription: GestureDescription?) { if (cont.isActive) cont.resume(false) }
            }, null)
            if (!ok && cont.isActive) cont.resume(false)
        }
    }

    private companion object {
        /** Longer side ≤ [max] px, JPEG quality 70 (like camera and screen frames). */
        fun jpeg(bitmap: Bitmap, max: Int = 768): ByteArray {
            val longer = maxOf(bitmap.width, bitmap.height)
            val scaled = if (longer <= max) bitmap
            else Bitmap.createScaledBitmap(bitmap, bitmap.width * max / longer, bitmap.height * max / longer, true)
            return ByteArrayOutputStream().also { scaled.compress(Bitmap.CompressFormat.JPEG, 70, it) }.toByteArray()
        }
    }

    /** [PhoneControl] over whichever service instance is connected. */
    object Bridge : PhoneControl {
        @Volatile internal var service: PurpleAccessibilityService? = null
        @Volatile var onActing: (UiNode?) -> Unit = {}
        /** Set by the app: get the sheet out of the way before an agent step. */
        @Volatile var onBeforeActing: suspend () -> Unit = {}

        override val available get() = service != null
        override suspend fun snapshot() = withContext(Dispatchers.Main) { service?.snapshot() }
        override suspend fun tap(node: UiNode) = withContext(Dispatchers.Main) { service?.tap(node) ?: false }
        override suspend fun tapAt(x: Int, y: Int) = withContext(Dispatchers.Main) { service?.tapAt(x, y) ?: false }
        override suspend fun longPress(node: UiNode) = withContext(Dispatchers.Main) { service?.longPress(node) ?: false }
        override suspend fun longPressAt(x: Int, y: Int) = withContext(Dispatchers.Main) { service?.swipe(x, y, x, y, 700) ?: false }
        override suspend fun submit(node: UiNode) = withContext(Dispatchers.Main) { service?.submit(node) ?: false }
        override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long) =
            withContext(Dispatchers.Main) { service?.swipe(x1, y1, x2, y2, durationMs) ?: false }
        override suspend fun type(node: UiNode, text: String) = withContext(Dispatchers.Main) { service?.type(node, text) ?: false }
        override suspend fun scroll(node: UiNode, forward: Boolean) = withContext(Dispatchers.Main) { service?.scroll(node, forward) ?: false }
        override suspend fun global(action: GlobalAction) = withContext(Dispatchers.Main) { service?.global(action) ?: false }
        override suspend fun screenshot(): ScreenShot? {
            val (bitmap, b) = captureAppWindow() ?: return null
            return withContext(Dispatchers.Default) { ScreenShot(jpeg(bitmap), intArrayOf(b.left, b.top, b.right, b.bottom)) }
        }
        override suspend fun beforeActing() = onBeforeActing()
        override fun acting(node: UiNode?) = onActing(node)

        /** Screenshot of the app in front for continuous screen sharing (null = not possible now). */
        suspend fun captureAppWindow(): Pair<Bitmap, Rect>? = withContext(Dispatchers.Main) { service?.captureAppWindow() }

        /** The app window, else the whole display (screen sharing must not go blank). */
        suspend fun captureForSharing(): Pair<Bitmap, Rect>? = withContext(Dispatchers.Main) {
            val s = service ?: return@withContext null
            s.captureAppWindow() ?: s.captureDisplay()
        }

        fun showOverlay(factory: (Context) -> View) { service?.showOverlay(factory) }
        fun hideOverlay() { service?.hideOverlay() }
    }
}
