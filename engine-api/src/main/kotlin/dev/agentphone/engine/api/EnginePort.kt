package dev.agentphone.engine.api

import dev.agentphone.contracts.AppId

data class EngineCapabilities(
    val supportsHostReference: Boolean,
    val supportsSplit: Boolean,
    val supportsOffscreen: Boolean,
    val supportsMultiProcess: Boolean,
    val upstreamName: String,
    val upstreamRevision: String? = null,
    val verifiedOnDevice: Boolean = false,
)

enum class OpenMode { MANUAL_FOREGROUND, AGENT_OFFSCREEN }

data class DisplayLease(
    val appId: AppId, val generation: Long, val displayId: Int, val leaseEpoch: Long,
    /** Bridge session id, written into the guest offscreen config so the
     *  guest control endpoint can prove the exact lease. Null only for
     *  probes that do not drive the control channel. */
    val sessionId: String? = null,
) {
    init {
        require(displayId > 0) { "A private display is required" }
        require(generation > 0 && leaseEpoch > 0) { "Invalid display lease generation or epoch" }
        require(sessionId == null || sessionId.isNotBlank()) { "Invalid session id" }
    }
}

sealed interface OpenResult {
    /** The kernel accepted a guest launch. Window readiness is confirmed separately. */
    data class Accepted(val appId: AppId, val generation: Long, val displayId: Int? = null) : OpenResult

    /** Terminal for this request. Callers must never launch the matching host package as a fallback. */
    data class Failed(val appId: AppId, val code: InstallErrorCode, val message: String) : OpenResult
    data class NeedsUser(val appId: AppId, val code: InstallErrorCode, val message: String) : OpenResult
}

sealed interface EngineResult {
    data object Completed : EngineResult
    data class Failed(val code: InstallErrorCode, val message: String) : EngineResult
}

sealed interface EngineStatus {
    data class Registered(val entry: RegistryEntry) : EngineStatus
    data object NotRegistered : EngineStatus
}

interface EnginePort {
    fun capabilities(): EngineCapabilities
    fun register(installed: InstalledPackage): InstallResult

    /** Opens only the registered guest instance in [mode]. Never fall back to the host app or another mode. */
    fun open(appId: AppId, mode: OpenMode = OpenMode.MANUAL_FOREGROUND, displayLease: DisplayLease? = null): OpenResult
    fun close(appId: AppId): EngineResult
    fun revoke(appId: AppId): EngineResult
    fun status(appId: AppId): EngineStatus
}
