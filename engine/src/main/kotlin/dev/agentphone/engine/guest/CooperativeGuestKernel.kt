package dev.agentphone.engine.guest

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import dev.agentphone.contracts.AppId
import dev.agentphone.engine.UpstreamKernel
import dev.agentphone.engine.acceptsLease
import dev.agentphone.engine.api.DisplayLease
import dev.agentphone.engine.api.DataSpaceLayout
import dev.agentphone.engine.api.EngineCapabilities
import dev.agentphone.engine.api.EngineResult
import dev.agentphone.engine.api.InstallErrorCode
import dev.agentphone.engine.api.InstalledPackage
import dev.agentphone.engine.api.OpenMode
import dev.agentphone.engine.api.OpenResult
import java.io.File

/** Explicitly injected cooperative probe backend. SingleAdapterEngine keeps UnavailableKernel by default. */
class CooperativeGuestKernel(
    context: Context,
    private val entryClassNameFor: (AppId) -> String?,
) : UpstreamKernel {
    private val appContext = context.applicationContext ?: context
    private val registrations = mutableMapOf<AppId, RegisteredGuest>()
    private val dataRoot = appContext.filesDir

    override fun capabilities(): EngineCapabilities = CooperativeGuestKernelContract.capabilities

    @Synchronized
    override fun register(installed: InstalledPackage): EngineResult {
        val entryName = entryClassNameFor(installed.appId)
        val dataDir = dataDirectory(installed)
        val result = GuestLaunchPlan.create(
            installed = installed,
            entryClassName = entryName,
            mode = OpenMode.MANUAL_FOREGROUND,
            displayId = null,
            dataRoot = dataRoot,
            dataDir = dataDir,
        )
        if (result is GuestLaunchPlan.Result.Rejected) return EngineResult.Failed(result.code, result.message)
        registrations[installed.appId] = RegisteredGuest(installed, requireNotNull(entryName), dataDir)
        return EngineResult.Completed
    }

    @Synchronized
    override fun open(installed: InstalledPackage, mode: OpenMode, displayLease: DisplayLease?): OpenResult {
        if (!acceptsLease(installed.appId, installed.generation, mode, displayLease)) {
            return OpenResult.Failed(installed.appId, InstallErrorCode.UNSUPPORTED_MODE, "Invalid display lease")
        }
        val registered = registrations[installed.appId]
            ?: return CooperativeGuestKernelContract.unregisteredOpen(installed.appId)
        if (registered.installed.generation != installed.generation) {
            return OpenResult.Failed(installed.appId, InstallErrorCode.STALE_GENERATION, "Registered guest generation changed")
        }
        val displayId = displayLease?.displayId
        val plan = GuestLaunchPlan.create(
            installed = registered.installed,
            entryClassName = registered.entryClassName,
            mode = mode,
            displayId = displayId,
            dataRoot = dataRoot,
            dataDir = registered.dataDir,
        )
        if (plan is GuestLaunchPlan.Result.Rejected) {
            return OpenResult.Failed(installed.appId, plan.code, plan.message)
        }
        val launch = (plan as GuestLaunchPlan.Result.Ready).launch
        val intent = Intent(appContext, ProxyGuestActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(ProxyGuestActivity.EXTRA_APP_ID, launch.appId.value)
            .putExtra(ProxyGuestActivity.EXTRA_APK_PATH, launch.apkPath)
            .putExtra(ProxyGuestActivity.EXTRA_ENTRY_CLASS, launch.entryClassName)
            .putExtra(ProxyGuestActivity.EXTRA_DATA_DIR, launch.dataDir)
            .putExtra(ProxyGuestActivity.EXTRA_GENERATION, launch.generation)
        return try {
            if (mode == OpenMode.AGENT_OFFSCREEN) {
                intent.addFlags(Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
                    .putExtra(ProxyGuestActivity.EXTRA_DISPLAY_ID, requireNotNull(displayLease).displayId)
                    .putExtra(ProxyGuestActivity.EXTRA_LEASE_EPOCH, displayLease.leaseEpoch)
                val options = ActivityOptions.makeBasic().setLaunchDisplayId(requireNotNull(launch.displayId))
                appContext.startActivity(intent, options.toBundle())
            } else {
                appContext.startActivity(intent)
            }
            OpenResult.Accepted(installed.appId, installed.generation, displayId)
        } catch (failure: RuntimeException) {
            val message = failure.message ?: "System rejected cooperative guest Activity launch"
            OpenResult.Failed(
                installed.appId,
                if (mode == OpenMode.AGENT_OFFSCREEN) InstallErrorCode.UNSUPPORTED_MODE else InstallErrorCode.ENGINE_UNAVAILABLE,
                message,
            )
        }
    }

    @Synchronized
    override fun close(appId: AppId): EngineResult =
        if (registrations.containsKey(appId)) EngineResult.Completed.also { ProxyGuestActivity.finishFor(appId) }
        else CooperativeGuestKernelContract.unregisteredResult()

    @Synchronized
    override fun revoke(appId: AppId): EngineResult {
        if (registrations.remove(appId) == null) return CooperativeGuestKernelContract.unregisteredResult()
        ProxyGuestActivity.finishFor(appId)
        return EngineResult.Completed
    }

    private fun dataDirectory(installed: InstalledPackage): File = dataRoot.toPath()
        .resolve(DataSpaceLayout.paths(dataRoot.toPath(), installed.appId, installed.dataSpaceId).instanceRelativePath)
        .toFile()

    private data class RegisteredGuest(
        val installed: InstalledPackage,
        val entryClassName: String,
        val dataDir: File,
    )
}
