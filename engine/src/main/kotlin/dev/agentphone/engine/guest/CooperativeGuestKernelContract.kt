package dev.agentphone.engine.guest

import dev.agentphone.contracts.AppId
import dev.agentphone.engine.api.EngineCapabilities
import dev.agentphone.engine.api.EngineResult
import dev.agentphone.engine.api.InstallErrorCode
import dev.agentphone.engine.api.OpenResult

/** Pure result and capability facts shared with JVM tests. */
object CooperativeGuestKernelContract {
    val capabilities = EngineCapabilities(
        supportsHostReference = false,
        supportsSplit = false,
        supportsOffscreen = true,
        supportsMultiProcess = false,
        upstreamName = "Cooperative guest probe (not an upstream kernel)",
        upstreamRevision = null,
        verifiedOnDevice = false,
    )

    fun unregisteredResult(): EngineResult = EngineResult.Failed(
        InstallErrorCode.NOT_REGISTERED,
        "Cooperative guest instance is not registered",
    )

    fun unregisteredOpen(appId: AppId): OpenResult = OpenResult.Failed(
        appId,
        InstallErrorCode.NOT_REGISTERED,
        "Cooperative guest instance is not registered",
    )
}
