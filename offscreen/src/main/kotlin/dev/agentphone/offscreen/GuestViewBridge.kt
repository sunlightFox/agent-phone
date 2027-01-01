package dev.agentphone.offscreen

import android.app.Activity
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import dev.agentphone.bridge.*
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicLong

private sealed interface GuestTarget {
    data class ViewTarget(val view: View) : GuestTarget
    data class VirtualTarget(val host: View, val childPath: List<Int>) : GuestTarget
}

/** Reads only semantic View/accessibility data from one attached Activity window. */
class GuestViewBridge(
    private val activityProvider: () -> Activity?,
    private val leaseProvider: () -> SessionLease?,
    private val isLeaseValid: (SessionLease) -> Boolean,
    private val windowIdProvider: () -> String?,
    private val expectedDisplay: () -> Int? = { null },
    private val hasAmbiguousTopWindow: () -> Boolean = { false },
) : GuestBridge {
    /** Compatibility for the fixed-window instrumentation probe. */
    constructor(activity: Activity, leaseProvider: () -> SessionLease?, isLeaseValid: (SessionLease) -> Boolean,
        windowId: String, hasAmbiguousTopWindow: () -> Boolean = { false }) :
        this({ activity }, leaseProvider, isLeaseValid, { windowId }, { null }, hasAmbiguousTopWindow)

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val revision = AtomicLong(1)
    private val handles = HandleRegistry<GuestTarget>()
    // Keep the weak table's wrapper objects alive only for the current revision.
    private val targets = mutableListOf<GuestTarget>()
    private var lastFingerprint: Int? = null
    private var observed: View? = null
    private var observedLease: SessionLease? = null
    private var observedWindow: String? = null
    private var lastFingerprintAtMs = 0L
    private val layout = android.view.ViewTreeObserver.OnGlobalLayoutListener { invalidate() }
    private val preDraw = android.view.ViewTreeObserver.OnPreDrawListener {
        observed?.let { root ->
            // A full semantic walk on every pre-draw runs at display refresh
            // rate. Layout callbacks already invalidate promptly, so retain a
            // low-rate check for text-only changes that do not relayout.
            val now = android.os.SystemClock.elapsedRealtime()
            if (now - lastFingerprintAtMs >= 250L) {
                val fingerprint = semanticFingerprint(root)
                if (lastFingerprint != null && lastFingerprint != fingerprint) invalidate()
                lastFingerprint = fingerprint
                lastFingerprintAtMs = now
            }
        }
        true
    }
    private val boundsChanged = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> invalidate() }

    private fun invalidate() {
        revision.incrementAndGet()
        handles.invalidate()
        targets.clear()
    }

    /** Called on the UI thread by ActivityWindowRegistry. */
    fun detach(lease: SessionLease) {
        if (observedLease != lease) return
        observed?.let { root ->
            root.viewTreeObserver.takeIf { it.isAlive }?.let {
                it.removeOnGlobalLayoutListener(layout)
                it.removeOnPreDrawListener(preDraw)
            }
            root.removeOnLayoutChangeListener(boundsChanged)
        }
        observed = null
        observedLease = null
        observedWindow = null
        lastFingerprint = null
        lastFingerprintAtMs = 0L
        invalidate()
    }

    private fun valid(lease: SessionLease) = leaseProvider() == lease && isLeaseValid(lease)

    /**
     * followStale (inspect without a pagination cursor): a windowId from
     * before an in-session window change (Splash -> Main) maps onto the
     * successor window and returns its tree, instead of a dead-end
     * STALE_TREE. Actions never follow: handles/revisions belong to the
     * old window, so they reject with currentWindowId for re-snapshot.
     */
    private fun resolve(lease: SessionLease, requested: String?, followStale: Boolean = false): PortResult<View> {
        if (!valid(lease)) return PortResult(code = ErrorCode.SESSION_EXPIRED, message = "Lease expired")
        val activity = activityProvider()
        val id = windowIdProvider()
        val root = activity?.window?.decorView
        if (activity == null || root == null || id == null || activity.isFinishing || activity.isDestroyed ||
            !root.isAttachedToWindow) return PortResult(code = ErrorCode.NOT_READY, message = "Guest window unavailable")
        if (!valid(lease)) return PortResult(code = ErrorCode.SESSION_EXPIRED, message = "Lease expired")
        if (requested != null && requested != id && !followStale) {
            return PortResult(code = ErrorCode.STALE_TREE,
                message = "Window changed; re-snapshot currentWindowId=$id", currentWindowId = id)
        }
        expectedDisplay()?.let {
            if (DisplayLaunchPolicy.verify(it, root.display?.displayId) != null) {
                return PortResult(code = ErrorCode.DISPLAY_REJECTED, message = "Guest display changed")
            }
        }
        if (observed !== root || observedLease != lease || observedWindow != id) {
            observedLease?.let(::detach)
            observed = root
            observedLease = lease
            observedWindow = id
            root.viewTreeObserver.addOnGlobalLayoutListener(layout)
            root.viewTreeObserver.addOnPreDrawListener(preDraw)
            root.addOnLayoutChangeListener(boundsChanged)
            lastFingerprint = semanticFingerprint(root)
            lastFingerprintAtMs = android.os.SystemClock.elapsedRealtime()
        }
        return PortResult(root)
    }

    override fun inspect(request: InspectRequest, timeoutMillis: Long): PortResult<TreeSnapshot> = try {
        inspectWindow(request, timeoutMillis)
    } catch (_: TimeoutException) {
        PortResult(code = ErrorCode.TIMEOUT, message = "Guest inspect timed out")
    } catch (e: RuntimeException) {
        PortResult(code = ErrorCode.UNSUPPORTED_SEMANTICS, message = e.message ?: "Guest inspect failed")
    }

    private fun inspectWindow(request: InspectRequest, timeoutMillis: Long): PortResult<TreeSnapshot> = onMain(timeoutMillis) {
        val resolved = resolve(request.lease, request.windowId, followStale = request.cursor == null)
        val root = resolved.value ?: return@onMain PortResult(code = resolved.code, message = resolved.message,
            currentWindowId = resolved.currentWindowId)
        val windowId = requireNotNull(observedWindow)
        if (hasAmbiguousTopWindow()) return@onMain PortResult(code = ErrorCode.UNSUPPORTED_SEMANTICS, message = "Topmost Dialog/Popup window cannot be established")
        val currentRevision = revision.get()
        val cursor = request.cursor
        if (cursor != null && !cursor.startsWith("$currentRevision:")) return@onMain PortResult(code = ErrorCode.STALE_TREE, message = "Tree cursor revision changed; re-snapshot currentWindowId=$windowId", currentWindowId = windowId)
        val all = mutableListOf<UiNode>()
        handles.invalidate()
        targets.clear()
        var overflow = false
        // Backgrounded keep-alive: after moveTaskToBack the system marks
        // the guest window invisible (decor windowVisibility != VISIBLE),
        // so View.isShown is false for the whole tree and
        // getGlobalVisibleRect is empty, even though the hierarchy, its
        // layout and in-process click dispatch are fully alive on the
        // VirtualDisplay. Visibility here is therefore the view-chain
        // state (own visibility flags decor->node, as the old container
        // proved on device) and bounds are layout bounds; a GONE/INVISIBLE
        // ancestor still hides its subtree.
        fun visit(view: View, parent: String?, parentChainVisible: Boolean = true) {
            if (all.size >= 4096) { overflow = true; return }
            val info = try { view.createAccessibilityNodeInfo() } catch (_: RuntimeException) { null }
            val handle = "${request.lease.epoch}:$currentRevision:${all.size}"
            val password = info?.isPassword == true || view.isPasswordInput()
            val text = if (password) null else (info?.text?.toString() ?: (view as? android.widget.TextView)?.text?.toString())
            val actionSet = buildSet {
                if (view.isClickable || info?.actionList?.any { it.id == AccessibilityNodeInfo.ACTION_CLICK } == true) add(UiActionKind.CLICK)
                if (view.isScrollContainer || info?.actionList?.any { it.id == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD } == true) { add(UiActionKind.SCROLL_FORWARD); add(UiActionKind.SCROLL_BACKWARD) }
                if (view.isFocusable && (view is android.widget.EditText || info?.isEditable == true)) add(UiActionKind.SET_TEXT)
            }
            val loc = IntArray(2); view.getLocationOnScreen(loc)
            val bounds = UiBounds(loc[0], loc[1], loc[0] + view.width, loc[1] + view.height)
            // Root decor: system sets it INVISIBLE on moveTaskToBack while
            // the tree stays operable; ignore root's own flag only.
            val chainVisible = parentChainVisible &&
                (view === root || view.visibility == View.VISIBLE)
            val node = UiNode(handle, parent, role(view, info), view.javaClass.name, text, info?.contentDescription?.toString(), view.resourceNameSafe(), bounds, chainVisible && view.width > 0 && view.height > 0, view.isEnabled, info?.isEditable == true || view is android.widget.EditText, if (info?.isCheckable == true) info.isChecked else null, info?.isSelected == true, view.isFocused, actionSet, password)
            handles.register(handle, GuestTarget.ViewTarget(view).also { targets.add(it) }, request.lease, currentRevision); all += node
            if (view is ViewGroup) for (i in 0 until view.childCount) visit(view.getChildAt(i), handle, chainVisible)
            if (Build.VERSION.SDK_INT >= 16 && view.accessibilityNodeProvider != null) {
                // Public SDK child traversal does not expose virtualViewId. Keep an index path
                // for best-effort enumeration and later resolution. Actions can fail when the
                // provider's virtual tree changes or its semantics require the hidden ID.
                val parentInfo = try { view.createAccessibilityNodeInfo() } catch (_: RuntimeException) { null }
                if (parentInfo != null) {
                    fun visitVirtual(virtual: AccessibilityNodeInfo, path: List<Int>, parentHandle: String?, depth: Int) {
                        if (all.size >= 4096 || depth > 64) { overflow = true; virtual.recycle(); return }
                        val virtualHandle = "${request.lease.epoch}:$currentRevision:${all.size}"
                        val rect = Rect(); virtual.getBoundsInScreen(rect)
                        val passwordNode = virtual.isPassword
                        val actions = buildSet {
                            if (virtual.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK }) add(UiActionKind.CLICK)
                            if (virtual.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD }) add(UiActionKind.SCROLL_FORWARD)
                            if (virtual.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD }) add(UiActionKind.SCROLL_BACKWARD)
                            if (virtual.isEditable && virtual.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT }) add(UiActionKind.SET_TEXT)
                        }
                        val node = UiNode(virtualHandle, parentHandle, UiRole.OTHER, virtual.className?.toString(), if (passwordNode) null else virtual.text?.toString(), virtual.contentDescription?.toString(), null, UiBounds(rect.left, rect.top, rect.right, rect.bottom), chainVisible && (virtual.isVisibleToUser || (rect.width() > 0 && rect.height() > 0)), virtual.isEnabled, virtual.isEditable, if (virtual.isCheckable) virtual.isChecked else null, virtual.isSelected, virtual.isFocused, actions, passwordNode)
                        handles.register(virtualHandle, GuestTarget.VirtualTarget(view, path).also { targets.add(it) }, request.lease, currentRevision); all += node
                        val children = (0 until virtual.childCount).mapNotNull { i -> try { virtual.getChild(i)?.let { i to it } } catch (_: RuntimeException) { null } }
                        virtual.recycle()
                        children.forEach { (index, child) -> visitVirtual(child, path + index, virtualHandle, depth + 1) }
                    }
                    val children = (0 until parentInfo.childCount).mapNotNull { i -> try { parentInfo.getChild(i)?.let { i to it } } catch (_: RuntimeException) { null } }
                    parentInfo.recycle()
                    children.forEach { (index, child) -> visitVirtual(child, listOf(index), handle, 1) }
                }
            }
            info?.recycle()
        }
        visit(root, null)
        OffscreenDiag.log("offscreen", "stage=snapshot_visibility window=$windowId" +
            " decorShown=${root.isShown} windowVisibility=${root.windowVisibility}" +
            " backgrounded=${root.windowVisibility != View.VISIBLE}" +
            " nodes=${all.size} visible=${all.count { it.visible }}" +
            " requested=${request.windowId ?: "none"} followed=${request.windowId != null && request.windowId != windowId}")
        if (overflow) return@onMain PortResult(code = ErrorCode.UNSUPPORTED_SEMANTICS, message = "Tree exceeds traversal limit")
        val offset = request.cursor?.substringAfter(':')?.toIntOrNull() ?: 0
        if (offset !in 0..all.size) return@onMain PortResult(code = ErrorCode.STALE_TREE, message = "Invalid cursor")
        val limit = minOf(request.maxNodes, 512)
        val selected = mutableListOf<UiNode>(); var bytes = 0; var index = offset
        while (index < all.size && selected.size < limit) {
            val node = all[index]
            val size = listOf(node.handle, node.parentHandle, node.className, node.text, node.contentDescription, node.resourceId).sumOf { it?.toByteArray(Charsets.UTF_8)?.size ?: 0 } + 96
            if (selected.isNotEmpty() && bytes + size > 64 * 1024) break
            selected += node; bytes += size; index++
        }
        if (!valid(request.lease)) return@onMain PortResult(code = ErrorCode.SESSION_EXPIRED, message = "Lease revoked")
        val more = index < all.size
        PortResult(TreeSnapshot(request.lease.sessionId, request.lease.epoch, windowId, currentRevision, selected, more, if (more) "$currentRevision:$index" else null))
    }
    override fun waitFor(request: WaitRequest): PortResult<TreeSnapshot> {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(request.timeoutMillis)
        var attempt = 0
        while (System.nanoTime() < deadline) {
            var cursor: String? = null
            do {
                val result = inspect(InspectRequest(request.lease, cursor = cursor, maxNodes = 512), minOf(1_000L, ((deadline - System.nanoTime()) / 1_000_000L).coerceAtLeast(1)))
                val tree = result.value ?: return result
                try { if (NodeMatcher().unique(tree.nodes, request.predicate) != null) return PortResult(tree) }
                catch (_: AmbiguousNodeException) { return PortResult(code = ErrorCode.AMBIGUOUS_NODE, message = "Predicate matched multiple nodes") }
                cursor = tree.continuationCursor
            } while (cursor != null && System.nanoTime() < deadline)
            val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
            try { Thread.sleep(waitPollDelayMs(attempt++, remainingMs)) } catch (_: InterruptedException) { Thread.currentThread().interrupt(); return PortResult(code = ErrorCode.TIMEOUT, message = "Wait interrupted") }
        }
        return PortResult(code = ErrorCode.TIMEOUT, message = "Predicate not observed before deadline")
    }
    override fun perform(request: UiActionRequest): ActionResult {
        if (!valid(request.lease)) return ActionResult.Rejected(ErrorCode.SESSION_EXPIRED, "Lease expired")
        val calledOnMain = Looper.myLooper() == Looper.getMainLooper()
        val initialRevision = revision.get()
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(request.timeoutMillis)
        val dispatchTimeout = maxOf(1L, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()))
        val result = try { onMain(dispatchTimeout) {
            val resolved = resolve(request.lease, request.windowId)
            val root = resolved.value ?: return@onMain ActionResult.Rejected(
                resolved.code ?: ErrorCode.NOT_READY, resolved.message ?: "Window unavailable",
                resolved.currentWindowId)
            if (hasAmbiguousTopWindow()) return@onMain ActionResult.Rejected(ErrorCode.UNSUPPORTED_SEMANTICS, "Topmost window is ambiguous")
            if (revision.get() != request.treeRevision) return@onMain ActionResult.Rejected(ErrorCode.STALE_TREE, "Tree revision changed; re-snapshot currentWindowId=${observedWindow}", observedWindow)
            val target = request.handle?.let { handle ->
                handles.resolve(handle, request.lease, request.treeRevision)
            }
            if (request.handle != null && target == null) return@onMain ActionResult.Rejected(ErrorCode.STALE_TREE, "Unknown or stale handle; re-snapshot currentWindowId=${observedWindow}", observedWindow)
            val actualTarget = target ?: GuestTarget.ViewTarget(root)
            val view = when (actualTarget) { is GuestTarget.ViewTarget -> actualTarget.view; is GuestTarget.VirtualTarget -> actualTarget.host }
            // Chain visibility, not isShown: backgrounded (moveTaskToBack)
            // windows report isShown=false tree-wide while in-process
            // dispatch stays live. A truly hidden (GONE/INVISIBLE chain)
            // or disabled target still rejects.
            if (view.rootView !== root || !chainVisible(view, root) || !view.isEnabled) return@onMain ActionResult.Rejected(ErrorCode.UNSUPPORTED_SEMANTICS, "Target is hidden or disabled")
            var virtualInfo: AccessibilityNodeInfo? = null
            if (actualTarget is GuestTarget.VirtualTarget) {
                virtualInfo = resolveVirtualInfo(actualTarget.host, actualTarget.childPath)
                if (virtualInfo == null) return@onMain ActionResult.Rejected(ErrorCode.UNSUPPORTED_SEMANTICS, "Virtual node path could not be resolved. Public in-process APIs cannot obtain virtualViewId, so virtual-node actions may be unavailable")
            }
            if (!valid(request.lease)) {
                virtualInfo?.recycle()
                return@onMain ActionResult.Rejected(ErrorCode.SESSION_EXPIRED, "Lease revoked")
            }
            if (windowIdProvider() != request.windowId) {
                virtualInfo?.recycle()
                val current = windowIdProvider()
                return@onMain ActionResult.Rejected(ErrorCode.STALE_TREE,
                    "Window changed; re-snapshot currentWindowId=$current", current)
            }
            val dispatched = when (val action = request.action) {
                UiAction.Click -> when (actualTarget) { is GuestTarget.ViewTarget -> view.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null) || view.performClick() || dispatchTap(root, view); is GuestTarget.VirtualTarget -> virtualInfo?.performAction(AccessibilityNodeInfo.ACTION_CLICK, null) == true }
                is UiAction.Scroll -> { val id = if (action.forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD; when (actualTarget) { is GuestTarget.ViewTarget -> view.performAccessibilityAction(id, null); is GuestTarget.VirtualTarget -> virtualInfo?.performAction(id, null) == true } }
                is UiAction.SetText -> {
                    val args = android.os.Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, action.value) }
                    when (actualTarget) {
                        is GuestTarget.ViewTarget -> if (view is android.widget.EditText) { view.setText(action.value); true } else view.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                        is GuestTarget.VirtualTarget -> virtualInfo?.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) == true
                    }
                }
                UiAction.Back -> {
                    val now = android.os.SystemClock.uptimeMillis()
                    val down = root.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK, 0))
                    val up = root.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK, 0))
                    down || up
                }
            }
            virtualInfo?.recycle()
            OffscreenDiag.log("offscreen", "stage=perform_dispatch window=${request.windowId}" +
                " action=${request.action} dispatched=$dispatched" +
                " backgrounded=${root.windowVisibility != View.VISIBLE} decorShown=${root.isShown}")
            if (!dispatched) ActionResult.Rejected(ErrorCode.UNSUPPORTED_SEMANTICS, if (actualTarget is GuestTarget.VirtualTarget) "Virtual-node action was rejected. Public in-process APIs cannot obtain virtualViewId, so virtual-node actions may be unavailable" else "Target does not expose requested semantic action")
            else if (request.action is UiAction.SetText) {
                val read = when (actualTarget) {
                    is GuestTarget.ViewTarget -> view.createAccessibilityNodeInfo()
                    is GuestTarget.VirtualTarget -> resolveVirtualInfo(actualTarget.host, actualTarget.childPath)
                }
                try {
                    if (read == null || read.isPassword || view.isPasswordInput()) {
                        ActionResult.DispatchedUnverified("Text dispatched; field cannot be read back")
                    } else if ((read.text?.toString() ?: (view as? android.widget.TextView)?.text?.toString()) ==
                        (request.action as UiAction.SetText).value) {
                        ActionResult.Verified("Target text matched requested value", revision.get())
                    } else ActionResult.DispatchedUnverified("Text dispatched; read-back did not match")
                } finally {
                    read?.recycle()
                }
            } else ActionResult.DispatchedUnverified("Action dispatched; awaiting semantic tree change")
        } } catch (_: TimeoutException) { ActionResult.UnknownOutcome("UI dispatch timed out; do not replay operation") }
        catch (_: RuntimeException) { ActionResult.UnknownOutcome("UI dispatch interrupted; read back before retrying") }
        if (result !is ActionResult.DispatchedUnverified || calledOnMain || request.action is UiAction.SetText) return result
        var pollAttempt = 0
        while (System.nanoTime() < deadline && revision.get() == initialRevision && windowIdProvider() == request.windowId) {
            val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
            try { Thread.sleep(waitPollDelayMs(pollAttempt++, remainingMs)) } catch (_: InterruptedException) { Thread.currentThread().interrupt(); break }
        }
        if (!valid(request.lease)) {
            return ActionResult.UnknownOutcome("Guest window changed during read-back")
        }
        if (windowIdProvider() != request.windowId) {
            val remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
            if (remaining > 0) {
                val successor = inspect(InspectRequest(request.lease), remaining).value
                if (successor != null && successor.windowId == windowIdProvider()) {
                    return ActionResult.Verified("Guest window changed after semantic action", successor.treeRevision)
                }
            }
            return ActionResult.UnknownOutcome("Guest window changed but successor tree could not be read")
        }
        val current = revision.get()
        return if (current != initialRevision) ActionResult.Verified("Tree revision changed after semantic action", current)
        else ActionResult.DispatchedUnverified("No semantic tree change observed before deadline")
    }
    /** Own-visibility chain below decor; root decor flag is system-owned when backgrounded. */
    private fun chainVisible(view: View, root: View): Boolean {
        var current: View? = view
        while (current != null && current.parent != null) {
            // Root decor: system sets it INVISIBLE on moveTaskToBack while
            // the tree stays operable (same exemption as snapshot).
            if (current !== root && current.visibility != View.VISIBLE) return false
            current = current.parent as? View
        }
        return true
    }

    /**
     * Real touch dispatch at the target centre in decor coordinates
     * (old-container proven path for custom views with no click
     * listener). Works backgrounded: events go straight to the guest
     * view hierarchy, no window focus involved. Dispatch is on the
     * decor root, NOT through Window.Callback, so takeover touch
     * detection never mistakes Agent taps for user touches (synthetic
     * events also lack SOURCE_TOUCHSCREEN).
     */
    private fun dispatchTap(root: View, view: View): Boolean {
        if (view.width <= 0 || view.height <= 0) return false
        val loc = IntArray(2); view.getLocationOnScreen(loc)
        val rootLoc = IntArray(2); root.getLocationOnScreen(rootLoc)
        val x = loc[0] - rootLoc[0] + view.width / 2f
        val y = loc[1] - rootLoc[1] + view.height / 2f
        val now = android.os.SystemClock.uptimeMillis()
        val down = android.view.MotionEvent.obtain(now, now, android.view.MotionEvent.ACTION_DOWN, x, y, 0)
        val up = android.view.MotionEvent.obtain(now, now + 50, android.view.MotionEvent.ACTION_UP, x, y, 0)
        return try {
            root.dispatchTouchEvent(down)
            root.dispatchTouchEvent(up)
        } finally {
            down.recycle(); up.recycle()
        }
    }

    private fun View.isPasswordInput(): Boolean {
        if (this !is android.widget.TextView) return false
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        return when (inputType and InputType.TYPE_MASK_CLASS) {
            InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
            InputType.TYPE_CLASS_TEXT -> variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD || variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
            else -> false
        }
    }

    private fun semanticFingerprint(root: View): Int {
        var hash = 1
        fun visit(view: View) {
            if (!view.isPasswordInput()) hash = 31 * hash + (view as? android.widget.TextView)?.text?.toString().hashCode()
            hash = 31 * hash + view.contentDescription?.toString().hashCode()
            hash = 31 * hash + view.visibility.hashCode()
            hash = 31 * hash + view.isEnabled.hashCode()
            if (view is ViewGroup) for (index in 0 until view.childCount) visit(view.getChildAt(index))
        }
        visit(root); return hash
    }
    /** Resolves an index path through public AccessibilityNodeInfo.getChild(index) calls. */
    private fun resolveVirtualInfo(host: View, childPath: List<Int>): AccessibilityNodeInfo? {
        var current = try { host.createAccessibilityNodeInfo() } catch (_: RuntimeException) { null } ?: return null
        for (index in childPath) {
            val next = try { current.getChild(index) } catch (_: RuntimeException) { null }
            current.recycle()
            current = next ?: return null
        }
        return current
    }
    private fun role(view: View, info: AccessibilityNodeInfo?): UiRole = when {
        info?.isCheckable == true && view is android.widget.RadioButton -> UiRole.RADIO_BUTTON
        info?.isCheckable == true -> UiRole.CHECKBOX
        view is android.widget.EditText -> UiRole.TEXT_FIELD
        view is android.widget.Button -> UiRole.BUTTON
        view is android.widget.TextView -> UiRole.TEXT
        view is android.widget.AbsListView || view is android.widget.ScrollView -> UiRole.LIST
        else -> UiRole.OTHER
    }
    private fun View.resourceNameSafe(): String? = try { if (id == View.NO_ID) null else resources.getResourceEntryName(id) } catch (_: Exception) { null }
    private fun <T> onMain(timeout: Long, block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        val task = FutureTask(block); main.post(task)
        return try { task.get(timeout, TimeUnit.MILLISECONDS) } catch (e: TimeoutException) {
            task.cancel(false)
            throw e
        } catch (e: java.util.concurrent.ExecutionException) { throw (e.cause as? RuntimeException ?: RuntimeException(e.cause)) }
    }
}
