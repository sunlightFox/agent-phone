package dev.agentphone.bridge

import dev.agentphone.contracts.AppId
import java.util.UUID

data class SessionId(val value: String) {
    init { require(value.isNotBlank()) }
    companion object { fun create() = SessionId(UUID.randomUUID().toString()) }
}

enum class SessionState { STARTING, READY, PAUSED_USER_TAKEOVER, USER_TAKEOVER, CLOSED, FAILED }

/** A lease is valid only while its session id and epoch still match the active writer. */
data class SessionLease(val sessionId: SessionId, val epoch: Long) {
    init { require(epoch > 0) }
}

object SessionTransitions {
    private val allowed = mapOf(
        SessionState.STARTING to setOf(SessionState.READY, SessionState.PAUSED_USER_TAKEOVER, SessionState.FAILED, SessionState.USER_TAKEOVER, SessionState.CLOSED),
        SessionState.READY to setOf(SessionState.PAUSED_USER_TAKEOVER, SessionState.USER_TAKEOVER, SessionState.CLOSED, SessionState.FAILED),
        SessionState.PAUSED_USER_TAKEOVER to setOf(SessionState.READY, SessionState.CLOSED, SessionState.FAILED),
        SessionState.USER_TAKEOVER to setOf(SessionState.CLOSED),
        SessionState.FAILED to setOf(SessionState.CLOSED),
        SessionState.CLOSED to emptySet(),
    )
    fun requireAllowed(from: SessionState, to: SessionState) {
        require(to in allowed.getValue(from)) { "Illegal session transition $from -> $to" }
    }
}

enum class UiRole { UNKNOWN, BUTTON, TEXT, TEXT_FIELD, CHECKBOX, RADIO_BUTTON, IMAGE, LIST, LIST_ITEM, SCROLL_CONTAINER, WEB, OTHER }
enum class UiActionKind { CLICK, SCROLL_FORWARD, SCROLL_BACKWARD, SET_TEXT, BACK }

data class UiBounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    init { require(right >= left && bottom >= top) }
}

/** Password nodes may be described, but text must be null. Constructor rejects password values. */
data class UiNode(
    val handle: String,
    val parentHandle: String?,
    val role: UiRole,
    val className: String?,
    val text: String?,
    val contentDescription: String?,
    val resourceId: String?,
    val bounds: UiBounds,
    val visible: Boolean,
    val enabled: Boolean,
    val editable: Boolean,
    val checked: Boolean?,
    val selected: Boolean,
    val focused: Boolean,
    val availableActions: Set<UiActionKind>,
    val password: Boolean = false,
) {
    init {
        require(handle.isNotBlank())
        require(!password || text == null) { "Password field values must never be returned" }
    }
}

data class TreeSnapshot(
    val sessionId: SessionId,
    val epoch: Long,
    val windowId: String,
    val treeRevision: Long,
    val nodes: List<UiNode>,
    val truncated: Boolean,
    val continuationCursor: String?,
) {
    init {
        require(epoch > 0 && treeRevision >= 0 && windowId.isNotBlank())
        require(truncated == (continuationCursor != null))
        require(nodes.map { it.handle }.toSet().size == nodes.size)
    }
}

sealed interface UiAction {
    data object Click : UiAction
    data class Scroll(val forward: Boolean) : UiAction
    data class SetText(val value: String) : UiAction
    data object Back : UiAction
}

data class UiActionRequest(
    val lease: SessionLease,
    val windowId: String,
    val treeRevision: Long,
    val handle: String?,
    val operationId: String,
    val action: UiAction,
    val timeoutMillis: Long,
) {
    init { require(operationId.isNotBlank() && timeoutMillis > 0 && treeRevision >= 0) }
}

