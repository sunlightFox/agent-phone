package dev.agentphone.engine.blackbox

import dev.agentphone.contracts.AppId
import dev.agentphone.engine.UnavailableKernel
import dev.agentphone.engine.api.EngineCapabilities
import dev.agentphone.engine.api.EngineResult
import dev.agentphone.engine.api.InstalledPackage
import dev.agentphone.engine.api.DisplayLease
import dev.agentphone.engine.api.OpenMode
import dev.agentphone.engine.api.OpenResult

class ReflectiveBlackBoxBridge(
    loader: ClassLoader? = ReflectiveBlackBoxBridge::class.java.classLoader,
    entryClassName: String? = null,
) : BlackBoxBridge {
    private val binding = entryClassName?.let { className ->
        runCatching { bind(Class.forName(className, false, loader)) }.getOrNull()
    }

    // TODO: Bind the audited API only after source execution and licensing clearance.
    private fun bind(@Suppress("UNUSED_PARAMETER") entry: Class<*>): BlackBoxBridge? = null

    override fun isAvailable(): Boolean = runCatching { binding?.isAvailable() == true }.getOrDefault(false)

    override fun bridgeCapabilities(): EngineCapabilities =
        dispatch { bridgeCapabilities() } ?: UnavailableKernel.capabilities()

    override fun install(installed: InstalledPackage): EngineResult =
        dispatch { install(installed) } ?: UnavailableKernel.register(installed)

    override fun launch(appId: AppId, mode: OpenMode, displayLease: DisplayLease?): OpenResult =
        dispatch { launch(appId, mode, displayLease) } ?: UnavailableKernel.openFailure(appId)

    override fun stop(appId: AppId): EngineResult =
        dispatch { stop(appId) } ?: UnavailableKernel.close(appId)

    override fun revoke(appId: AppId): EngineResult =
        dispatch { revoke(appId) } ?: UnavailableKernel.revoke(appId)

    private inline fun <T> dispatch(action: BlackBoxBridge.() -> T): T? =
        runCatching { binding?.takeIf { it.isAvailable() }?.action() }.getOrNull()

}
