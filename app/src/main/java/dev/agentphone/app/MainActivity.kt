package dev.agentphone.app

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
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
import java.lang.ref.WeakReference
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {
    private var launchDialogResult by mutableStateOf<LaunchResult?>(null)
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
                    activity.get()?.showLaunchResult(result)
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
                    LaunchResultDialog(diagnostic) { launchDialogResult = null }
                }
            }
        }
    }

    private fun showLaunchResult(result: LaunchResult) {
        if (isFinishing || isDestroyed) return
        launchDialogResult = result
    }
}
