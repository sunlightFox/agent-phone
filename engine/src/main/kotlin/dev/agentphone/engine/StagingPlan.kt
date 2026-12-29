package dev.agentphone.engine

import dev.agentphone.contracts.AppId
import java.nio.file.Path
import java.nio.file.Paths

internal class StagingPlan(appId: AppId, generation: Long) {
    init {
        require(generation > 0) { "Generation must be positive" }
    }

    val appDirectory: Path = appDirectory(appId)
    val published: Path = appDirectory.resolve(generation.toString())

    /** Roll back only the tree owned by this attempt, including on a publish collision. */
    fun rollbackPath(staging: Path, publishedByAttempt: Boolean): Path {
        require(staging.parent == appDirectory && staging.fileName.toString().startsWith(PREFIX) &&
            staging.fileName.toString().length > PREFIX.length
        ) { "Staging directory must be a sibling of its publication" }
        return if (publishedByAttempt) published else staging
    }

    companion object {
        const val PREFIX = ".staging-"

        fun appDirectory(appId: AppId): Path {
            require(appId.value != "." && appId.value != "..") { "Unsafe appId" }
            return Paths.get("packages", appId.value)
        }
    }
}
