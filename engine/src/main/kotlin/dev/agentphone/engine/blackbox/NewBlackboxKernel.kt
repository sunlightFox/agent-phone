package dev.agentphone.engine.blackbox

import dev.agentphone.contracts.AppId
import dev.agentphone.engine.UnavailableKernel
import dev.agentphone.engine.UpstreamKernel
import dev.agentphone.engine.acceptsLease
import dev.agentphone.engine.api.DisplayLease
import dev.agentphone.engine.api.EngineCapabilities
import dev.agentphone.engine.api.EngineResult
import dev.agentphone.engine.api.InstallErrorCode
import dev.agentphone.engine.api.InstalledPackage
import dev.agentphone.engine.api.InstalledRegistry
import dev.agentphone.engine.api.OpenMode
import dev.agentphone.engine.api.OpenResult
import dev.agentphone.engine.api.PackageSource
import top.niunaijun.blackbox.BcoreDiagnostics

/** SingleAdapterEngine serializes operations for each appId. */
class NewBlackboxKernel(
    private val bridge: BlackBoxBridge,
    private val slots: ProxySlotPlan = bridge.slotPlan(),
) : UpstreamKernel {
    private val registry = InstalledRegistry()

    override fun capabilities(): EngineCapabilities {
        val caps = if (bridgeAvailable()) {
            runCatching { bridge.bridgeCapabilities() }.getOrNull() ?: UnavailableKernel.capabilities()
        } else {
            UnavailableKernel.capabilities()
        }
        return caps.copy(upstreamName = "NewBlackbox", upstreamRevision = "89b5983", verifiedOnDevice = false)
    }

    override fun register(installed: InstalledPackage): EngineResult {
        if (!bridgeAvailable()) return unavailable()
        registry.checkRegistration(installed)?.let { return EngineResult.Failed(it.code, it.message) }
        val caps = capabilities()
        if (installed.source == PackageSource.HOST_REFERENCE && !caps.supportsHostReference) {
            return EngineResult.Failed(InstallErrorCode.SOURCE_UNAVAILABLE, "Host references are unsupported")
        }
        if (installed.splits.isNotEmpty() && !caps.supportsSplit) {
            return EngineResult.Failed(InstallErrorCode.INVALID_PACKAGE, "Split APKs are unsupported")
        }
        val result = runCatching { bridge.install(installed) }
            .getOrElse {
                return EngineResult.Failed(
                    InstallErrorCode.ENGINE_UNAVAILABLE,
                    "Bridge install failed: ${BcoreDiagnostics.causeChain(it)}",
                )
            }
        if (result == EngineResult.Completed) {
            slots.find(installed.appId)?.let(slots::release)
            registry.register(installed)
        }
        return result
    }

    override fun open(installed: InstalledPackage, mode: OpenMode, displayLease: DisplayLease?): OpenResult {
        if (!acceptsLease(installed.appId, installed.generation, mode, displayLease)) {
            return OpenResult.Failed(installed.appId, InstallErrorCode.UNSUPPORTED_MODE, "Invalid display lease")
        }
        val appId = installed.appId
        if (!bridgeAvailable()) return OpenResult.Failed(appId, InstallErrorCode.ENGINE_UNAVAILABLE, reason())
        val current = registry.lookup(appId)?.installed
            ?: return OpenResult.Failed(appId, InstallErrorCode.NOT_REGISTERED, "Guest is not registered")
        if (current.generation != installed.generation || current.dataSpaceId != installed.dataSpaceId ||
            current.identity != installed.identity || current.source != installed.source || current.artifacts != installed.artifacts
        ) {
            return OpenResult.Failed(appId, InstallErrorCode.STALE_GENERATION, "Guest registration changed")
        }

        if (mode == OpenMode.AGENT_OFFSCREEN && !capabilities().supportsOffscreen) {
            return OpenResult.Failed(appId, InstallErrorCode.UNSUPPORTED_MODE, "Offscreen launch is unsupported")
        }
        val displayId = displayLease?.displayId
        val previous = slots.find(appId)
        val slot = slots.allocate(appId, current.generation)
            ?: return OpenResult.Failed(appId, InstallErrorCode.ENGINE_UNAVAILABLE, "No available guest process slot")
        val result = runCatching { bridge.launch(appId, mode, displayLease) }
            .getOrElse {
                if (previous == null) slots.release(slot)
                return OpenResult.Failed(
                    appId,
                    InstallErrorCode.IO_FAILURE,
                    "Bcore bridge launch failed: ${BcoreDiagnostics.causeChain(it)}",
                )
            }
        if (result !is OpenResult.Accepted && previous == null) slots.release(slot)
        if (result is OpenResult.Accepted && (result.appId != appId || result.generation != current.generation ||
                (result.displayId != null && result.displayId != displayId))) {
            if (previous == null) slots.release(slot)
            return OpenResult.Failed(appId, InstallErrorCode.STALE_GENERATION, "Unexpected launch identity")
        }
        return if (result is OpenResult.Accepted) result.copy(displayId = displayId) else result
    }

    override fun close(appId: AppId): EngineResult = stop(appId, revoke = false)

    override fun revoke(appId: AppId): EngineResult = stop(appId, revoke = true)

    private fun reason() = runCatching { bridge.unavailableReason() }.getOrDefault("NewBlackbox unavailable")
    private fun unavailable() = EngineResult.Failed(InstallErrorCode.ENGINE_UNAVAILABLE, reason())

    private fun bridgeAvailable(): Boolean = runCatching { bridge.isAvailable() }.getOrDefault(false)

    private fun stop(appId: AppId, revoke: Boolean): EngineResult {
        if (!bridgeAvailable()) return unavailable()
        if (registry.lookup(appId) == null) {
            return EngineResult.Failed(InstallErrorCode.NOT_REGISTERED, "Guest is not registered")
        }
        val result = runCatching { if (revoke) bridge.revoke(appId) else bridge.stop(appId) }
            .getOrElse {
                return EngineResult.Failed(
                    InstallErrorCode.ENGINE_UNAVAILABLE,
                    "Bridge stop failed: ${BcoreDiagnostics.causeChain(it)}",
                )
            }
        if (result == EngineResult.Completed) {
            slots.find(appId)?.let(slots::release)
            if (revoke) registry.revoke(appId)
        }
        return result
    }
}
