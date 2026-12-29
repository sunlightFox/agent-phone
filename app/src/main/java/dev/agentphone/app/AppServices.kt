package dev.agentphone.app

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Environment
import android.os.SystemClock
import android.view.ViewTreeObserver
import dev.agentphone.bridge.*
import dev.agentphone.catalog.*
import dev.agentphone.contracts.*
import dev.agentphone.engine.GuestWindowHooks
import dev.agentphone.engine.SingleAdapterEngine
import dev.agentphone.engine.api.*
import dev.agentphone.offscreen.*
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

internal object ManualOpenTimingStats {
    fun elapsedMs(startNs: Long?, endNs: Long?): Long? =
        if (startNs == null || endNs == null) null
        else TimeUnit.NANOSECONDS.toMillis((endNs - startNs).coerceAtLeast(0))
}

internal class AppServices private constructor(private val context: Context) {
    companion object {
        private var instance: AppServices? = null
        @Synchronized fun get(context: Context) = instance ?: AppServices(context.applicationContext).also { instance = it }
    }

    val catalog = CatalogBootstrap.create(context)
    private val engine by lazy { MainActivity.engineAdapterFor(context) }
    private val windows = ActivityWindowRegistry()
    internal val windowRegistry: ActivityWindowRegistry get() = windows
    private val manualWindows = ConcurrentHashMap<AppId, java.lang.ref.WeakReference<android.app.Activity>>()
    private data class ManualLaunchTiming(val routeEnteredNs: Long) {
        @Volatile var acceptedNs: Long? = null
    }
    private val manualLaunchTimings = ConcurrentHashMap<AppId, ManualLaunchTiming>()
    private val router = AndroidDesktopEntryRouter(
        findRecord = catalog.store::record,
        findState = catalog.store::state,
        engine = object : LaunchEngineGateway {
            override fun install(request: InstallRequest): InstallResult {
                val record = catalog.store.record(request.appId)
                    ?: return InstallResult.Rejected(InstallErrorCode.SOURCE_UNAVAILABLE, "目录条目 ${request.appId} 已失效，无法解析来源。请返回桌面重试，必要时重新装入应用。")
                return registerSource(request, record, restore = true)
            }
            override fun open(appId: AppId, mode: OpenMode, displayLease: DisplayLease?): OpenResult {
                if (displayLease != null) {
                    val current = sessions.currentSession()
                    if (current?.state != SessionState.STARTING || current.appId != appId ||
                        current.lease.epoch != displayLease.leaseEpoch || manualWindows[appId]?.get() != null
                    ) return OpenResult.Failed(appId, InstallErrorCode.UNSUPPORTED_MODE, "离屏租约已撤销")
                }
                return engine.open(appId, mode, displayLease)
            }
            override fun status(appId: AppId) = engine.status(appId)
        },
        isFile = { File(it).isFile && File(it).canRead() },
        localRuntime = LocalRuntimeGateway { id ->
            try {
                AndroidDshSessions.get(context).start()
                context.startActivity(Intent(context, DshWebActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                LaunchResult.Accepted(id, LaunchPath.LOCAL_RUNTIME)
            } catch (e: Exception) {
                LaunchResult.Failed(id, "HOST_OPEN_FAILED", "无法打开本地运行时窗口：${e.message ?: e.javaClass.name}")
            }
        },
    )
    // Offscreen control runs in the guest process: the probe polls the
    // guest Binder endpoint for window proof, and the session manager
    // forwards inspect/click/input through that channel.
    private val guestProbe = BinderWindowProbe(
        binderProvider = { id -> MainActivity.bcoreBridgeFor(context).guestUiBinder(id) },
        filesDir = context.filesDir,
        sessionProvider = { sessions.currentSession() },
        onChannel = { channel -> sessions.attachGuestUiChannel(channel) },
        backgroundGuest = { id -> MainActivity.bcoreBridgeFor(context).moveGuestTaskToBack(id) },
        // Crash fast-fail filters engine.log by exact guest package.
        packageNameProvider = { id -> catalog.store.record(id)?.packageName },
        guestOnDefaultDisplay = { id -> MainActivity.bcoreBridgeFor(context).guestOnDefaultDisplay(id) },
        restoreOffscreen = { id, lease, display ->
            MainActivity.bcoreBridgeFor(context).restoreGuestOffscreen(id, lease.sessionId.value, lease.epoch, display)
        },
        revealForeground = { id -> MainActivity.bcoreBridgeFor(context).revealGuestForeground(id) },
    )
    val sessions: AndroidOffscreenSessionManager = AndroidOffscreenSessionManager(
        factory = DisplayBackendFactory {
            val metrics = context.resources.displayMetrics
            VirtualDisplayBackend(context, metrics.widthPixels, metrics.heightPixels, metrics.densityDpi)
        },
        launcher = GuestLauncher(::launch),
        windowProbe = guestProbe,
        supportsSecondaryDisplay = {
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_ACTIVITIES_ON_SECONDARY_DISPLAYS)
        },
    )
    val bridge: GuestBridge = sessions
    val catalogPort = object : AppCatalogPort {
        override fun listApps(timeoutMillis: Long) = PortResult(
            catalog.store.snapshot().entries.map { it.appId }.filterNot { it == BuiltInAppIds.DSH })
    }

    init {
        OffscreenDiag.init(context.filesDir)
        windows.onDetach = { }
        GuestWindowHooks.onGuestResumed = { id, activity, display ->
            val epoch = activity.intent.getLongExtra(GuestWindowHooks.EXTRA_LEASE_EPOCH, 0)
            if (epoch <= 0) {
                manualWindows[id] = java.lang.ref.WeakReference(activity)
                recordManualGuestResume(id, activity)
            } else if (display <= 0 || windows.registerForCurrentSession(id, activity, epoch) == null) {
                activity.finish()
            }
        }
        GuestWindowHooks.onGuestDestroyed = { id, activity, _ ->
            manualWindows.computeIfPresent(id) { _, ref -> ref.takeUnless { it.get() === activity } }
            manualLaunchTimings.remove(id)
            windows.unregister(activity)?.let { lease ->
                catalog.installExecutor.execute {
                    if (windows.activityFor(lease) == null) sessions.onTransportDied(lease)
                }
            }
        }
    }

    /** Real manual-window evidence: guest Activity resumed on host screen. */
    fun manualWindowAlive(appId: AppId): Boolean {
        val a = manualWindows[appId]?.get() ?: return false
        return !a.isFinishing && !a.isDestroyed
    }

    fun manualLaunch(request: LaunchRequest): LaunchResult {
        val timing = ManualLaunchTiming(SystemClock.elapsedRealtimeNanos())
        manualLaunchTimings[request.appId] = timing
        OffscreenDiag.log("app", "stage=manual_open_start app=${request.appId} clickTimestamp=unknown routeEntryUptimeMs=${SystemClock.elapsedRealtime()}")
        sessions.userTookOver(request.appId)
        val result = router.route(request)
        if (result is LaunchResult.Accepted) {
            val acceptedNs = SystemClock.elapsedRealtimeNanos()
            timing.acceptedNs = acceptedNs
            OffscreenDiag.log("app", "stage=manual_open_accepted app=${request.appId} path=${result.path}" +
                " clickToAcceptedMs=unknown routeEntryToAcceptedMs=${ManualOpenTimingStats.elapsedMs(timing.routeEnteredNs, acceptedNs)}")
        } else {
            manualLaunchTimings.remove(request.appId, timing)
            OffscreenDiag.log("app", "stage=manual_open_accepted app=${request.appId} accepted=false result=${result.javaClass.simpleName} clickToAcceptedMs=unknown")
        }
        return result
    }

    private fun recordManualGuestResume(appId: AppId, activity: android.app.Activity) {
        val timing = manualLaunchTimings[appId]
        val resumedNs = SystemClock.elapsedRealtimeNanos()
        val acceptedNs = timing?.acceptedNs
        OffscreenDiag.log("app", "stage=manual_guest_resumed app=${appId}" +
            " clickToResumeMs=unknown routeEntryToResumeMs=${ManualOpenTimingStats.elapsedMs(timing?.routeEnteredNs, resumedNs) ?: "unknown"}" +
            " acceptedToResumeMs=${ManualOpenTimingStats.elapsedMs(acceptedNs, resumedNs) ?: "unknown"}")
        val decor = activity.window?.decorView ?: run {
            OffscreenDiag.log("app", "stage=manual_first_predraw app=${appId} clickToFirstDrawMs=unknown routeEntryToFirstDrawMs=unknown reason=decor_unavailable")
            if (timing != null) manualLaunchTimings.remove(appId, timing)
            return
        }
        val observer = decor.viewTreeObserver
        if (!observer.isAlive) {
            OffscreenDiag.log("app", "stage=manual_first_predraw app=${appId} clickToFirstDrawMs=unknown routeEntryToFirstDrawMs=unknown reason=observer_unavailable")
            if (timing != null) manualLaunchTimings.remove(appId, timing)
            return
        }
        lateinit var listener: ViewTreeObserver.OnPreDrawListener
        listener = ViewTreeObserver.OnPreDrawListener {
            val firstDrawNs = SystemClock.elapsedRealtimeNanos()
            runCatching { decor.viewTreeObserver.removeOnPreDrawListener(listener) }
            OffscreenDiag.log("app", "stage=manual_first_predraw app=${appId}" +
                " clickToFirstDrawMs=unknown routeEntryToFirstDrawMs=${ManualOpenTimingStats.elapsedMs(timing?.routeEnteredNs, firstDrawNs) ?: "unknown"}" +
                " acceptedToFirstDrawMs=${ManualOpenTimingStats.elapsedMs(acceptedNs, firstDrawNs) ?: "unknown"}")
            if (timing != null) manualLaunchTimings.remove(appId, timing)
            true
        }
        observer.addOnPreDrawListener(listener)
    }

    private fun launch(id: AppId, lease: SessionLease, displayId: Int): PortResult<Unit> {
        if (manualWindows[id]?.get() != null) return PortResult(code = ErrorCode.USER_ACTIVE, message = "手动窗口正在使用")
        if (sessions.currentSession()?.lease != lease) return PortResult(code = ErrorCode.SESSION_EXPIRED)
        return when (val result = router.openAgent(id, displayId, lease.epoch, lease.sessionId.value)) {
            is LaunchResult.Accepted -> PortResult(Unit)
            is LaunchResult.NotReady -> PortResult(code = ErrorCode.NOT_READY, message = result.reason)
            is LaunchResult.Unsupported -> PortResult(code = ErrorCode.UNSUPPORTED_SEMANTICS, message = result.reason)
            is LaunchResult.Failed -> PortResult(code = when (result.code) {
                "ENGINE_UNAVAILABLE" -> ErrorCode.ENGINE_UNAVAILABLE
                "UNSUPPORTED_MODE" -> ErrorCode.DISPLAY_REJECTED
                else -> ErrorCode.NOT_READY
            }, message = "[${result.code}] ${result.message}")
        }
    }

    val installs by lazy {
        InstallCoordinator(catalog.host, catalog.host, EngineInstaller(::install),
            AndroidMarketDriver(sessions, bridge), PollingDownloadTakeover(::downloadRoots, catalog.host),
            catalog.store, catalog.persistence, File(context.filesDir, "install-staging"), catalog.installExecutor)
    }

    private fun install(record: CatalogRecord): EngineBinding {
        if (sessions.currentSession()?.appId == record.appId || manualWindows[record.appId]?.get() != null) throw InstallFailure("USER_ACTIVE", "请先关闭正在使用的应用")
        val request = when (record.source) {
            BootstrapSource.HOST_REFERENCE -> InstallRequest.HostReference(requireNotNull(record.packageName), record.appId)
            BootstrapSource.OFFICIAL_DOWNLOAD ->
                InstallRequest.ImportedFiles(record.appId, listOf(requireNotNull(record.baseApkPath)) + record.splitApkPaths)
            else -> throw InstallFailure("SOURCE_UNAVAILABLE", "应用 ${record.displayName}（${record.appId}）来源 ${record.source.name} 不支持引擎登记，包名=${record.packageName ?: "无"}，APK 路径=${record.baseApkPath ?: "无"}。请重新装入可支持的来源。")
        }
        return when (val result = registerSource(request, record, restore = false)) {
            is InstallResult.Rejected -> throw InstallFailure(result.code.name, result.message)
            is InstallResult.NeedsUser -> throw InstallFailure(result.code.name, result.message, needsUser = true)
            is InstallResult.Installed -> with(result.installedPackage) {
                EngineBinding(dataSpaceId, generation, base.path, base.abi, installedAtEpochMs)
            }
        }
    }

    private fun registerSource(request: InstallRequest, record: CatalogRecord, restore: Boolean): InstallResult {
        val binding = record.binding
        if (restore && !record.ready) return InstallResult.Rejected(InstallErrorCode.SOURCE_UNAVAILABLE, "应用 ${record.displayName}（${record.appId}）尚未就绪，阶段状态不可用于引擎登记。请检查桌面错误详情并点重试。")
        if (restore && binding != null && request is InstallRequest.ImportedFiles) {
            // The engine registry is process-local. Rebind its original read-only generation on restart.
            val file = File(binding.basePath)
            val hash = record.apkSha256
            if (!file.isFile || file.canWrite() || hash == null || Sha256.hex(file) != hash) {
                return InstallResult.Rejected(InstallErrorCode.SOURCE_UNAVAILABLE, "应用 ${record.packageName} 的引擎 APK 路径 ${file.absolutePath} 缺失、可写或 SHA-256 与目录记录不符（期望 ${hash ?: "无"}）。请点重试重新装入。")
            }
            val identity = PackageIdentity(requireNotNull(record.packageName), requireNotNull(record.versionCode),
                record.versionName, setOf(requireNotNull(record.signerSha256)))
            return engine.register(InstalledPackage(record.appId, identity,
                ApkArtifact(ApkRole.BASE, null, file.path, file.length(), hash, binding.abi), emptyList(),
                PackageSource.IMPORTED_FILES, binding.generation, binding.installedAtEpochMs, binding.dataSpaceId))
        }
        return engine.install(request, restoredDataSpaceId = binding?.dataSpaceId,
            minimumGeneration = (binding?.generation ?: 0) + 1) { candidate ->
            val identity = candidate.identity
            when {
                identity.packageName != record.packageName || identity.versionCode != record.versionCode ->
                    InstallResult.Rejected(InstallErrorCode.SOURCE_UNAVAILABLE, "装入时来源 APK ${record.baseApkPath ?: record.packageName ?: "无"} 的包名或版本发生变化（期望 ${record.packageName}/${record.versionCode}，实际 ${identity.packageName}/${identity.versionCode}）。请重新装入来源。")
                record.signerSha256 != null && identity.signingCertSha256 != setOf(record.signerSha256) ->
                    InstallResult.Rejected(InstallErrorCode.SIGNING_MISMATCH, "装入时签名发生变化")
                record.apkSha256 != null && candidate.base.sha256 != record.apkSha256 ->
                    InstallResult.Rejected(InstallErrorCode.SOURCE_UNAVAILABLE, "下载来源 APK ${record.baseApkPath ?: "无"} 的摘要在装入期间发生变化（期望 ${record.apkSha256}，实际 ${candidate.base.sha256}）。请点重试重新下载。")
                else -> null
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun downloadRoots(): List<File> = buildList {
        val id = BuiltInApps.QQ_DOWNLOADER.appId
        val installed = (engine.status(id) as? EngineStatus.Registered)?.entry?.installed
        if (installed != null) {
            val root = context.filesDir.toPath()
            val paths = DataSpaceLayout.paths(root, id, installed.dataSpaceId)
            add(root.resolve(paths.files).resolve("downloads").toFile())
            add(root.resolve(paths.external).resolve(Environment.DIRECTORY_DOWNLOADS).toFile())
        }
        add(File(context.filesDir, "downloads"))
        val external = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        if (external.canRead()) add(external)
    }

    fun retry(id: AppId) {
        if (BuiltInApps.all.any { it.appId == id }) catalog.coordinator.retry(id)
        else catalog.store.record(id)?.let { installs.install(UUID.randomUUID().toString(), it.displayName, it.packageName) }
    }
}
