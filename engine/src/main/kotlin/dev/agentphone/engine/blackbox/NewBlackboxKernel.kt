package dev.agentphone.engine.blackbox

import dev.agentphone.contracts.AppId
import dev.agentphone.engine.UnavailableKernel
import dev.agentphone.engine.UpstreamKernel
import dev.agentphone.engine.api.EngineCapabilities
import dev.agentphone.engine.api.EngineResult
import dev.agentphone.engine.api.InstallErrorCode
import dev.agentphone.engine.api.InstalledPackage
import dev.agentphone.engine.api.InstalledRegistry
import dev.agentphone.engine.api.OpenMode
import dev.agentphone.engine.api.OpenResult
import dev.agentphone.engine.api.PackageSource

/** SingleAdapterEngine serializes operations for each appId. */
class NewBlackboxKernel(
    private val bridge: BlackBoxBridge,
    private val slots: ProxySlotPlan = ProxySlotPlan(),
    // S3 must return only a live lease for this instance and generation.
    private val displayIdProvider: (AppId, Long) -> Int? = { _, _ -> null },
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
        if (!bridgeAvailable()) return UnavailableKernel.register(installed)
        registry.checkRegistration(installed)?.let { return EngineResult.Failed(it.code, it.message) }
        val caps = capabilities()
        if (installed.source == PackageSource.HOST_REFERENCE && !caps.supportsHostReference) {
            return EngineResult.Failed(InstallErrorCode.SOURCE_UNAVAILABLE, "Host references are unsupported")
        }
        if (installed.splits.isNotEmpty() && !caps.supportsSplit) {
            return EngineResult.Failed(InstallErrorCode.INVALID_PACKAGE, "Split APKs are unsupported")
        }
        val result = runCatching { bridge.install(installed) }
            .getOrElse { return EngineResult.Failed(InstallErrorCode.ENGINE_UNAVAILABLE, "Bridge install failed") }
        if (result == EngineResult.Completed) {
            slots.find(installed.appId)?.let(slots::release)
            registry.register(installed)
        }
        return result
    }

    override fun open(installed: InstalledPackage, mode: OpenMode): OpenResult {
        val appId = installed.appId
        if (!bridgeAvailable()) return UnavailableKernel.openFailure(appId)
        val current = registry.lookup(appId)?.installed
            ?: return OpenResult.Failed(appId, InstallErrorCode.NOT_REGISTERED, "Guest is not registered")
        if (current.generation != installed.generation || current.dataSpaceId != installed.dataSpaceId ||
            current.identity != installed.identity || current.source != installed.source || current.artifacts != installed.artifacts
        ) {
            return OpenResult.Failed(appId, InstallErrorCode.STALE_GENERATION, "Guest registration changed")
        }

        val displayId = when (mode) {
            OpenMode.MANUAL_FOREGROUND -> null
            OpenMode.AGENT_OFFSCREEN -> {
                if (!capabilities().supportsOffscreen) {
                    return OpenResult.Failed(appId, InstallErrorCode.UNSUPPORTED_MODE, "Offscreen launch is unsupported")
                }
                runCatching { displayIdProvider(appId, current.generation) }.getOrNull()?.takeIf { it > 0 }
                    ?: return OpenResult.Failed(appId, InstallErrorCode.UNSUPPORTED_MODE, "Missing private display lease")
            }
        }

        val previous = slots.find(appId)
        val slot = slots.allocate(appId, current.generation)
            ?: return OpenResult.Failed(appId, InstallErrorCode.ENGINE_UNAVAILABLE, "No available guest process slot")
        val result = runCatching { bridge.launch(appId, mode, displayId) }
            .getOrElse {
                if (previous == null) slots.release(slot)
                return OpenResult.Failed(appId, InstallErrorCode.ENGINE_UNAVAILABLE, "Bridge launch failed")
            }
        if (result !is OpenResult.Accepted && previous == null) slots.release(slot)
        if (result is OpenResult.Accepted && (result.appId != appId || result.generation != current.generation)) {
            if (previous == null) slots.release(slot)
            return OpenResult.Failed(appId, InstallErrorCode.STALE_GENERATION, "Unexpected launch identity")
        }
        return result
    }

    override fun close(appId: AppId): EngineResult = stop(appId, revoke = false)

    override fun revoke(appId: AppId): EngineResult = stop(appId, revoke = true)

    private fun bridgeAvailable(): Boolean = runCatching { bridge.isAvailable() }.getOrDefault(false)

    private fun stop(appId: AppId, revoke: Boolean): EngineResult {
        if (!bridgeAvailable()) return UnavailableKernel.close(appId)
        if (registry.lookup(appId) == null) {
            return EngineResult.Failed(InstallErrorCode.NOT_REGISTERED, "Guest is not registered")
        }
        val result = runCatching { if (revoke) bridge.revoke(appId) else bridge.stop(appId) }
            .getOrElse { return EngineResult.Failed(InstallErrorCode.ENGINE_UNAVAILABLE, "Bridge stop failed") }
        if (result == EngineResult.Completed) {
            slots.find(appId)?.let(slots::release)
            if (revoke) registry.revoke(appId)
        }
        return result
    }
}
