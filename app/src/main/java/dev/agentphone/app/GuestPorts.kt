package dev.agentphone.app

import android.app.Activity
import android.os.Looper
import dev.agentphone.bridge.*
import dev.agentphone.catalog.BuiltInApps
import dev.agentphone.offscreen.ActivityWindowRegistry
import dev.agentphone.offscreen.AndroidOffscreenSessionManager
import dev.agentphone.offscreen.GuestViewBridge
import java.lang.ref.WeakReference
import java.util.concurrent.TimeoutException

/** One handle table per live window. Never retain a destroyed Activity through the MCP server. */
internal class RegisteredGuestBridge(
    private val sessions: AndroidOffscreenSessionManager,
    private val windows: ActivityWindowRegistry,
) : GuestBridge {
    private class Binding(val info: SessionInfo, owner: Activity, bridge: GuestViewBridge) {
        val activity = WeakReference(owner)
        val guest = WeakReference(bridge)
    }
    private var binding: Binding? = null

    private fun resolve(lease: SessionLease, windowId: String?, followStale: Boolean = false): PortResult<GuestViewBridge> {
        val info = sessions.currentSession() ?: return unavailable()
        if (info.lease == lease && info.state == SessionState.PAUSED_USER_TAKEOVER) {
            return PortResult(code = ErrorCode.PAUSED_USER_TAKEOVER,
                message = "用户正在前台操作此应用。不要重试 UI 动作，等待 session_status 返回 READY 后重新读取页面。")
        }
        if (info.lease != lease || info.state != SessionState.READY) {
            return PortResult(code = ErrorCode.SESSION_EXPIRED, message = "租约已失效，请重新 app_open")
        }
        val window = info.windowId ?: return unavailable()
        if (windowId != null && windowId != window && !followStale) {
            return PortResult(code = ErrorCode.STALE_TREE,
                message = "窗口已变，请用 currentWindowId=$window 重新 ui_snapshot", currentWindowId = window)
        }
        val activity = activityFor(lease, window) ?: return unavailable()
        binding?.takeIf { it.info == info && it.activity.get() === activity }?.guest?.get()?.let { return PortResult(it) }
        val guest = GuestViewBridge(activity, { info.lease }, { candidate ->
            // Revalidate on the UI thread immediately before touching a View, including display migration.
            candidate == lease && activityFor(candidate, window) === activity &&
                (Looper.myLooper() != Looper.getMainLooper() ||
                    ((info.displayId ?: 0) > 0 && activity.window?.decorView?.display?.displayId == info.displayId))
        }, window)
        binding = Binding(info, activity, guest)
        return PortResult(guest)
    }

    private fun activityFor(lease: SessionLease, windowId: String): Activity? =
        windows.activityFor(lease)?.takeIf { activity ->
            !activity.isFinishing && !activity.isDestroyed &&
                sessions.isLeaseValid(lease) && windows.windowIdFor(lease) == windowId
        }

    private fun unavailable() = PortResult<Nothing>(code = ErrorCode.ENGINE_UNAVAILABLE,
        message = "没有可操作的离屏 guest Activity，请先确认 app_open 已获得 READY 会话")

    private fun read(lease: SessionLease, window: String?, followStale: Boolean = false,
        action: (GuestBridge) -> PortResult<TreeSnapshot>): PortResult<TreeSnapshot> =
        try {
            val result = resolve(lease, window, followStale)
            result.value?.let(action) ?: PortResult(code = result.code, message = result.message,
                currentWindowId = result.currentWindowId)
        } catch (_: TimeoutException) {
            PortResult(code = ErrorCode.TIMEOUT, message = "等待 guest 主线程回读超时")
        }

    override fun inspect(request: InspectRequest, timeoutMillis: Long) =
        // Cursor-less reads follow an in-session window change onto the
        // successor tree; the bridge is bound to the current window.
        read(request.lease, request.windowId, followStale = request.cursor == null) {
            it.inspect(if (request.cursor == null) request.copy(windowId = null) else request, timeoutMillis)
        }

    override fun waitFor(request: WaitRequest) = read(request.lease, null) { it.waitFor(request) }

    override fun perform(request: UiActionRequest): ActionResult {
        val result = try { resolve(request.lease, request.windowId) } catch (_: TimeoutException) {
            return ActionResult.Rejected(ErrorCode.TIMEOUT, "绑定 guest 窗口超时，未派发")
        }
        return result.value?.perform(request)
            ?: ActionResult.Rejected(result.code ?: ErrorCode.NOT_READY, result.message.orEmpty(),
                result.currentWindowId)
    }
}

internal class ContainerChrome(
    private val apps: AppManagerPort,
    private val sessions: OffscreenSessionManager,
) : BrowserPort {
    override fun open(timeoutMillis: Long) = apps.open(BuiltInApps.CHROME.appId, null, timeoutMillis)

    override fun navigate(lease: SessionLease, url: String, timeoutMillis: Long): PortResult<String> {
        val info = sessions.status(lease, timeoutMillis).value
            ?: return PortResult(code = ErrorCode.NOT_READY, message = "缺少有效的 Chrome 离屏会话，请先 browser_open")
        if (info.appId != BuiltInApps.CHROME.appId || info.state != SessionState.READY) {
            return PortResult(code = ErrorCode.NOT_READY, message = "该租约没有就绪的容器 Chrome 窗口")
        }
        // SET_TEXT alone proves neither submission nor the final URL after redirects.
        return PortResult(code = ErrorCode.NOT_READY, message = "缺少可核验最终 URL 的 Chrome 导航语义，未发起导航")
    }
}
