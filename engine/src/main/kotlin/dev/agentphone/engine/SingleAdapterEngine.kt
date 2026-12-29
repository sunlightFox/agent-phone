package dev.agentphone.engine

import android.content.Context
import android.os.Build
import android.os.Process
import android.util.Log
import dev.agentphone.contracts.AppId
import dev.agentphone.engine.api.ApkMetadata
import dev.agentphone.engine.api.DisplayLease
import dev.agentphone.engine.api.EnginePort
import dev.agentphone.engine.api.EngineResult
import dev.agentphone.engine.api.EngineStatus
import dev.agentphone.engine.api.InstallErrorCode
import dev.agentphone.engine.api.InstallRequest
import dev.agentphone.engine.api.InstallResult
import dev.agentphone.engine.api.InstalledPackage
import dev.agentphone.engine.api.InstalledRegistry
import dev.agentphone.engine.api.OpenMode
import dev.agentphone.engine.api.OpenResult
import dev.agentphone.engine.api.PackageSetValidator
import dev.agentphone.engine.api.PackageSource
import dev.agentphone.engine.api.PackageValidation
import dev.agentphone.engine.api.RegistryState
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Use one instance per private storage root. Run installation and revocation on a worker thread. */
class SingleAdapterEngine(
    context: Context,
    private val kernel: UpstreamKernel = UnavailableKernel,
) : EnginePort {
    private val appContext = context.applicationContext ?: context
    private val deviceAbis = processAbis()
    private val registry = InstalledRegistry()
    private val dataSpaces = DataSpaceManager(appContext.filesDir)
    private val host = HostPackageReader(appContext.packageManager, File(appContext.applicationInfo.dataDir), deviceAbis)
    private val importer = ApkImporter(appContext.packageManager, appContext.filesDir, deviceAbis)
    private val appLocks = ConcurrentHashMap<AppId, Any>()

    override fun capabilities() = kernel.capabilities()

    fun install(
        request: InstallRequest, requiredSplitNames: Set<String> = emptySet(),
        restoredDataSpaceId: String? = null, minimumGeneration: Long = 1,
        verifyCandidate: (InstalledPackage) -> InstallResult.Rejected? = { null },
    ): InstallResult =
        withApp(request.appId) {
            val entry = registry.lookup(request.appId)
            if (entry?.state == RegistryState.REVOKING) {
                return@withApp InstallResult.Rejected(InstallErrorCode.REVOKE_IN_PROGRESS, "Finish revoking this instance first")
            }
            val previous = entry?.installed
            val dataSpaceId = previous?.dataSpaceId ?: restoredDataSpaceId ?: UUID.randomUUID().toString()
            // InstalledRegistry is intentionally in-memory. After a process restart, continue
            // above any published imported generation instead of colliding with packages/<app>/1.
            val diskGeneration = if (request is InstallRequest.ImportedFiles) highestPublishedGeneration(request.appId) else 0L
            val generation = registry.nextGeneration(request.appId, maxOf(diskGeneration, minimumGeneration - 1))
            val input = when (request) {
                is InstallRequest.HostReference -> host.read(request, generation, dataSpaceId, requiredSplitNames)
                is InstallRequest.ImportedFiles -> importer.importFiles(
                    request, generation, dataSpaceId, previous, requiredSplitNames,
                )
            }
            if (input !is InstallResult.Installed) return@withApp input

            val candidate = input.installedPackage
            val result = verifyCandidate(candidate) ?: registerCandidate(candidate, verifyHostSource = false)
            if (result is InstallResult.Rejected && candidate.source == PackageSource.IMPORTED_FILES) {
                val cleanup = filesOperation { importer.discard(candidate) }
                if (cleanup != null) {
                    return@withApp InstallResult.Rejected(cleanup.code, "${result.message}. Rollback failed: ${cleanup.message}")
                }
            }
            result
        }

    override fun register(installed: InstalledPackage): InstallResult = withApp(installed.appId) {
        registerCandidate(installed, verifyHostSource = true)
    }

    private fun registerCandidate(installed: InstalledPackage, verifyHostSource: Boolean): InstallResult {
        registry.checkRegistration(installed)?.let { return it }
        val previous = registry.lookup(installed.appId)?.installed
        val identity = installed.identity
        val validation = PackageSetValidator.validate(
            installed.artifacts.map {
                ApkMetadata(identity.packageName, identity.versionCode, identity.signingCertSha256, it.splitName, it.abi?.let(::setOf).orEmpty())
            },
            deviceAbis,
        )
        if (validation is PackageValidation.Rejected) return InstallResult.Rejected(validation.code, validation.message)
        when (installed.source) {
            PackageSource.HOST_REFERENCE -> if (verifyHostSource) host.checkCurrent(installed)?.let { return it }
            PackageSource.IMPORTED_FILES -> {
                var published = false
                filesOperation { published = importer.checkPublished(installed) }?.let { return it.asRejection() }
                if (!published) {
                    return InstallResult.Rejected(InstallErrorCode.SOURCE_UNAVAILABLE, "Imported APKs are missing or writable")
                }
            }
        }

        var existingData = false
        filesOperation {
            existingData = dataSpaces.hasInstance(installed.appId, installed.dataSpaceId)
            dataSpaces.create(installed.appId, installed.dataSpaceId)
        }?.let { return it.asRejection() }

        val registered = kernel.register(installed)
        if (registered is EngineResult.Failed && kernel !== UnavailableKernel) {
            val cleanup = if (!existingData) filesOperation { dataSpaces.revoke(installed.appId, installed.dataSpaceId) } else null
            return if (cleanup == null) registered.asRejection() else {
                InstallResult.Rejected(cleanup.code, "${registered.message}. Data space rollback failed: ${cleanup.message}")
            }
        }
        // Per-app serialization ensures nothing can change between checkRegistration and register.
        val result = registry.register(installed)
        if (result is InstallResult.Installed && previous?.source == PackageSource.IMPORTED_FILES) {
            filesOperation { importer.discard(previous) }?.let { Log.w(TAG, "Could not remove retired generation: ${it.message}") }
        }
        return result
    }

    override fun open(appId: AppId, mode: OpenMode, displayLease: DisplayLease?): OpenResult = withApp(appId) {
        openRegistered(appId, mode, displayLease, registry, kernel, host::checkCurrent)
    }

    override fun close(appId: AppId): EngineResult = withApp(appId) {
        if (kernel !== UnavailableKernel && registry.lookup(appId) == null) {
            EngineResult.Failed(InstallErrorCode.NOT_REGISTERED, "App instance is not registered")
        } else {
            kernel.close(appId)
        }
    }

    /** Called by the owner when a host package change makes an existing reference stale. */
    fun markHostUnavailable(appId: AppId, generation: Long): Boolean = withApp(appId) {
        registry.markHostUnavailable(appId, generation)
    }

    override fun revoke(appId: AppId): EngineResult = withApp(appId) {
        val entry = registry.lookup(appId) ?: return@withApp EngineResult.Completed
        if (entry.state != RegistryState.REVOKING) {
            val revoked = kernel.revoke(appId)
            if (revoked is EngineResult.Failed && kernel !== UnavailableKernel) return@withApp revoked
            registry.beginRevoke(appId)
        }
        filesOperation {
            dataSpaces.revoke(appId, entry.installed.dataSpaceId)
            importer.discardAppPackages(appId)
        }?.let { return@withApp it }
        registry.revoke(appId)
        EngineResult.Completed
    }

    override fun status(appId: AppId): EngineStatus =
        registry.lookup(appId)?.let { EngineStatus.Registered(it) } ?: EngineStatus.NotRegistered

    private fun highestPublishedGeneration(appId: AppId): Long {
        val directory = File(appContext.filesDir, "packages/" + appId.value)
        return directory.listFiles().orEmpty().mapNotNull { child ->
            child.name.toLongOrNull()?.takeIf { child.isDirectory }
        }.maxOrNull() ?: 0L
    }

    private fun <T> withApp(appId: AppId, operation: () -> T): T =
        synchronized(appLocks.computeIfAbsent(appId) { Any() }, operation)

    private fun filesOperation(operation: () -> Unit): EngineResult.Failed? = try {
        operation()
        null
    } catch (failure: IOException) {
        EngineResult.Failed(InstallErrorCode.IO_FAILURE, failure.message ?: "Private storage operation failed")
    } catch (failure: SecurityException) {
        EngineResult.Failed(InstallErrorCode.IO_FAILURE, failure.message ?: "Private storage access denied")
    }

    private fun EngineResult.Failed.asRejection() = InstallResult.Rejected(code, message)

    private companion object {
        const val TAG = "AgentPhoneEngine"

        fun processAbis(): List<String> {
            if (!Process.is64Bit()) return emptyList()
            val abi = when (System.getProperty("os.arch")) {
                "aarch64", "arm64" -> "arm64-v8a"
                "x86_64", "amd64" -> "x86_64"
                else -> return emptyList()
            }
            return Build.SUPPORTED_64_BIT_ABIS.filter { it == abi }
        }
    }
}

