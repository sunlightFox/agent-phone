package dev.agentphone.engine.blackbox

import android.content.Context
import android.os.Bundle
import android.os.DeadObjectException
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import dev.agentphone.contracts.AppId
import dev.agentphone.engine.api.EngineCapabilities
import dev.agentphone.engine.api.EngineResult
import dev.agentphone.engine.api.InstallErrorCode
import dev.agentphone.engine.api.InstalledPackage
import dev.agentphone.engine.api.DisplayLease
import dev.agentphone.engine.api.OpenMode
import dev.agentphone.engine.api.OpenResult
import dev.agentphone.engine.api.PackageSource
import top.niunaijun.blackbox.BcoreRuntime
import top.niunaijun.blackbox.BcoreDiagnostics
import top.niunaijun.blackbox.ColdStartProbe
import top.niunaijun.blackbox.EngineDiag
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackbox.proxy.ProxyManifest
import top.niunaijun.blackbox.fake.service.OffscreenDisplay
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap

/** One bridge per host process. The app creates it lazily on the shared engine path. */
class BcoreBridge(context: Context) : BlackBoxBridge {
    private val app = context.applicationContext ?: context
    private val owners by lazy { app.getSharedPreferences("bcore.bindings", Context.MODE_PRIVATE) }
    private val packages = ConcurrentHashMap<AppId, InstalledPackage>()

    @Volatile private var failure = "Bcore prewarm pending"

    /**
     * Run a :black service call; on DeadObject (server frozen by the cached
     * freezer or restarted) evict both manager caches so the next service
     * fetch rebinds through the bind provider, which wakes :black, then
     * retry once. Without this every later open fails the same way.
     */
    private fun <T> withRebindRetry(what: String, block: () -> T): T {
        return try {
            block()
        } catch (e: DeadObjectException) {
            EngineDiag.log("bridge", "stage=rebind_retry what=$what cause=${e.message}")
            BlackBoxCore.getBActivityManager().clearServiceCache()
            BlackBoxCore.getBPackageManager().clearServiceCache()
            block()
        }
    }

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
        var existing = owners.getString("owner/$pkg", null)
        val packageForId = owners.getString("package/$id", null)
        if (packageForId != null && packageForId != pkg) {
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
        // Residual-binding self-heal: the catalog registration can be lost
        // (data cleared, older build) while Bcore still holds the package
        // and/or the owner record points at a previous data space. That
        // used to reject every reinstall as "already bound" forever.
        // Claim the binding for this install instead: identity is still
        // verified below (version/fingerprint/host paths) before reuse,
        // and a mismatched package goes through a real reinstall.
        val bcoreInstalled = service.isInstalled(pkg, USER)
        when (bindingDecision(existing, owner, bcoreInstalled)) {
            BindingDecision.CLAIM -> {
                EngineDiag.log("bridge", "install stage=claim_residual pkg=$pkg" +
                    " previousOwner=${existing?.let { parseOwnerAppId(it) }} bcoreInstalled=$bcoreInstalled")
                if (!owners.edit().putString("owner/$pkg", owner)
                        .putString("package/$id", pkg).commit()) {
                    return EngineResult.Failed(InstallErrorCode.IO_FAILURE, "Could not persist Bcore owner")
                }
                existing = owner
            }
            BindingDecision.PROCEED -> Unit
        }
        // Re-registering an unchanged package must not reinstall it: Bcore
        // install kills the running guest (install_replace), so every repeat
        // tap after a host-process restart used to fork a fresh guest pid.
        // The registry above this bridge is process-local; this check is what
        // makes re-registration after a restart reuse the live guest.
        val fingerprint = installFingerprint(installed)
        if (existing == owner && service.isInstalled(pkg, USER)) {
            val bcoreVersion = runCatching {
                service.getPackageInfo(pkg, 0, USER)?.longVersionCode
            }.getOrNull()
            val stored = owners.getString("fingerprint/$pkg", null)
            val legacyHostPaths = stored == null && source == PackageSource.HOST_REFERENCE &&
                runCatching {
                    val info = service.getApplicationInfo(pkg, 0, USER)
                    info != null && matchesHostPaths(
                        installed, info.sourceDir, info.splitSourceDirs.orEmpty().toList())
                }.getOrDefault(false)
            if (bcoreVersion == installed.identity.versionCode &&
                (stored == fingerprint || legacyHostPaths)
            ) {
                if (stored != fingerprint) {
                    owners.edit().putString("fingerprint/$pkg", fingerprint).commit()
                }
                packages[installed.appId] = installed
                EngineDiag.log("bridge",
                    "install stage=reuse pkg=$pkg source=$source version=${installed.identity.versionCode}")
                return EngineResult.Completed
            }
            EngineDiag.log("bridge", "install stage=reinstall pkg=$pkg source=$source " +
                "bcoreVersion=$bcoreVersion version=${installed.identity.versionCode} " +
                "fingerprintMatch=${stored == fingerprint}")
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
            owners.edit().putString("fingerprint/$pkg", fingerprint).commit()
            EngineDiag.log("bridge", "install ok pkg=$pkg source=$source splits=${installed.splits.size}")
            return EngineResult.Completed
        } finally {
            if (existing == null && packages[installed.appId] == null && !service.isInstalled(pkg, USER)) {
                release(pkg, id)
            }
            Log.i(TAG, "installMs=${SystemClock.elapsedRealtime() - start} source=$source")
        }
    }

