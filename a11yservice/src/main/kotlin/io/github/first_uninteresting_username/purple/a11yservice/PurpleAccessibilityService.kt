package io.github.first_uninteresting_username.purple.a11yservice

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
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
        if (Bridge.service === this) Bridge.service = null
        super.onDestroy()
    }

    /** Node infos of the last snapshot by id, so tools act on exactly what the model saw. */
    private var lastNodes: Map<Int, AccessibilityNodeInfo> = emptyMap()

    internal fun snapshot(): UiSnapshot? {
        val root = rootInActiveWindow ?: return null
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
                bounds = intArrayOf(r.left, r.top, r.right, r.bottom), children = children,
            )
        }
        val tree = convert(root, 0) ?: return null
        lastNodes = nodes
        return UiSnapshot(root.packageName?.toString(), tree)
    }

    internal suspend fun tap(node: UiNode): Boolean {
        val info = lastNodes[node.id]
        if (info != null && clickableAncestor(info)?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) return true
        return gesture(Path().apply { moveTo(node.centerX.toFloat(), node.centerY.toFloat()) }, 60)
    }

    private fun clickableAncestor(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var cur: AccessibilityNodeInfo? = n
        while (cur != null && !cur.isClickable) cur = cur.parent
        return cur
    }

    internal fun type(node: UiNode, text: String): Boolean {
        val info = lastNodes[node.id] ?: return false
        info.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        return info.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    internal fun scroll(node: UiNode?, forward: Boolean): Boolean {
        val action = if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        val target = node?.let { lastNodes[it.id] } ?: lastNodes.values.firstOrNull { it.isScrollable } ?: return false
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

    private suspend fun gesture(path: Path, durationMs: Long): Boolean = suspendCancellableCoroutine { cont ->
        val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, durationMs)).build()
        val ok = dispatchGesture(g, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) { if (cont.isActive) cont.resume(true) }
            override fun onCancelled(gestureDescription: GestureDescription?) { if (cont.isActive) cont.resume(false) }
        }, null)
        if (!ok && cont.isActive) cont.resume(false)
    }

    /** [PhoneControl] over whichever service instance is connected. */
    object Bridge : PhoneControl {
        @Volatile internal var service: PurpleAccessibilityService? = null
        @Volatile var onActing: (UiNode?) -> Unit = {}

        override val available get() = service != null
        override suspend fun snapshot() = withContext(Dispatchers.Main) { service?.snapshot() }
        override suspend fun tap(node: UiNode) = withContext(Dispatchers.Main) { service?.tap(node) ?: false }
        override suspend fun type(node: UiNode, text: String) = withContext(Dispatchers.Main) { service?.type(node, text) ?: false }
        override suspend fun scroll(node: UiNode?, forward: Boolean) = withContext(Dispatchers.Main) { service?.scroll(node, forward) ?: false }
        override suspend fun global(action: GlobalAction) = withContext(Dispatchers.Main) { service?.global(action) ?: false }
        override fun acting(node: UiNode?) = onActing(node)
    }
}
