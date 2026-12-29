package dev.agentphone.engine

import dev.agentphone.contracts.AppId
import dev.agentphone.engine.api.DataSpaceLayout
import dev.agentphone.engine.api.DataSpacePaths
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

class DataSpaceManager(filesDir: File) {
    private val root = filesDir.canonicalFile.toPath()

    fun create(appId: AppId, dataSpaceId: String): DataSpacePaths {
        val paths = layout(appId, dataSpaceId)
        val fresh = Files.notExists(PrivatePaths.resolve(root, paths.instanceRelativePath), NOFOLLOW_LINKS)
        try {
            paths.directories.forEach { PrivatePaths.ensureDirectory(root, it) }
            return paths
        } catch (failure: IOException) {
            if (fresh) {
                try {
                    revoke(appId, dataSpaceId)
                } catch (cleanup: IOException) {
                    failure.addSuppressed(cleanup)
                }
            }
            throw failure
        }
    }

    fun revoke(appId: AppId, dataSpaceId: String) {
        layout(appId, dataSpaceId).uninstallPlan().forEach { PrivatePaths.deleteTree(root, it) }
    }

    internal fun hasInstance(appId: AppId, dataSpaceId: String): Boolean =
        !Files.notExists(PrivatePaths.resolve(root, layout(appId, dataSpaceId).instanceRelativePath), NOFOLLOW_LINKS)

    private fun layout(appId: AppId, dataSpaceId: String) = DataSpaceLayout.paths(root, appId, dataSpaceId)
}