    override fun launch(appId: AppId, mode: OpenMode, displayLease: DisplayLease?): OpenResult {
        val installed = packages[appId]
            ?: return OpenResult.Failed(appId, InstallErrorCode.NOT_REGISTERED, "Missing Bcore binding")
        if (!validLaunchDisplay(mode, displayLease)) {
            return OpenResult.Failed(appId, InstallErrorCode.UNSUPPORTED_MODE, "Invalid Bcore display")
        }
        val pkg = installed.identity.packageName
        val displayId = displayLease?.displayId
        // AK-1 S0: bridge entry is the earliest launch segment we own;
        // desktop click -> here is outside the engine. All stamps are
        // elapsedRealtime, comparable with guest-process segments.
        val probeLaunchStart = ColdStartProbe.now()
        ColdStartProbe.mark(pkg, "bridge_launch_entry", "mode=$mode display=$displayId")
        val core = ready.join()
            ?: return OpenResult.Failed(appId, InstallErrorCode.ENGINE_UNAVAILABLE, failure)
        ColdStartProbe.span(pkg, "bridge_ready_join", probeLaunchStart, "mode=$mode")
        // Offscreen route (old container): write the redirect config
        // BEFORE launch, launch on the default display, and let the
        // guest-process window proxy move the window to the VD. Never
        // launchDisplayId (SecurityException on real devices).
        val probeEvidenceStart = ColdStartProbe.now()
        val evidenceBefore = guestActivity(appId)
        ColdStartProbe.span(pkg, "bridge_evidence_query", probeEvidenceStart,
                "hadGuest=${evidenceBefore != null}")
        val appliedBefore = evidenceBefore?.getInt("appliedDisplayId", -1) ?: -1
        val hadConfig = OffscreenDisplay.entryFor(pkg) != null
        if (mode == OpenMode.AGENT_OFFSCREEN) {
            val lease = requireNotNull(displayLease)
            if (!OffscreenDisplay.writeConfig(app, pkg, lease.displayId, lease.leaseEpoch,
                    lease.sessionId ?: "probe-${lease.leaseEpoch}", appId.value)) {
                return OpenResult.Failed(appId, InstallErrorCode.IO_FAILURE,
                    "Bcore offscreen config write failed [stage=config_write] pkg=$pkg，诊断日志 logs/engine.log")
            }
        } else if (hadConfig) {
            // Manual takeover of an offscreen guest: clear redirect so
            // the recreated window lands back on the physical screen.
            OffscreenDisplay.clearConfig(app, pkg)
        }
        ColdStartProbe.span(pkg, "bridge_pre_launch", probeLaunchStart, "mode=$mode")
        val start = SystemClock.elapsedRealtime()
        val stage = withRebindRetry("launch") { core.launchApkStage(pkg, USER, displayId) }
        ColdStartProbe.span(pkg, "bridge_launch_stage", start,
                "mode=$mode display=$displayId stage=$stage")
        ColdStartProbe.span(pkg, "bridge_total", probeLaunchStart,
                "mode=$mode display=$displayId stage=$stage")
        Log.i(TAG, "launchMs=${SystemClock.elapsedRealtime() - start} mode=$mode display=$displayId stage=$stage")
        EngineDiag.log("bridge", "launch pkg=$pkg mode=$mode display=$displayId stage=$stage")
        if (!stage.startsWith("ok")) {
            if (mode == OpenMode.AGENT_OFFSCREEN) OffscreenDisplay.clearConfig(app, pkg)
            return OpenResult.Failed(appId,
                if (stage == "guest_crashed") InstallErrorCode.GUEST_CRASHED
                else InstallErrorCode.IO_FAILURE,
                "Bcore guest launch failed [stage=$stage] pkg=$pkg display=$displayId，诊断日志 logs/engine.log")
        }
        // MIGRATE: guest already running with its window on the other
        // display. Recreate asynchronously so the window re-adds under
        // the new config; readiness is polled by the session manager
        // (window declaration + VD frames), not by blocking here.
        val targetApplied = displayId ?: 0
        if (evidenceBefore != null && appliedBefore != targetApplied) {
            val recreated = runCatching {
                withRebindRetry("migrate_recreate") {
                    BlackBoxCore.getBActivityManager().service?.recreateGuest(pkg, USER) == true
                }
            }.getOrDefault(false)
            EngineDiag.log("offscreen", "stage=migrate_recreate pkg=$pkg mode=$mode" +
                " appliedBefore=$appliedBefore target=$targetApplied recreated=$recreated")
        }
        return OpenResult.Accepted(appId, installed.generation, displayId)
    }