enum class ErrorCode {
    USER_ACTIVE, STALE_TREE, AMBIGUOUS_NODE, UNSUPPORTED_SEMANTICS, NEEDS_USER,
    DISPLAY_REJECTED, SESSION_EXPIRED, UNKNOWN_OUTCOME, TIMEOUT, NOT_READY,
    ENGINE_UNAVAILABLE, NOT_INSTALLED, TRANSPORT_DIED,
    // Guest main process crashed/died while opening; fail fast, do not
    // wait out the window timeout as UNKNOWN_OUTCOME. Appended at the
    // tail: GuestWireCodec encodes ErrorCode by ordinal.
    GUEST_CRASHED,
    // User took over the guest in the foreground; session is paused and
    // recoverable, not closed. Also appended at the tail for ordinal.
    PAUSED_USER_TAKEOVER,
}
sealed interface ActionResult {
    data class Verified(val evidence: String, val revision: Long) : ActionResult
    data class DispatchedUnverified(val detail: String) : ActionResult
    /** currentWindowId is set on STALE_TREE so the caller can re-snapshot the successor window directly. */
    data class Rejected(val code: ErrorCode, val detail: String, val currentWindowId: String? = null) : ActionResult
    data class UnknownOutcome(val detail: String, val code: ErrorCode = ErrorCode.UNKNOWN_OUTCOME) : ActionResult
}

data class PortResult<out T>(
    val value: T? = null,
    val code: ErrorCode? = null,
    val message: String? = null,
    // Preserve engine-specific errors without coupling this JVM module to engine-api.
    val sourceCode: String? = null,
    // Successor window inside the same session, set on STALE_TREE so the
    // caller can retry against the current window without guessing.
    val currentWindowId: String? = null,
) {
    val isSuccess get() = code == null && sourceCode == null && value != null
}
data class OpenSessionRequest(val appId: AppId, val timeoutMillis: Long) { init { require(timeoutMillis > 0) } }

/** Hybrid-tier execution layer (arch review 2026-12-30, route G).
 *  Tier1 host-native+accessibility (default), Tier2 shell/Shizuku+VirtualDisplay
 *  true background, Tier3 work-profile isolation, Tier4 Bcore container fallback.
 *  Existing container sessions report Tier4 so capability differences stay explicit. */
enum class ExecutionTier(val wire: String) {
    TIER1_HOST_NATIVE("tier1_host_native"),
    TIER2_SHELL_VD("tier2_shell_vd"),
    TIER3_WORK_PROFILE("tier3_work_profile"),
    TIER4_CONTAINER("tier4_container"),
}
enum class ExecutionMode(val wire: String) {
    FOREGROUND("foreground"), SPLIT("split"), MINI_WINDOW("mini_window"),
    BACKGROUND_VD("background_vd"), CONTAINER("container"),
}

data class SessionInfo(
    val lease: SessionLease, val appId: AppId, val state: SessionState, val windowId: String?, val displayId: Int?,
    val tier: ExecutionTier = ExecutionTier.TIER4_CONTAINER,
    val mode: ExecutionMode = ExecutionMode.CONTAINER,
)

data class InspectRequest(val lease: SessionLease, val windowId: String? = null, val cursor: String? = null, val maxNodes: Int = 256) { init { require(maxNodes > 0) } }
data class WaitRequest(val lease: SessionLease, val predicate: NodePredicate, val timeoutMillis: Long) { init { require(timeoutMillis > 0) } }
data class NodePredicate(val text: String? = null, val resourceId: String? = null, val role: UiRole? = null) {
    init { require(text != null || resourceId != null || role != null) }
}

/** Port calls must be bounded. Android implementations marshal short View work to the main thread and never wait there for IPC. */
interface OffscreenSessionManager {
    fun open(request: OpenSessionRequest): PortResult<SessionInfo>
    fun status(lease: SessionLease, timeoutMillis: Long): PortResult<SessionInfo>
    fun close(lease: SessionLease, timeoutMillis: Long): PortResult<Unit>
}
/** Port calls must honor timeoutMillis and must revalidate lease and tree revision at dispatch time. */
interface GuestBridge {
    fun inspect(request: InspectRequest, timeoutMillis: Long): PortResult<TreeSnapshot>
    fun waitFor(request: WaitRequest): PortResult<TreeSnapshot>
    fun perform(request: UiActionRequest): ActionResult
}

/** Window identity announced by a guest process for one exact offscreen lease. */
data class GuestWindowDeclaration(
    val appId: AppId,
    val lease: SessionLease,
    val displayId: Int,
    val windowId: String,
    val processId: String,
) {
    // Keep the event representable even when malformed. The receiving channel must reject it
    // with DISPLAY_REJECTED or a stale-window error instead of allowing it to become READY.
}

