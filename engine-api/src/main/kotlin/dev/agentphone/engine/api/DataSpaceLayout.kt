package dev.agentphone.engine.api

import dev.agentphone.contracts.AppId
import java.nio.file.Path
import java.nio.file.Paths

data class DataSpacePaths internal constructor(val root: Path, val instanceRelativePath: Path) {
    val files: Path get() = instanceRelativePath.resolve("files")
    val cache: Path get() = instanceRelativePath.resolve("cache")
    val databases: Path get() = instanceRelativePath.resolve("databases")
    val sharedPrefs: Path get() = instanceRelativePath.resolve("shared_prefs")
    val external: Path get() = instanceRelativePath.resolve("external")
    val webview: Path get() = instanceRelativePath.resolve("webview")
    val directories: List<Path> get() = listOf(files, cache, databases, sharedPrefs, external, webview)

    /** Delete the instance directory recursively. Paths in this plan are relative to [root]. */
    fun uninstallPlan(): List<Path> = listOf(instanceRelativePath)
}

object DataSpaceLayout {
    fun paths(root: Path, appId: AppId, dataSpaceId: String): DataSpacePaths =
        DataSpacePaths(root.normalize(), instanceRelativePath(appId, dataSpaceId))

    internal fun instanceRelativePath(appId: AppId, dataSpaceId: String): Path {
        require(isSafeSegment(appId.value)) { "Unsafe appId" }
        require(isSafeSegment(dataSpaceId)) { "Unsafe dataSpaceId" }
        return Paths.get("data-spaces", appId.value, dataSpaceId)
    }

    private fun isSafeSegment(value: String): Boolean =
        value != "." && value != ".." && SAFE_SEGMENT.matches(value)

    private val SAFE_SEGMENT = Regex("[A-Za-z0-9._-]+")
}