internal fun acceptsLease(appId: AppId, generation: Long?, mode: OpenMode, lease: DisplayLease?) =
    when (mode) {
        OpenMode.AGENT_OFFSCREEN -> lease != null && lease.appId == appId &&
            lease.generation == generation && lease.displayId > 0 && lease.leaseEpoch > 0
        OpenMode.MANUAL_FOREGROUND -> lease == null
    }

// Invoked under the engine's per-app lock. No kernel call, including capabilities, precedes the lease check.
internal fun openRegistered(
    appId: AppId, mode: OpenMode, displayLease: DisplayLease?, registry: InstalledRegistry,
    kernel: UpstreamKernel, checkHost: (InstalledPackage) -> InstallResult.Rejected?,
): OpenResult {
    val entry = registry.lookup(appId)
    fun fail(code: InstallErrorCode, message: String) = OpenResult.Failed(appId, code, message)
    if (!acceptsLease(appId, entry?.installed?.generation, mode, displayLease)) {
        return fail(InstallErrorCode.UNSUPPORTED_MODE, "Missing, stale or unexpected display lease")
    }
    if (kernel === UnavailableKernel) return UnavailableKernel.openFailure(appId)
    if (entry == null) return fail(InstallErrorCode.NOT_REGISTERED, "App instance is not registered")
    when (entry.state) {
        RegistryState.REVOKING -> return fail(InstallErrorCode.REVOKE_IN_PROGRESS, "App instance is being revoked")
        RegistryState.UNAVAILABLE -> return fail(InstallErrorCode.SOURCE_UNAVAILABLE, "Register a revalidated host package")
        RegistryState.AVAILABLE -> Unit
    }
    if (mode == OpenMode.AGENT_OFFSCREEN && !kernel.capabilities().supportsOffscreen) {
        return fail(InstallErrorCode.UNSUPPORTED_MODE, "Offscreen open is unsupported")
    }
    val installed = entry.installed
    if (installed.source == PackageSource.HOST_REFERENCE) {
        checkHost(installed)?.let {
            registry.markHostUnavailable(appId, installed.generation)
            return fail(it.code, it.message)
        }
    }
    val result = kernel.open(installed, mode, displayLease)
    if (result !is OpenResult.Accepted) return result
    if (result.appId != appId || result.generation != installed.generation ||
        (result.displayId != null && result.displayId != displayLease?.displayId)
    ) return fail(InstallErrorCode.UNSUPPORTED_MODE, "Unexpected guest launch identity or display")
    return result.copy(displayId = displayLease?.displayId)
}