    override fun stop(appId: AppId) = stopGuest(appId, remove = false)

    @Synchronized
    override fun revoke(appId: AppId) = stopGuest(appId, remove = true)

    private fun stopGuest(appId: AppId, remove: Boolean): EngineResult {
        val installed = packages[appId]
            ?: return EngineResult.Failed(InstallErrorCode.NOT_REGISTERED, "Missing Bcore binding")
        val pkg = installed.identity.packageName
        // Use the actual Binder. The upstream convenience methods swallow RemoteException.
        OffscreenDisplay.clearConfig(app, pkg)
        return withRebindRetry("stop") {
            val service = BlackBoxCore.getBPackageManager().service ?: return@withRebindRetry unavailable()
            service.stopPackage(pkg, USER)
            if (remove) {
                service.uninstallPackageAsUser(pkg, USER)
                if (service.isInstalled(pkg, USER) || !release(pkg, appId.value)) {
                    return@withRebindRetry EngineResult.Failed(
                        InstallErrorCode.IO_FAILURE, "Bcore revoke incomplete")
                }
                packages.remove(appId)
            }
            EngineResult.Completed
        }
    }

    internal fun guestActivity(appId: AppId): Bundle? {
        val pkg = packages[appId]?.identity?.packageName ?: return null
        return withRebindRetry("guest_activity") {
            BlackBoxCore.getBActivityManager().service?.guestActivity(pkg, USER)
        }
    }