/** Guest-reported window state. appliedDisplayId is the display the
 *  window-session redirect actually added the main window to (proof of
 *  the relayout route); decorDisplayId may still report the default
 *  display the Activity was launched on. */
data class GuestWindowInfo(
    val declaration: GuestWindowDeclaration,
    val appliedDisplayId: Int,
    val decorDisplayId: Int,
    val attached: Boolean,
    val activityClass: String = "",
    val decorWidth: Int = 0,
    val decorHeight: Int = 0,
    val treeNodeCount: Int = 0,
    val visibleChainNodeCount: Int = 0,
    val contentPresent: Boolean = false,
    val contentNodeCount: Int = 0,
)

fun interface GuestUiChannelDeathListener {
    fun onTransportDied(lease: SessionLease)
}

/**
 * Transport-neutral IPC contract. Implementations must bound every call by its timeout,
 * revalidate the lease/window/revision at dispatch, and report a dead transport explicitly.
 */
interface GuestUiChannel : GuestBridge {
    fun declareWindow(declaration: GuestWindowDeclaration): PortResult<Unit>
    fun windowGone(lease: SessionLease, windowId: String, processId: String): PortResult<Unit>
    fun revoke(lease: SessionLease, timeoutMillis: Long): PortResult<Unit>
    fun setDeathListener(listener: GuestUiChannelDeathListener?)
}
interface AppCatalogPort {
    fun listApps(timeoutMillis: Long): PortResult<List<AppId>>
}

data class ContainerApp(
    val appId: AppId,
    val displayName: String,
    val packageName: String?,
    val ready: Boolean,
    val source: String,
    val versionName: String?,
    val versionCode: Long?,
    val state: String?,
    val isSelf: Boolean = false,
    val errorCode: String? = null,
    val errorMessage: String? = null,
    /** Current offscreen session state. ready continues to mean installation/catalog readiness. */
    val sessionState: String? = null,
    /** True/false only when the active session status proves a live/dead endpoint. Null means unverified. */
    val sessionProcessAlive: Boolean? = null,
    /** Best execution tier currently available for this app, and every tier it can run on.
     *  Host-installed packages are Tier1-capable; container-registered ones keep Tier4. */
    val tier: ExecutionTier = ExecutionTier.TIER4_CONTAINER,
    val availableTiers: List<ExecutionTier> = listOf(ExecutionTier.TIER4_CONTAINER),
    val hostInstalled: Boolean? = null,
)

enum class InstallSource { AUTO, HOST_REFERENCE, YINGYONGBAO, CHROME, APK_PATH }
enum class InstallStatus { INSTALLED, IN_PROGRESS, NEEDS_UI_ACTION, FAILED }
data class AppInstallRequest(
    val packageName: String?,
    val appName: String?,
    val source: InstallSource,
    val apkPaths: List<String>,
    val timeoutMillis: Long,
)
data class InstallOutcome(
    val installId: String,
    val status: InstallStatus,
    val appId: AppId? = null,
    val code: String? = null,
    val message: String,
    val nextSteps: List<String> = emptyList(),
    val session: SessionInfo? = null,
    val targetAppId: AppId? = null,
)
data class AppMutationResult(val appId: AppId, val status: String, val message: String)

/** App management remains available when the guest kernel is unavailable so errors stay visible. */
interface AppManagerPort : AppCatalogPort {
    override fun listApps(timeoutMillis: Long): PortResult<List<AppId>> {
        val result = list(timeoutMillis)
        return PortResult(result.value?.filter { it.ready && !it.isSelf }?.map { it.appId },
            result.code, result.message, result.sourceCode)
    }
    fun list(timeoutMillis: Long): PortResult<List<ContainerApp>>
    fun open(appId: AppId?, packageName: String?, timeoutMillis: Long): PortResult<SessionInfo>
    fun install(request: AppInstallRequest): InstallOutcome
    fun installStatus(installId: String, timeoutMillis: Long): PortResult<InstallOutcome>
    fun uninstall(appId: AppId, timeoutMillis: Long): PortResult<AppMutationResult>
    fun stop(appId: AppId, timeoutMillis: Long): PortResult<AppMutationResult>
}

interface BrowserPort {
    fun open(timeoutMillis: Long): PortResult<SessionInfo>
    fun navigate(lease: SessionLease, url: String, timeoutMillis: Long): PortResult<String>
}
