package dev.agentphone.engine

import dev.agentphone.contracts.AppId
import dev.agentphone.engine.api.DisplayLease
import dev.agentphone.engine.api.EngineCapabilities
import dev.agentphone.engine.api.EngineResult
import dev.agentphone.engine.api.InstallErrorCode
import dev.agentphone.engine.api.InstalledPackage
import dev.agentphone.engine.api.OpenMode
import dev.agentphone.engine.api.OpenResult

/**
 * The single integration point for a NewBlackbox/Bcore-class kernel.
 * Map the APK set to class loading, resources, Application, Activity, Service, Provider and
 * receiver dispatch. Bind appId and its data space before starting any guest component.
 * JNI loading must use the matching process ABI. Assign main and secondary processes to
 * explicit slots and apply the same instance mapping in each one.
 *
 * S3 owns the display lease. An offscreen open must obtain that lease and use its display
 * for all guest windows, including child Activities and dialogs. If display ownership cannot
 * be established, fail without opening on the default display or invoking the host app.
 */
interface UpstreamKernel {
    fun capabilities(): EngineCapabilities

    /**
     * On failure the previous generation remains registered. On success any previous readers
     * of that generation must be closed before the adapter can retire its imported files.
     */
    fun register(installed: InstalledPackage): EngineResult

    fun open(installed: InstalledPackage, mode: OpenMode, displayLease: DisplayLease? = null): OpenResult
    fun close(appId: AppId): EngineResult

    /** Stop all processes for the instance before allowing its files and data to be removed. */
    fun revoke(appId: AppId): EngineResult
}

object UnavailableKernel : UpstreamKernel {
    override fun capabilities() = EngineCapabilities(
        supportsHostReference = false,
        supportsSplit = false,
        supportsOffscreen = false,
        supportsMultiProcess = false,
        upstreamName = "Unavailable",
    )

    override fun register(installed: InstalledPackage): EngineResult = unavailable()
    override fun open(installed: InstalledPackage, mode: OpenMode, displayLease: DisplayLease?): OpenResult = openFailure(installed.appId)
    override fun close(appId: AppId): EngineResult = unavailable()
    override fun revoke(appId: AppId): EngineResult = unavailable()

    internal fun openFailure(appId: AppId) =
        OpenResult.Failed(appId, InstallErrorCode.ENGINE_UNAVAILABLE, MESSAGE)

    private fun unavailable() = EngineResult.Failed(InstallErrorCode.ENGINE_UNAVAILABLE, MESSAGE)
    private const val MESSAGE = "No guest kernel is configured"
}
