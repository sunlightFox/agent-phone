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
    private val layout = android.view.ViewTreeObserver.OnGlobalLayoutListener { invalidate() }
    private val preDraw = android.view.ViewTreeObserver.OnPreDrawListener {
        observed?.let { root ->
            val fingerprint = semanticFingerprint(root)
            if (lastFingerprint != null && lastFingerprint != fingerprint) invalidate()
            lastFingerprint = fingerprint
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
        invalidate()
    }

    private fun valid(lease: SessionLease) = leaseProvider() == lease && isLeaseValid(lease)

    private fun resolve(lease: SessionLease, requested: String?): PortResult<View> {
        if (!valid(lease)) return PortResult(code = ErrorCode.SESSION_EXPIRED, message = "Lease expired")
        val activity = activityProvider()
        val id = windowIdProvider()
        val root = activity?.window?.decorView
        if (activity == null || root == null || id == null || activity.isFinishing || activity.isDestroyed ||
            !root.isAttachedToWindow) return PortResult(code = ErrorCode.NOT_READY, message = "Guest window unavailable")
        if (!valid(lease)) return PortResult(code = ErrorCode.SESSION_EXPIRED, message = "Lease expired")
        if (requested != null && requested != id) {
            return PortResult(code = ErrorCode.STALE_TREE, message = "Window changed; read the new window tree")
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
        val resolved = resolve(request.lease, request.windowId)
        val root = resolved.value ?: return@onMain PortResult(code = resolved.code, message = resolved.message)
        val windowId = requireNotNull(observedWindow)
        if (hasAmbiguousTopWindow()) return@onMain PortResult(code = ErrorCode.UNSUPPORTED_SEMANTICS, message = "Topmost Dialog/Popup window cannot be established")
        val currentRevision = revision.get()
        val cursor = request.cursor
        if (cursor != null && !cursor.startsWith("$currentRevision:")) return@onMain PortResult(code = ErrorCode.STALE_TREE, message = "Tree cursor revision changed")
        val all = mutableListOf<UiNode>()
        handles.invalidate()
        targets.clear()
        var overflow = false
        fun visit(view: View, parent: String?) {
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
            val rect = Rect(); view.getGlobalVisibleRect(rect)
            val node = UiNode(handle, parent, role(view, info), view.javaClass.name, text, info?.contentDescription?.toString(), view.resourceNameSafe(), UiBounds(rect.left, rect.top, rect.right, rect.bottom), view.isShown && rect.width() > 0 && rect.height() > 0, view.isEnabled, info?.isEditable == true || view is android.widget.EditText, if (info?.isCheckable == true) info.isChecked else null, info?.isSelected == true, view.isFocused, actionSet, password)
            handles.register(handle, GuestTarget.ViewTarget(view).also { targets.add(it) }, request.lease, currentRevision); all += node
            if (view is ViewGroup) for (i in 0 until view.childCount) visit(view.getChildAt(i), handle)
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
                        val node = UiNode(virtualHandle, parentHandle, UiRole.OTHER, virtual.className?.toString(), if (passwordNode) null else virtual.text?.toString(), virtual.contentDescription?.toString(), null, UiBounds(rect.left, rect.top, rect.right, rect.bottom), virtual.isVisibleToUser, virtual.isEnabled, virtual.isEditable, if (virtual.isCheckable) virtual.isChecked else null, virtual.isSelected, virtual.isFocused, actions, passwordNode)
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
        while (System.nanoTime() < deadline) {
            var cursor: String? = null
            do {
                val result = inspect(InspectRequest(request.lease, cursor = cursor, maxNodes = 512), minOf(1_000L, ((deadline - System.nanoTime()) / 1_000_000L).coerceAtLeast(1)))
                val tree = result.value ?: return result
                try { if (NodeMatcher().unique(tree.nodes, request.predicate) != null) return PortResult(tree) }
                catch (_: AmbiguousNodeException) { return PortResult(code = ErrorCode.AMBIGUOUS_NODE, message = "Predicate matched multiple nodes") }
                cursor = tree.continuationCursor
            } while (cursor != null && System.nanoTime() < deadline)
            try { Thread.sleep(((deadline - System.nanoTime()) / 1_000_000L).coerceIn(0, 50)) } catch (_: InterruptedException) { Thread.currentThread().interrupt(); return PortResult(code = ErrorCode.TIMEOUT, message = "Wait interrupted") }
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
                resolved.code ?: ErrorCode.NOT_READY, resolved.message ?: "Window unavailable")
            if (hasAmbiguousTopWindow()) return@onMain ActionResult.Rejected(ErrorCode.UNSUPPORTED_SEMANTICS, "Topmost window is ambiguous")
            if (revision.get() != request.treeRevision) return@onMain ActionResult.Rejected(ErrorCode.STALE_TREE, "Tree revision changed")
            val target = request.handle?.let { handle ->
                handles.resolve(handle, request.lease, request.treeRevision)
            }
            if (request.handle != null && target == null) return@onMain ActionResult.Rejected(ErrorCode.STALE_TREE, "Unknown or stale handle")
            val actualTarget = target ?: GuestTarget.ViewTarget(root)
            val view = when (actualTarget) { is GuestTarget.ViewTarget -> actualTarget.view; is GuestTarget.VirtualTarget -> actualTarget.host }
            if (view.rootView !== root || !view.isShown || !view.isEnabled) return@onMain ActionResult.Rejected(ErrorCode.UNSUPPORTED_SEMANTICS, "Target is hidden or disabled")
            var virtualInfo: AccessibilityNodeInfo? = null
            if (actualTarget is GuestTarget.VirtualTarget) {
                virtualInfo = resolveVirtualInfo(actualTarget.host, actualTarget.childPath)
                if (virtualInfo == null) return@onMain ActionResult.Rejected(ErrorCode.UNSUPPORTED_SEMANTICS, "Virtual node path could not be resolved. Public in-process APIs cannot obtain virtualViewId, so virtual-node actions may be unavailable")
            }
            if (!valid(request.lease) || windowIdProvider() != request.windowId) {
                virtualInfo?.recycle()
                return@onMain ActionResult.Rejected(ErrorCode.SESSION_EXPIRED, "Window revoked")
            }
            val dispatched = when (val action = request.action) {
                UiAction.Click -> when (actualTarget) { is GuestTarget.ViewTarget -> view.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null) || view.performClick(); is GuestTarget.VirtualTarget -> virtualInfo?.performAction(AccessibilityNodeInfo.ACTION_CLICK, null) == true }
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
        while (System.nanoTime() < deadline && revision.get() == initialRevision && windowIdProvider() == request.windowId) {
            try { Thread.sleep(20) } catch (_: InterruptedException) { Thread.currentThread().interrupt(); break }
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
            hash = 31 * hash + view.isShown.hashCode()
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
