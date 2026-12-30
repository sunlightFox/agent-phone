package dev.agentphone.app.tier

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.util.concurrent.atomic.AtomicLong

/**
 * Tier1 (host-native foreground/split) + Tier2 (shell VirtualDisplay
 * background) control surface.
 *
 * Accessibility can only read interactive windows: the active window on the
 * default display (Tier1) and windows on other displays when they are
 * interactive (Tier2 virtual display). That platform limit is reported
 * honestly by the tier tools instead of faking a background tree.
 *
 * Snapshot handles are valid only for the latest snapshot revision; every
 * action revalidates the node (refresh + package/window match) before
 * dispatch, mirroring the container bridge's stale-tree discipline.
 */
class AgentAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile var instance: AgentAccessibilityService? = null
            private set
        val revisionCounter = AtomicLong(0)
    }

    data class WindowRef(
        val windowId: Int,
        val displayId: Int,
        val type: Int,
        val packageName: String?,
        val title: String?,
        val isActive: Boolean,
        val isFocused: Boolean,
        val bounds: Rect,
    )

    data class Snapshot(
        val revision: Long,
        val window: WindowRef,
        val nodes: List<Map<String, Any?>>,
        val truncated: Boolean,
    )

    // Node refs of the latest snapshot only; replaced wholesale each snapshot.
    @Volatile private var lastNodes: Map<String, AccessibilityNodeInfo> = emptyMap()
    @Volatile private var lastRevision: Long = 0
    @Volatile private var lastPackage: String? = null

    override fun onServiceConnected() {
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Tree is pulled on demand; events only keep the service warm.
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        if (instance === this) instance = null
        lastNodes = emptyMap()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    fun windows(): List<WindowRef> {
        val result = mutableListOf<WindowRef>()
        val seen = mutableSetOf<Int>()
        for (window in windows.orEmpty()) {
            val ref = window.toRef() ?: continue
            if (seen.add(ref.windowId)) result += ref
        }
        if (result.isEmpty()) {
            rootInActiveWindow?.let { root ->
                result += WindowRef(
                    windowId = root.windowId, displayId = 0,
                    type = AccessibilityWindowInfo.TYPE_APPLICATION,
                    packageName = root.packageName?.toString(), title = null,
                    isActive = true, isFocused = true,
                    bounds = Rect().also { root.getBoundsInScreen(it) },
                )
            }
        }
        return result
    }

    private fun AccessibilityWindowInfo.toRef(): WindowRef? {
        val root = root ?: return null
        val bounds = Rect().also { getBoundsInScreen(it) }
        return WindowRef(
            windowId = id,
            displayId = if (Build.VERSION.SDK_INT >= 30) displayId else 0,
            type = type,
            packageName = root.packageName?.toString(),
            title = title?.toString(),
            isActive = isActive, isFocused = isFocused, bounds = bounds,
        )
    }

    /**
     * Snapshot the best matching window: explicit displayId/packageName win,
     * otherwise the active application window. Returns null with [reason]
     * set when no interactive window matches (e.g. target is backgrounded
     * on the default display — the Tier1 platform limit).
     */
    fun snapshot(packageName: String?, displayId: Int?, maxNodes: Int): Pair<Snapshot?, String?> {
        val candidates = windows.orEmpty().mapNotNull { w -> w.toRef()?.let { w to it } }
        val filtered = candidates.filter { (_, ref) ->
            (packageName == null || ref.packageName == packageName) &&
                (displayId == null || ref.displayId == displayId)
        }
        val chosen = filtered.firstOrNull { it.second.isActive && it.second.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            ?: filtered.firstOrNull { it.second.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            ?: filtered.firstOrNull()
        val root: AccessibilityNodeInfo
        val ref: WindowRef
        if (chosen != null) {
            root = chosen.first.root ?: return null to "窗口根节点不可读"
            ref = chosen.second
        } else {
            val active = rootInActiveWindow
                ?: return null to "无障碍未读到任何交互窗口（服务刚启用或目标不在前台/虚拟屏）"
            if (packageName != null && active.packageName?.toString() != packageName) {
                return null to "目标 $packageName 不在前台交互窗口（当前 ${active.packageName}）。Tier1 只能操作前台/分屏窗口；真后台需 Tier2 Shizuku 虚拟屏"
            }
            if (displayId != null && displayId != 0) {
                return null to "显示 $displayId 上无交互窗口。确认 Tier2 虚拟屏已启动目标应用"
            }
            root = active
            ref = WindowRef(
                active.windowId, 0, AccessibilityWindowInfo.TYPE_APPLICATION,
                active.packageName?.toString(), null, true, true,
                Rect().also { active.getBoundsInScreen(it) },
            )
        }

        val revision = revisionCounter.incrementAndGet()
        val nodes = mutableListOf<Map<String, Any?>>()
        val refs = mutableMapOf<String, AccessibilityNodeInfo>()
        var truncated = false
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, String?>>()
        queue.add(root to null)
        var index = 0
        while (queue.isNotEmpty()) {
            if (nodes.size >= maxNodes) { truncated = true; break }
            val (node, parentHandle) = queue.removeFirst()
            val handle = "h${index++}"
            refs[handle] = node
            nodes += nodeMap(handle, parentHandle, node)
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it to handle) }
            }
        }
        lastNodes = refs
        lastRevision = revision
        lastPackage = ref.packageName
        return Snapshot(revision, ref, nodes, truncated) to null
    }

    private fun nodeMap(handle: String, parentHandle: String?, node: AccessibilityNodeInfo): Map<String, Any?> {
        val bounds = Rect().also { node.getBoundsInScreen(it) }
        val actions = mutableListOf<String>()
        if (node.isClickable) actions += "CLICK"
        if (node.isScrollable) { actions += "SCROLL_FORWARD"; actions += "SCROLL_BACKWARD" }
        if (node.isEditable) actions += "SET_TEXT"
        return mapOf(
            "handle" to handle, "parentHandle" to parentHandle,
            "className" to node.className?.toString(),
            // Password values are never returned.
            "text" to if (node.isPassword) null else node.text?.toString(),
            "contentDescription" to node.contentDescription?.toString(),
            "resourceId" to node.viewIdResourceName,
            "bounds" to mapOf(
                "left" to bounds.left, "top" to bounds.top,
                "right" to bounds.right, "bottom" to bounds.bottom,
            ),
            "visible" to node.isVisibleToUser, "enabled" to node.isEnabled,
            "editable" to node.isEditable, "checked" to if (node.isCheckable) node.isChecked else null,
            "selected" to node.isSelected, "focused" to node.isFocused,
            "clickable" to node.isClickable, "scrollable" to node.isScrollable,
            "password" to node.isPassword, "availableActions" to actions,
        )
    }

    /** Resolve a handle from the latest snapshot, or find by text/resourceId in a fresh walk. */
    fun resolve(handle: String?, text: String?, resourceId: String?, revision: Long?): Pair<AccessibilityNodeInfo?, String?> {
        if (handle != null) {
            if (revision != null && revision != lastRevision) {
                return null to "STALE_TREE：快照版本 $revision 已过期（当前 $lastRevision），重新 host_ui_snapshot"
            }
            val node = lastNodes[handle] ?: return null to "STALE_TREE：handle $handle 不在最新快照，重新 host_ui_snapshot"
            if (!node.refresh()) return null to "STALE_TREE：节点已失效，重新 host_ui_snapshot"
            if (lastPackage != null && node.packageName?.toString() != lastPackage) {
                return null to "STALE_TREE：节点包名已变化，重新 host_ui_snapshot"
            }
            return node to null
        }
        // 小窗/分屏时目标窗口未必是活动窗口：先在最近快照包名的窗口里找，
        // 再退回活动窗口。只认 rootInActiveWindow 会让小窗并行定位全灭。
        val roots = mutableListOf<AccessibilityNodeInfo>()
        windows.orEmpty()
            .filter { lastPackage == null || it.root?.packageName?.toString() == lastPackage }
            .mapNotNull { it.root }
            .forEach { roots += it }
        rootInActiveWindow?.let { if (roots.none { r -> r.windowId == it.windowId }) roots += it }
        if (roots.isEmpty()) return null to "无前台交互窗口"
        for (root in roots) {
            findNode(root, text, resourceId)?.let { return it to null }
        }
        return null to "未找到匹配节点（text=$text resourceId=$resourceId），先 host_ui_snapshot 核对"
    }

    private fun findNode(root: AccessibilityNodeInfo, text: String?, resourceId: String?): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < 2000) {
            val node = queue.removeFirst(); visited++
            val textMatch = text == null || node.text?.toString() == text ||
                node.contentDescription?.toString() == text
            val idMatch = resourceId == null || node.viewIdResourceName == resourceId ||
                node.viewIdResourceName?.substringAfter('/') == resourceId
            if (textMatch && idMatch && (text != null || resourceId != null)) return node
            for (i in 0 until node.childCount) node.getChild(i)?.let { queue.add(it) }
        }
        return null
    }

    fun click(node: AccessibilityNodeInfo): Pair<Boolean, String> {
        var current: AccessibilityNodeInfo? = node
        var hops = 0
        while (current != null && hops < 6) {
            if (current.isClickable && current.isEnabled) {
                if (current.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    return true to "accessibility ACTION_CLICK"
                }
                break
            }
            current = current.parent; hops++
        }
        // Fallback: gesture tap at node center (default display only).
        val bounds = Rect().also { node.getBoundsInScreen(it) }
        if (bounds.isEmpty) return false to "节点无可见 bounds，无法点击"
        val path = Path().apply { moveTo(bounds.exactCenterX(), bounds.exactCenterY()) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 80)).build()
        return dispatchGesture(gesture, null, null) to "gesture tap (${bounds.centerX()},${bounds.centerY()})"
    }

    fun setText(node: AccessibilityNodeInfo, value: String): Pair<Boolean, String> {
        if (!node.isEditable) {
            // Try focusing first; many fields become editable after click.
            node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            node.refresh()
        }
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
        }
        if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            return true to "accessibility ACTION_SET_TEXT"
        }
        return false to "ACTION_SET_TEXT 被拒绝（节点不可编辑或应用不暴露编辑语义）"
    }

    fun scroll(node: AccessibilityNodeInfo?, forward: Boolean): Pair<Boolean, String> {
        var current = node
        var hops = 0
        while (current != null && hops < 8) {
            if (current.isScrollable) {
                val action = if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                    else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                if (current.performAction(action)) return true to "accessibility scroll ${if (forward) "forward" else "backward"}"
                break
            }
            current = current.parent; hops++
        }
        // Gesture swipe inside the target window bounds (mini-window aware:
        // swiping full-screen coords would hit the user's app instead).
        val bounds = when {
            node != null -> Rect().also { node.getBoundsInScreen(it) }
            else -> {
                val root = windows.orEmpty()
                    .firstOrNull { lastPackage == null || it.root?.packageName?.toString() == lastPackage }
                    ?.root ?: rootInActiveWindow
                    ?: return false to "无可滚动节点且无前台窗口"
                Rect().also { root.getBoundsInScreen(it) }
            }
        }
        if (bounds.isEmpty) return false to "目标窗口无可见 bounds，无法滑动"
        val cx = bounds.exactCenterX()
        val y1 = bounds.top + bounds.height() * if (forward) 0.75f else 0.25f
        val y2 = bounds.top + bounds.height() * if (forward) 0.25f else 0.75f
        val path = Path().apply { moveTo(cx, y1); lineTo(cx, y2) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 300)).build()
        return dispatchGesture(gesture, null, null) to "gesture swipe ${if (forward) "up" else "down"}"
    }

    fun back(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)
}
