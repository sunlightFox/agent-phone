package dev.agentphone.engine.blackbox

import android.content.Context
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import dev.agentphone.contracts.AppId
import dev.agentphone.engine.api.EngineCapabilities
import dev.agentphone.engine.api.EngineResult
import dev.agentphone.engine.api.InstallErrorCode
import dev.agentphone.engine.api.InstalledPackage
import dev.agentphone.engine.api.OpenMode
import dev.agentphone.engine.api.OpenResult
import dev.agentphone.engine.api.PackageSource
import top.niunaijun.blackbox.BcoreRuntime
import top.niunaijun.blackbox.BcoreDiagnostics
import top.niunaijun.blackbox.EngineDiag
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackbox.proxy.ProxyManifest
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap

/** One bridge per host process. The app creates it lazily on the shared engine path. */
class BcoreBridge(context: Context) : BlackBoxBridge {
    private val app = context.applicationContext ?: context
    private val owners by lazy { app.getSharedPreferences("bcore.bindings", Context.MODE_PRIVATE) }
    private val packages = ConcurrentHashMap<AppId, InstalledPackage>()

    @Volatile private var failure = "Bcore prewarm pending"

    override fun unavailableReason() = failure
    override fun slotPlan() = ProxySlotPlan(ProxyManifest.FREE_COUNT, ":p")

    // Never do JNI loading or provider startup on the desktop thread. Only an actual
    // engine operation on a worker needs to wait for the first bootstrap.
    private val ready = CompletableFuture.supplyAsync {
        val start = SystemClock.elapsedRealtime()
        runCatching {
            val core = bootstrapWithBoundedRetry()
            checkNotNull(BlackBoxCore.getBPackageManager().service) { "Bcore package service unavailable" }
            checkNotNull(BlackBoxCore.getBActivityManager().service) { "Bcore activity service unavailable" }
            core
        }.onFailure {
            failure = if (it is UnsatisfiedLinkError) {
                "Bcore JNI unavailable (libblackbox.so): ${BcoreDiagnostics.causeChain(it)}"
            } else {
                val runtimeReason = BcoreRuntime.failureReason()
                if (runtimeReason.startsWith("Bcore initialization failed")) runtimeReason
                else "Bcore initialization failed: ${BcoreDiagnostics.causeChain(it)}"
            }
            Log.e(TAG, failure, it)
        }.also {
            Log.i(TAG, "prewarmMs=${SystemClock.elapsedRealtime() - start} ready=${it.isSuccess}")
        }.getOrNull()
    }

    override fun isAvailable(): Boolean {
        if (!ready.isDone && Looper.myLooper() == Looper.getMainLooper()) return false
        return runCatching { ready.join() != null }.getOrElse {
            failure = "Bcore initialization failed: ${BcoreDiagnostics.causeChain(it)}"
            Log.e(TAG, failure, it)
            false
        }
    }

    override fun bridgeCapabilities() = EngineCapabilities(
        supportsHostReference = true,
        supportsSplit = true, // installed host clusters only, see install()
        supportsOffscreen = true, // explicit private display launch, not window readiness
        supportsMultiProcess = true, // Bcore maps guest process names onto :p0..:p49.
        upstreamName = "NewBlackbox",
        upstreamRevision = "89b5983",
        verifiedOnDevice = false,
    )

    // Bcore stores code by package, with data under virtual user 0. Keep a durable
    // one-to-one claim so another appId cannot overwrite or revoke an existing guest.
    @Synchronized
    override fun install(installed: InstalledPackage): EngineResult {
        val core = ready.join() ?: return unavailable()
        val pkg = installed.identity.packageName
        val id = installed.appId.value
        val owner = "${id.length}:$id${installed.dataSpaceId}"
        val existing = owners.getString("owner/$pkg", null)
        if ((existing != null && existing != owner) || owners.getString("package/$id", pkg) != pkg) {
            return EngineResult.Failed(InstallErrorCode.INVALID_PACKAGE, "Bcore package or instance already bound")
        }
        val source = installed.source
        if (source == PackageSource.IMPORTED_FILES && installed.splits.isNotEmpty()) {
            return EngineResult.Failed(InstallErrorCode.INVALID_PACKAGE, "Bcore file import requires a standalone APK")
        }
        if (source == PackageSource.IMPORTED_FILES &&
            app.packageManager.getPackageArchiveInfo(installed.base.path, 0)?.packageName != pkg
        ) {
            return EngineResult.Failed(InstallErrorCode.INVALID_PACKAGE, "Imported APK identity changed")
        }
        if (source == PackageSource.HOST_REFERENCE) {
            val info = app.packageManager.getApplicationInfo(pkg, 0)
            if (!matchesHostPaths(installed, info.sourceDir, info.splitSourceDirs.orEmpty().toList())) {
                return EngineResult.Failed(InstallErrorCode.SOURCE_UNAVAILABLE, "Host APK paths changed")
            }
        }
        val service = BlackBoxCore.getBPackageManager().service ?: return unavailable()
        if (existing == null && service.isInstalled(pkg, USER)) {
            return EngineResult.Failed(InstallErrorCode.INVALID_PACKAGE, "Unclaimed Bcore package")
        }
        if (existing == null && !owners.edit().putString("owner/$pkg", owner)
                .putString("package/$id", pkg).commit()) {
            return EngineResult.Failed(InstallErrorCode.IO_FAILURE, "Could not persist Bcore owner")
        }
        val start = SystemClock.elapsedRealtime()
        try {
            val result = when (source) {
                PackageSource.HOST_REFERENCE -> core.installPackageAsUser(pkg, USER)
                PackageSource.IMPORTED_FILES -> core.installPackageAsUser(File(installed.base.path), USER)
            }
            if (result == null || !result.success || result.packageName != pkg || !service.isInstalled(pkg, USER)) {
                return EngineResult.Failed(InstallErrorCode.INVALID_PACKAGE, result?.msg ?: "Bcore install rejected")
            }
            packages[installed.appId] = installed
            EngineDiag.log("bridge", "install ok pkg=$pkg source=$source splits=${installed.splits.size}")
            return EngineResult.Completed
        } finally {
            if (existing == null && packages[installed.appId] == null && !service.isInstalled(pkg, USER)) {
                release(pkg, id)
            }
            Log.i(TAG, "installMs=${SystemClock.elapsedRealtime() - start} source=$source")
        }
    }