    /**
     * Requests a snapshot from the actual guest process. The conversion keeps
     * Bundle values structured for the probe JSONL writer and never falls back
     * to a host snapshot when the guest is unavailable.
     */
    fun guestSignalSnapshot(appId: AppId, endpointUrls: List<String>): Map<String, Any?>? {
        val pkg = packages[appId]?.identity?.packageName ?: return null
        val service = BlackBoxCore.getBActivityManager().service ?: return null
        val bundle = runCatching {
            withRebindRetry("guest_signal") {
                BlackBoxCore.getBActivityManager().service
                    ?.guestSignalSnapshot(pkg, USER, endpointUrls.joinToString(","))
            }
        }.getOrNull() ?: return null
        return bundleToMap(bundle)
    }

    private fun bundleToMap(bundle: Bundle): Map<String, Any?> = bundle.keySet().associateWith { key ->
        when (val value = bundle.get(key)) {
            is Bundle -> bundleToMap(value)
            is ArrayList<*> -> value.map { item -> if (item is Bundle) bundleToMap(item) else item }
            is android.os.Parcelable -> value.toString()
            else -> value
        }
    }

    /** Lifecycle evidence for the manual-open watcher, split by strength. */
    data class GuestManualEvidence(val processAlive: Boolean, val onDefaultDisplay: Boolean)

    /**
     * Manual-open evidence without a window-focus requirement. The
     * guestActivity snapshot exists only while a guest Activity is
     * resumed, so its presence proves a live process; displayId==0
     * proves its window is on the physical screen. Requiring focus
     * here is self-defeating: a host failure dialog presented during a
     * slow cold start steals focus, the evidence then never turns
     * READY, and the dialog is never withdrawn from above the guest.
     * Null means unknown (no package/service), not dead.
     */
    fun guestManualEvidence(appId: AppId): GuestManualEvidence? {
        val pkg = packages[appId]?.identity?.packageName ?: return null
        return try {
            val service = BlackBoxCore.getBActivityManager().service ?: return null
            val info = service.guestActivity(pkg, USER)
                ?: return GuestManualEvidence(processAlive = false, onDefaultDisplay = false)
            GuestManualEvidence(
                processAlive = true,
                onDefaultDisplay = info.getInt("displayId", -1) == 0,
            )
        } catch (_: Throwable) { null }
    }

    /** True only when lifecycle evidence says the guest currently owns a physical display-0 window. */
    fun guestOnDefaultDisplay(appId: AppId): Boolean? {
        val pkg = packages[appId]?.identity?.packageName ?: return null
        return try {
            val service = BlackBoxCore.getBActivityManager().service ?: return null
            val info = service.guestActivity(pkg, USER) ?: return false
            info.getInt("displayId", -1) == 0 && info.getBoolean("windowFocused", false)
        } catch (_: Throwable) { null }
    }

    /** Guest-process offscreen control binder (null until guest registers). */
    fun guestUiBinder(appId: AppId): android.os.IBinder? {
        val pkg = packages[appId]?.identity?.packageName ?: return null
        return runCatching {
            withRebindRetry("guest_ui_binder") {
                BlackBoxCore.getBActivityManager().service?.guestUiBinder(pkg, USER)
            }
        }.getOrNull()
    }

    /** Restore the user's screen after offscreen launch (shortest flash). */
    fun moveGuestTaskToBack(appId: AppId): Boolean {
        val pkg = packages[appId]?.identity?.packageName ?: return false
        val ok = runCatching {
            withRebindRetry("move_task_to_back") {
                BlackBoxCore.getBActivityManager().service?.moveGuestTaskToBack(pkg, USER) == true
            }
        }.getOrDefault(false)
        EngineDiag.log("offscreen", "stage=move_task_to_back pkg=$pkg ok=$ok")
        return ok
    }

