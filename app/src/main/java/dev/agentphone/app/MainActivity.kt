package dev.agentphone.app

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.agentphone.app.theme.AgentPhoneTheme
import dev.agentphone.catalog.CatalogBootstrap
import dev.agentphone.contracts.AppId
import dev.agentphone.contracts.LaunchRequest
import dev.agentphone.contracts.LaunchResult
import dev.agentphone.desktop.DesktopScreen
import dev.agentphone.desktop.rememberHostAppearance
import dev.agentphone.engine.SingleAdapterEngine
import dev.agentphone.engine.api.InstallRequest
import dev.agentphone.engine.api.OpenMode
import java.io.File
import java.lang.ref.WeakReference
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {
    companion object {
        private var catalogInstance: CatalogBootstrap? = null
        private var routerInstance: AndroidDesktopEntryRouter? = null

        // 进程内共用一个队列，Activity 重建也不会让装入和打开并行执行。
        private val launchExecutor by lazy { Executors.newSingleThreadExecutor() }
        private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
        private val pendingLaunches = mutableSetOf<AppId>() // 只在主线程访问。

        @Synchronized
        internal fun catalogFor(applicationContext: Context): CatalogBootstrap =
            catalogInstance ?: CatalogBootstrap.create(applicationContext).also {
                it.coordinator.start()
                catalogInstance = it
            }

        @Synchronized
        private fun routerFor(applicationContext: Context, catalog: CatalogBootstrap): AndroidDesktopEntryRouter =
            routerInstance ?: run {
                // 首次点击才创建路由，来源可用时才在工作线程创建引擎。初始化异常也由路由报告。
                val adapter by lazy { SingleAdapterEngine(applicationContext) }
                AndroidDesktopEntryRouter(
                    findRecord = catalog.store::record,
                    findState = catalog.store::state,
                    engine = object : LaunchEngineGateway {
                        override fun install(request: InstallRequest) = adapter.install(request)
                        override fun open(appId: AppId, mode: OpenMode) = adapter.open(appId, mode)
                        override fun status(appId: AppId) = adapter.status(appId)
                    },
                    isFile = { path -> File(path).isFile },
                    localRuntime = LocalRuntimeGateway { appId ->
                        // 路由在工作线程，用 application Context 交给系统创建普通 Activity。
                        try {
                            AndroidDshSessions.get(applicationContext).start()
                            applicationContext.startActivity(Intent(applicationContext, DshWebActivity::class.java)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            LaunchResult.Accepted(appId)
                        } catch (_: Exception) {
                            LaunchResult.Failed(appId, "HOST_OPEN_FAILED", "无法打开本地运行时窗口")
                        }
                    },
                ).also { routerInstance = it }
            }

        private fun enqueueLaunch(
            applicationContext: Context,
            catalog: CatalogBootstrap,
            request: LaunchRequest,
            activity: WeakReference<MainActivity>,
        ) {
            // 同一应用排队或启动中时忽略连点；不同应用按点击顺序处理。
            if (!pendingLaunches.add(request.appId)) return
            launchExecutor.execute {
                val result = routerFor(applicationContext, catalog).route(request)
                mainHandler.post {
                    pendingLaunches.remove(request.appId)
                    activity.get()?.showLaunchResult(catalog, result)
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER)
        val appContext = applicationContext
        val catalog = catalogFor(appContext)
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
                    onLaunch = { request -> enqueueLaunch(appContext, catalog, request, WeakReference(this)) },
                    onRetry = { request -> catalog.coordinator.retry(request.appId) },
                )
            }
        }
    }

    private fun showLaunchResult(catalog: CatalogBootstrap, result: LaunchResult) {
        if (isFinishing || isDestroyed) return
        val reason = when (result) {
            is LaunchResult.Accepted -> return
            is LaunchResult.Failed -> "[${result.code}] ${result.message}"
            is LaunchResult.NotReady -> result.reason
            is LaunchResult.Unsupported -> result.reason
        }
        val name = catalog.store.snapshot().entries.firstOrNull { it.appId == result.appId }?.displayName
            ?: result.appId.value
        Toast.makeText(this, "$name：$reason", Toast.LENGTH_LONG).show()
    }
}
