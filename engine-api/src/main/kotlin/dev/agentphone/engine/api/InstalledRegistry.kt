package dev.agentphone.engine.api

import dev.agentphone.contracts.AppId
import java.util.Collections

enum class RegistryState { AVAILABLE, UNAVAILABLE, REVOKING }

data class RegistryEntry(val installed: InstalledPackage, val state: RegistryState)

class InstalledRegistry {
    private val entries = mutableMapOf<AppId, RegistryEntry>()
    private val lastGeneration = mutableMapOf<AppId, Long>()

    @Synchronized
    fun lookup(appId: AppId): RegistryEntry? = entries[appId]

    @Synchronized
    fun snapshot(): Map<AppId, RegistryEntry> = Collections.unmodifiableMap(entries.toMap())

    @Synchronized
    fun nextGeneration(appId: AppId, minimumGeneration: Long = 0): Long =
        Math.addExact(maxOf(lastGeneration[appId] ?: 0, minimumGeneration), 1)

    @Synchronized
    fun checkRegistration(candidate: InstalledPackage): InstallResult.Rejected? {
        val entry = entries[candidate.appId]
        val previous = entry?.installed
        if (entry?.state == RegistryState.REVOKING) {
            return InstallResult.Rejected(InstallErrorCode.REVOKE_IN_PROGRESS, "Finish revoking this instance first")
        }
        PackageSetValidator.validateUpgrade(previous, candidate.identity)?.let { return it }
        if (previous != null && previous.dataSpaceId != candidate.dataSpaceId) {
            return InstallResult.Rejected(InstallErrorCode.INVALID_PACKAGE, "An update must keep its data space")
        }
        if (candidate.generation <= (lastGeneration[candidate.appId] ?: 0)) {
            return InstallResult.Rejected(InstallErrorCode.STALE_GENERATION, "Generation must increase")
        }
        return null
    }

    @Synchronized
    fun register(candidate: InstalledPackage): InstallResult {
        checkRegistration(candidate)?.let { return it }
        entries[candidate.appId] = RegistryEntry(candidate, RegistryState.AVAILABLE)
        lastGeneration[candidate.appId] = candidate.generation
        return InstallResult.Installed(candidate)
    }

    /** An event for a stale generation must not invalidate the replacement. */
    @Synchronized
    fun markHostUnavailable(appId: AppId, generation: Long): Boolean {
        val entry = entries[appId] ?: return false
        if (entry.installed.source != PackageSource.HOST_REFERENCE ||
            entry.installed.generation != generation || entry.state == RegistryState.REVOKING
        ) return false
        entries[appId] = entry.copy(state = RegistryState.UNAVAILABLE)
        return true
    }

    /** Keep the entry addressable for retry while blocking launch and replacement. */
    @Synchronized
    fun beginRevoke(appId: AppId) {
        val entry = entries[appId] ?: return
        entries[appId] = entry.copy(state = RegistryState.REVOKING)
    }

    @Synchronized
    fun revoke(appId: AppId): InstalledPackage? = entries.remove(appId)?.installed
}
