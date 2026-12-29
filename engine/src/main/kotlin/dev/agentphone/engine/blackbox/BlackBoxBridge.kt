package dev.agentphone.engine.blackbox

import dev.agentphone.contracts.AppId
import dev.agentphone.engine.api.EngineCapabilities
import dev.agentphone.engine.api.EngineResult
import dev.agentphone.engine.api.InstalledPackage
import dev.agentphone.engine.api.DisplayLease
import dev.agentphone.engine.api.OpenMode
import dev.agentphone.engine.api.OpenResult

interface BlackBoxBridge {
    fun isAvailable(): Boolean
    fun unavailableReason(): String = "NewBlackbox bridge unavailable"
    fun slotPlan(): ProxySlotPlan = ProxySlotPlan()
    fun bridgeCapabilities(): EngineCapabilities

    /** Replace atomically and retire old readers before returning Completed. */
    fun install(installed: InstalledPackage): EngineResult

    /** A rejected launch must leave no new guest running. Never retry on another display. */
    fun launch(appId: AppId, mode: OpenMode, displayLease: DisplayLease?): OpenResult

    /** Completion allows the caller to reuse the process slot. */
    fun stop(appId: AppId): EngineResult
    fun revoke(appId: AppId): EngineResult
}