    /** Reconfigure the existing guest task onto its leased VD without launching it to the foreground. */
    fun restoreGuestOffscreen(appId: AppId, sessionId: String, epoch: Long, displayId: Int): Boolean {
        val installed = packages[appId] ?: return false
        if (displayId <= 0) return false
        val pkg = installed.identity.packageName
        if (sessionId.isBlank() || epoch <= 0) return false
        if (!OffscreenDisplay.writeConfig(app, pkg, displayId, epoch, sessionId, appId.value)) {
            EngineDiag.log("offscreen", "stage=resume_config_failed app=$appId epoch=$epoch display=$displayId")
            return false
        }
        val recreated = runCatching {
            withRebindRetry("recreate") {
                BlackBoxCore.getBActivityManager().service?.recreateGuest(pkg, USER) == true
            }
        }.getOrDefault(false)
        EngineDiag.log("offscreen", "stage=resume_recreate app=$appId pkg=$pkg epoch=$epoch" +
            " display=$displayId recreated=$recreated foreground=false")
        return recreated
    }

    /** Migrate a guest selected directly from recents/notification onto the physical display. */
    fun revealGuestForeground(appId: AppId): Boolean {
        val installed = packages[appId] ?: return false
        val pkg = installed.identity.packageName
        val cleared = OffscreenDisplay.clearConfig(app, pkg)
        if (!cleared) return false
        val recreated = runCatching {
            withRebindRetry("recreate") {
                BlackBoxCore.getBActivityManager().service?.recreateGuest(pkg, USER) == true
            }
        }.getOrDefault(false)
        EngineDiag.log("offscreen", "stage=takeover_reveal app=$appId pkg=$pkg configCleared=$cleared recreated=$recreated")
        return recreated
    }

    private fun release(pkg: String, id: String) =
        owners.edit().remove("owner/$pkg").remove("package/$id")
            .remove("fingerprint/$pkg").commit()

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

internal fun validLaunchDisplay(mode: OpenMode, lease: DisplayLease?): Boolean = when (mode) {
    OpenMode.MANUAL_FOREGROUND -> lease == null
    OpenMode.AGENT_OFFSCREEN -> lease != null && lease.displayId > 0 && lease.leaseEpoch > 0
}

internal fun matchesHostPaths(installed: InstalledPackage, base: String?, splits: List<String>) =
    installed.base.path == base && installed.splits.size == splits.size &&
        installed.splits.map { it.path }.toSet() == splits.toSet()

/**
 * Identity of the exact code Bcore was asked to register. Any change here
 * (version, source, APK path/size/digest, split set) requires a real
 * reinstall; an unchanged fingerprint reuses the installed guest as-is.
 */
internal fun installFingerprint(installed: InstalledPackage): String = buildString {
    append(installed.source).append('|').append(installed.identity.versionCode)
    for (artifact in installed.artifacts.sortedBy { it.path }) {
        append('|').append(artifact.path).append(':').append(artifact.sizeBytes)
            .append(':').append(artifact.sha256 ?: "-")
    }
}

internal enum class BindingDecision { PROCEED, CLAIM }

/** Owner records are "<appId length>:<appId><dataSpaceId>". */
internal fun parseOwnerAppId(owner: String): String? {
    val sep = owner.indexOf(':')
    if (sep <= 0) return null
    val length = owner.substring(0, sep).toIntOrNull() ?: return null
    if (length <= 0 || sep + 1 + length > owner.length) return null
    return owner.substring(sep + 1, sep + 1 + length)
}

/**
 * A binding is claimed (adopted by the current install) whenever the
 * recorded owner is not exactly this install: a previous data space, a
 * lost catalog registration, or a Bcore package with no owner record at
 * all. Only an exact owner match proceeds untouched. Claiming never
 * skips identity verification; it only stops a stale record from
 * rejecting reinstalls forever.
 */
internal fun bindingDecision(existingOwner: String?, owner: String, bcoreInstalled: Boolean): BindingDecision =
    if (existingOwner == owner) BindingDecision.PROCEED else BindingDecision.CLAIM
