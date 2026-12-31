package dev.agentphone.app

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.agentphone.app.theme.AgentPhoneTheme
import dev.agentphone.contracts.AppId
import dev.agentphone.contracts.LaunchRequest
import dev.agentphone.contracts.LaunchResult
import dev.agentphone.desktop.DesktopScreen
import dev.agentphone.desktop.rememberHostAppearance
import dev.agentphone.engine.SingleAdapterEngine
import dev.agentphone.engine.blackbox.BcoreBridge
import dev.agentphone.engine.blackbox.NewBlackboxKernel
import dev.agentphone.engine.api.DisplayLease
import dev.agentphone.engine.api.InstallRequest
import dev.agentphone.engine.api.OpenMode
import dev.agentphone.engine.api.EngineStatus
import dev.agentphone.offscreen.GuestCrashLog
import dev.agentphone.offscreen.OffscreenDiag
import java.io.File
import java.lang.ref.WeakReference
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {
    private var launchDialogResult by mutableStateOf<LaunchResult?>(null)
    private var launchDialogRetry: (() -> Unit)? by mutableStateOf(null)
    private var manualWatchToken = 0L
    @Volatile private var hostVisible = false
    private var pendingManualFailure: Pair<LaunchRequest, LaunchResult.Failed>? = null
    // Watcher failure dialog currently presented. It must never survive
    // the host losing the foreground: left in the window stack above a
    // guest that fronts afterwards, it intercepts/obscures guest touch
    // input (tap dead) while key focus belongs to the guest.
    private var presentedManualFailure: Pair<LaunchRequest, LaunchResult.Failed>? = null
    companion object {
        private var engineAdapter: SingleAdapterEngine? = null
        private var bcoreBridge: BcoreBridge? = null

        @Synchronized
        internal fun bcoreBridgeFor(context: Context): BcoreBridge =
            bcoreBridge ?: BcoreBridge(context.applicationContext).also { bcoreBridge = it }
        private var engineInstance: ManagedEngine? = null

        // 进程内共用一个队列，Activity 重建也不会让装入和打开并行执行。
        internal val launchExecutor by lazy { Executors.newSingleThreadExecutor() }
        private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
        private val pendingLaunches = mutableSetOf<AppId>() // 只在主线程访问。

        @Synchronized
        internal fun engineAdapterFor(context: Context): SingleAdapterEngine =
            engineAdapter ?: SingleAdapterEngine(
                context.applicationContext,
                NewBlackboxKernel(bcoreBridgeFor(context)),
            ).also { engineAdapter = it }

        @Synchronized
        internal fun engineFor(context: Context): ManagedEngine = engineInstance ?: object : ManagedEngine {
            // 桌面和 MCP 共用同一 registry。只有工作队列实际访问引擎时才初始化。
            private val adapter by lazy { engineAdapterFor(context) }
            override fun install(request: InstallRequest) = adapter.install(request)
            override fun open(appId: AppId, mode: OpenMode, displayLease: DisplayLease?) = adapter.open(appId, mode, displayLease)
            override fun status(appId: AppId) = adapter.status(appId)
            override fun close(appId: AppId) = adapter.close(appId)
            override fun revoke(appId: AppId) = adapter.revoke(appId)
        }.also { engineInstance = it }

        private fun enqueueLaunch(
            services: AppServices,
            request: LaunchRequest,
            activity: WeakReference<MainActivity>,
        ) {
            // 同一应用排队或启动中时忽略连点；不同应用按点击顺序处理。
            if (!pendingLaunches.add(request.appId)) return
            launchExecutor.execute {
                val result = services.manualLaunch(request)
                mainHandler.post {
                    pendingLaunches.remove(request.appId)
                    activity.get()?.showLaunchResult(result, services, request)
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER)
        val appContext = applicationContext
        val services = AppServices.get(appContext)
        val catalog = services.catalog
        setContent {
            val appearance = rememberHostAppearance()
            var snapshot by remember { mutableStateOf(catalog.store.snapshot()) }
            DisposableEffect(catalog) {
                val subscription = catalog.store.subscribe { value -> runOnUiThread { snapshot = value } }
                onDispose { subscription.close() }
            }
            AgentPhoneTheme(isDarkTheme = appearance.isDarkTheme, fontScale = appearance.fontScale) {
                DesktopScreen(
                    snapshot = snapshot,
                    appearance = appearance,
                    onLaunch = { request -> enqueueLaunch(services, request, WeakReference(this)) },
                    onRetry = { request -> services.retry(request.appId) },
                )
                launchDialogResult?.let { result ->
                    launchDiagnostic(catalog.store.record(result.appId), result)
                }?.let { diagnostic ->
                    LaunchResultDialog(
                        diagnostic,
                        onDismiss = {
                            launchDialogResult = null; launchDialogRetry = null
                            presentedManualFailure = null
                        },
                        onRetry = launchDialogRetry?.let { retry ->
                            {
                                launchDialogResult = null; launchDialogRetry = null
                                presentedManualFailure = null; retry()
                            }
                        },
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        hostVisible = true
        pendingManualFailure?.let { (request, failure) ->
            pendingManualFailure = null
            // Drop stale failures when the guest window is actually alive;
            // presenting one would overlay and block manual guest input.
            if (!guestWindowAlive(request.appId)) {
                presentManualFailure(request, failure)
            } else {
                OffscreenDiag.log("app", "stage=manual_failure_dialog action=drop_alive_on_resume app=${request.appId}")
            }
        }
    }

    override fun onPause() {
        hostVisible = false
        // The host is leaving the foreground (typically the guest just
        // fronted). A presented watcher-failure dialog would stay in the
        // window stack above the guest and intercept/obscure its touch
        // input while remaining invisible itself. Withdraw the dialog
        // window now; onResume re-checks guest evidence before any
        // re-presentation on the desktop.
        presentedManualFailure?.let { presented ->
            presentedManualFailure = null
            pendingManualFailure = presented
            launchDialogResult = null
            launchDialogRetry = null
            OffscreenDiag.log("app", "stage=manual_failure_dialog action=withdraw_on_pause app=${presented.first.appId}")
        }
        super.onPause()
    }

    /** Real guest-window evidence: manual registry or bridge lifecycle snapshot on display 0. */
    private fun guestWindowAlive(appId: AppId): Boolean {
        val manualAlive = runCatching {
            AppServices.get(applicationContext).manualWindowAlive(appId)
        }.getOrDefault(false)
        if (manualAlive) return true
        return runCatching {
            bcoreBridgeFor(this).guestManualEvidence(appId)?.onDefaultDisplay == true
        }.getOrDefault(false)
    }

    private fun showLaunchResult(result: LaunchResult, services: AppServices, request: LaunchRequest) {
        if (isFinishing || isDestroyed) return
        launchDialogRetry = null
        launchDialogResult = result
        // Only engine guests get the guest window watcher. Local runtime
        // (dsh host page) and host-app paths have no guest process/window;
        // applying guest criteria to them always times out.
        if (result is LaunchResult.Accepted &&
            result.path == dev.agentphone.contracts.LaunchPath.ENGINE_GUEST &&
            request.origin == dev.agentphone.contracts.LaunchOrigin.MANUAL_DESKTOP) {
            watchManualOpen(services, request)
        }
    }

    private fun watchManualOpen(services: AppServices, request: LaunchRequest) {
        val token = ++manualWatchToken
        val started = SystemClock.uptimeMillis()
        val logStart = runCatching { File(filesDir, "logs/engine.log").length() }.getOrDefault(0L)
        var delay = ManualOpenRecovery.INITIAL_POLL_MS
        var failureHandled = false
        fun poll() {
            if (token != manualWatchToken || isFinishing || isDestroyed) return
            val elapsed = SystemClock.uptimeMillis() - started
            val evidence = manualEvidence(services, request.appId, logStart)
            val outcome = ManualOpenRecovery.evaluate(evidence, elapsed)
            when (outcome) {
                ManualOpenRecovery.Outcome.WAIT -> {
                    delay = ManualOpenRecovery.nextPollDelay(delay)
                    mainHandler.postDelayed(::poll, delay)
                }
                ManualOpenRecovery.Outcome.READY -> {
                    // Guest came up after all (possibly after a failure
                    // dialog was presented during its slow cold start):
                    // withdraw the dialog/pending failure so no host
                    // window remains above the guest intercepting touch.
                    if (presentedManualFailure?.first?.appId == request.appId) {
                        presentedManualFailure = null
                        launchDialogResult = null
                        launchDialogRetry = null
                        OffscreenDiag.log("app", "stage=manual_failure_dialog action=dismiss_alive app=${request.appId} elapsedMs=$elapsed")
                    }
                    if (pendingManualFailure?.first?.appId == request.appId) {
                        pendingManualFailure = null
                        OffscreenDiag.log("app", "stage=manual_failure_dialog action=drop_pending_alive app=${request.appId} elapsedMs=$elapsed")
                    }
                }
                ManualOpenRecovery.Outcome.USER_LEFT -> Unit
                ManualOpenRecovery.Outcome.GUEST_CRASHED,
                ManualOpenRecovery.Outcome.CRASH_FUSE_OPEN,
                ManualOpenRecovery.Outcome.WINDOW_TIMEOUT -> {
                    if (!failureHandled) {
                        failureHandled = true
                        val code = when (outcome) {
                            ManualOpenRecovery.Outcome.GUEST_CRASHED -> "GUEST_CRASHED"
                            ManualOpenRecovery.Outcome.CRASH_FUSE_OPEN -> "CRASH_FUSE_OPEN"
                            else -> "WINDOW_TIMEOUT"
                        }
                        val failure = LaunchResult.Failed(
                            request.appId, code,
                            "手动打开已接受，但在 ${elapsed}ms 内未确认 guest 进程和窗口。请点击重试。",
                        )
                        // Decide with fresh evidence: a guest that came up
                        // after the crash evidence must not get a modal
                        // host dialog over it intercepting manual touch
                        // input, and a dialog must never be presented
                        // while the host is not the foreground window.
                        val now = manualEvidence(services, request.appId, logStart)
                        when (ManualOpenRecovery.dialogAction(now, hostVisible)) {
                            ManualOpenRecovery.DialogAction.DISMISS_ALIVE ->
                                OffscreenDiag.log("app", "stage=manual_failure_dialog action=skip_alive app=${request.appId} code=$code elapsedMs=$elapsed")
                            ManualOpenRecovery.DialogAction.DEFER -> {
                                pendingManualFailure = request to failure
                                OffscreenDiag.log("app", "stage=manual_failure_dialog action=defer app=${request.appId} code=$code elapsedMs=$elapsed")
                            }
                            ManualOpenRecovery.DialogAction.PRESENT -> {
                                presentManualFailure(request, failure)
                                OffscreenDiag.log("app", "stage=manual_failure_dialog action=present app=${request.appId} code=$code elapsedMs=$elapsed")
                            }
                        }
                    }
                    // Keep watching (bounded) after presenting/deferring:
                    // a guest that fronts later must get the dialog
                    // withdrawn (READY branch / onPause), not left above
                    // it eating touches for the rest of the session.
                    if (elapsed < ManualOpenRecovery.PROCESS_ALIVE_TIMEOUT_MS) {
                        delay = ManualOpenRecovery.nextPollDelay(delay)
                        mainHandler.postDelayed(::poll, delay)
                    }
                }
            }
        }
        mainHandler.postDelayed(::poll, delay)
    }

    private fun manualEvidence(services: AppServices, appId: AppId, logStart: Long): ManualOpenRecovery.Evidence {
        val status = engineFor(this).status(appId)
        val pkg = (status as? EngineStatus.Registered)?.entry?.installed?.identity?.packageName
        val log = runCatching {
            val file = File(filesDir, "logs/engine.log")
            val from = if (file.length() < logStart) 0L else logStart
            file.inputStream().use { input -> input.skip(from); String(input.readBytes(), Charsets.UTF_8) }
        }.getOrDefault("")
        val crashed = pkg != null && GuestCrashLog.findMainProcessCrash(log, pkg) != null
        val fuseOpen = pkg != null && log.lineSequence().any {
            it.contains("stage=crash_fuse_open") && it.contains("pkg=$pkg")
        }
        // Real evidence, split by strength: a resumed guest Activity in
        // the manual registry proves both; the bridge lifecycle snapshot
        // proves a live process, and display 0 proves its window is on
        // the physical screen. No window-focus requirement: a failure
        // dialog presented during a slow cold start steals focus, which
        // would keep the evidence from ever turning READY and leave the
        // dialog above the guest intercepting its touch input.
        val manualAlive = services.manualWindowAlive(appId)
        val bridge = runCatching { bcoreBridgeFor(this).guestManualEvidence(appId) }.getOrNull()
        val processAlive = manualAlive || bridge?.processAlive == true
        val windowVisible = manualAlive || bridge?.onDefaultDisplay == true
        return ManualOpenRecovery.Evidence(
            processAlive = processAlive,
            windowVisible = windowVisible,
            mainProcessCrash = crashed,
            crashFuseOpen = fuseOpen,
            // Host visibility controls presentation. It is deliberately not
            // treated as a guest failure because a foreground guest pauses
            // this Activity during a normal manual handoff.
            userLeft = false,
        )
    }

    private fun presentManualFailure(request: LaunchRequest, failure: LaunchResult.Failed) {
        presentedManualFailure = request to failure
        launchDialogRetry = {
            enqueueLaunch(AppServices.get(applicationContext), request, WeakReference(this))
        }
        launchDialogResult = failure
    }
}