    override fun launch(appId: AppId, mode: OpenMode, displayId: Int?): OpenResult {
        val installed = packages[appId]
            ?: return OpenResult.Failed(appId, InstallErrorCode.NOT_REGISTERED, "Missing Bcore binding")
        if (!validLaunchDisplay(mode, displayId)) {
            return OpenResult.Failed(appId, InstallErrorCode.UNSUPPORTED_MODE, "Invalid Bcore display")
        }
        val pkg = installed.identity.packageName
        val start = SystemClock.elapsedRealtime()
        val stage = ready.join()?.launchApkStage(pkg, USER, displayId) ?: "engine_unavailable"
        Log.i(TAG, "launchMs=${SystemClock.elapsedRealtime() - start} mode=$mode display=$displayId stage=$stage")
        EngineDiag.log("bridge", "launch pkg=$pkg mode=$mode display=$displayId stage=$stage")
        if (stage.startsWith("ok")) return OpenResult.Accepted(appId, installed.generation, displayId)
        return OpenResult.Failed(appId, InstallErrorCode.IO_FAILURE,
            "Bcore guest launch failed [stage=$stage] pkg=$pkg display=$displayId，诊断日志 logs/engine.log")
    }

    override fun stop(appId: AppId) = stopGuest(appId, remove = false)

    @Synchronized
    override fun revoke(appId: AppId) = stopGuest(appId, remove = true)

    private fun stopGuest(appId: AppId, remove: Boolean): EngineResult {
        val installed = packages[appId]
            ?: return EngineResult.Failed(InstallErrorCode.NOT_REGISTERED, "Missing Bcore binding")
        val pkg = installed.identity.packageName
        // Use the actual Binder. The upstream convenience methods swallow RemoteException.
        val service = BlackBoxCore.getBPackageManager().service ?: return unavailable()
        service.stopPackage(pkg, USER)
        if (remove) {
            service.uninstallPackageAsUser(pkg, USER)
            if (service.isInstalled(pkg, USER) || !release(pkg, appId.value)) {
                return EngineResult.Failed(InstallErrorCode.IO_FAILURE, "Bcore revoke incomplete")
            }
            packages.remove(appId)
        }
        return EngineResult.Completed
    }

    internal fun guestActivity(appId: AppId): Bundle? {
        val pkg = packages[appId]?.identity?.packageName ?: return null
        return BlackBoxCore.getBActivityManager().service?.guestActivity(pkg, USER)
    }

    private fun release(pkg: String, id: String) =
        owners.edit().remove("owner/$pkg").remove("package/$id").commit()

    private fun unavailable() =
        EngineResult.Failed(InstallErrorCode.ENGINE_UNAVAILABLE, failure)

    private fun bootstrapWithBoundedRetry(): BlackBoxCore {
        var last: Throwable? = null
        repeat(2) { attempt ->
            try {
                return BcoreRuntime.require(app)
            } catch (error: Throwable) {
                last = error
                if (attempt == 0 && BcoreRuntime.canRetry()) {
                    Log.w(TAG, "Bcore bootstrap retry after: ${BcoreDiagnostics.causeChain(error)}", error)
                } else {
                    throw error
                }
            }
        }
        throw last ?: IllegalStateException("Bcore initialization failed")
    }

    private companion object {
        const val USER = 0
        const val TAG = "AgentPhoneBcore"
    }
}

internal fun validLaunchDisplay(mode: OpenMode, displayId: Int?): Boolean = when (mode) {
    OpenMode.MANUAL_FOREGROUND -> displayId == null
    OpenMode.AGENT_OFFSCREEN -> displayId != null && displayId > 0
}

internal fun matchesHostPaths(installed: InstalledPackage, base: String?, splits: List<String>) =
    installed.base.path == base && installed.splits.size == splits.size &&
        installed.splits.map { it.path }.toSet() == splits.toSet()
