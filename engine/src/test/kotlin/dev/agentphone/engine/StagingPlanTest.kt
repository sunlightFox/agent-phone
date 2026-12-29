package dev.agentphone.engine

import dev.agentphone.contracts.AppId
import java.nio.file.Paths
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class StagingPlanTest {
    @Test
    fun stagesBesideTargetAndRollsBackOnlyAttemptOwnedTree() {
        val plan = StagingPlan(AppId("probe"), 4)
        val staging = plan.appDirectory.resolve(".staging-attempt")
        assertEquals(Paths.get("packages", "probe", "4"), plan.published)
        assertEquals(plan.published.parent, staging.parent)
        assertEquals(staging, plan.rollbackPath(staging, publishedByAttempt = false))
        assertEquals(plan.published, plan.rollbackPath(staging, publishedByAttempt = true))
    }

    @Test
    fun rejectsForeignStagingPathsPriorGenerationsAndTraversal() {
        val plan = StagingPlan(AppId("probe"), 4)
        for (path in listOf(
            plan.appDirectory.resolve("3"),
            Paths.get("packages", "other", ".staging-attempt"),
            plan.appDirectory.resolve("nested/.staging-attempt"),
        )) {
            assertThrows(IllegalArgumentException::class.java) { plan.rollbackPath(path, publishedByAttempt = false) }
        }
        assertThrows(IllegalArgumentException::class.java) { StagingPlan(AppId(".."), 1) }
        assertThrows(IllegalArgumentException::class.java) { StagingPlan(AppId("probe"), 0) }
    }
}
