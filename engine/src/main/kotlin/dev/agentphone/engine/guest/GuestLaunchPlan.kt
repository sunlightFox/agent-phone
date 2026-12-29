package dev.agentphone.engine.guest

import dev.agentphone.engine.api.DataSpaceLayout
import dev.agentphone.engine.api.InstallErrorCode
import dev.agentphone.engine.api.InstalledPackage
import dev.agentphone.engine.api.OpenMode
import dev.agentphone.engine.api.PackageSource
import java.io.File

/** Pure validation and launch description for the cooperative guest probe. */
object GuestLaunchPlan {
    data class Launch(
        val appId: dev.agentphone.contracts.AppId,
        val apkPath: String,
        val entryClassName: String,
        val dataDir: String,
        val mode: OpenMode,
        val displayId: Int?,
        val generation: Long,
    )

    sealed interface Result {
        data class Ready(val launch: Launch) : Result
        data class Rejected(val code: InstallErrorCode, val message: String) : Result
    }

    fun create(
        installed: InstalledPackage,
        entryClassName: String?,
        mode: OpenMode,
        displayId: Int?,
        dataRoot: File,
        dataDir: File,
    ): Result {
        if (installed.source != PackageSource.IMPORTED_FILES) {
            return rejected(InstallErrorCode.SOURCE_UNAVAILABLE, "Cooperative guest probes do not support host references")
        }
        val bases = installed.artifacts.filter { it.role == dev.agentphone.engine.api.ApkRole.BASE }
        if (bases.size != 1 || !File(installed.base.path).isFile) {
            return rejected(InstallErrorCode.SOURCE_UNAVAILABLE, "The unique base APK is missing")
        }
        if (installed.splits.isNotEmpty()) {
            return rejected(InstallErrorCode.INVALID_PACKAGE, "Cooperative guest probes do not support split APKs")
        }
        if (entryClassName.isNullOrBlank() || !ENTRY_CLASS.matches(entryClassName)) {
            return rejected(InstallErrorCode.INVALID_PACKAGE, "Entry class name must be a valid fully qualified name")
        }

        val canonicalRoot = dataRoot.canonicalFile.toPath()
        val expectedDataDir = canonicalRoot
            .resolve(DataSpaceLayout.paths(canonicalRoot, installed.appId, installed.dataSpaceId).instanceRelativePath)
            .normalize()
        val actualDataDir = dataDir.canonicalFile.toPath().normalize()
        if (!actualDataDir.startsWith(expectedDataDir)) {
            return rejected(InstallErrorCode.INVALID_PACKAGE, "Guest data directory escapes this app instance data space")
        }

        when (mode) {
            OpenMode.AGENT_OFFSCREEN -> if (displayId == null || displayId <= 0) {
                return rejected(InstallErrorCode.UNSUPPORTED_MODE, "Offscreen launch requires a non-default display")
            }
            OpenMode.MANUAL_FOREGROUND -> if (displayId != null) {
                return rejected(InstallErrorCode.UNSUPPORTED_MODE, "Manual foreground launch must not specify a display")
            }
        }

        return Result.Ready(
            Launch(
                appId = installed.appId,
                apkPath = installed.base.path,
                entryClassName = entryClassName,
                dataDir = actualDataDir.toString(),
                mode = mode,
                displayId = displayId,
                generation = installed.generation,
            ),
        )
    }

    private fun rejected(code: InstallErrorCode, message: String) = Result.Rejected(code, message)

    private val ENTRY_CLASS = Regex("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)+")
}
