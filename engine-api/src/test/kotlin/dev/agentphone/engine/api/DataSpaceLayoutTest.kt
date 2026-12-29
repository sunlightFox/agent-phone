package dev.agentphone.engine.api

import dev.agentphone.contracts.AppId
import java.nio.file.Paths
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class DataSpaceLayoutTest {
    private val root = Paths.get("private", "files")

    @Test
    fun computesSixRelativeDirectoriesAndInstanceOnlyUninstallPlan() {
        val paths = DataSpaceLayout.paths(root, AppId("probe"), "id-1")
        val instance = Paths.get("data-spaces", "probe", "id-1")
        assertEquals(root, paths.root)
        assertEquals(
            listOf("files", "cache", "databases", "shared_prefs", "external", "webview").map { instance.resolve(it) },
            paths.directories,
        )
        assertEquals(listOf(instance), paths.uninstallPlan())
        assertFalse(paths.files.isAbsolute)
    }

    @Test
    fun isolatesDifferentAppIdsAndDataSpaceIds() {
        val paths = DataSpaceLayout.paths(root, AppId("probe"), "id")
        for (other in listOf(
            DataSpaceLayout.paths(root, AppId("probe.other"), "id"),
            DataSpaceLayout.paths(root, AppId("probe"), "id.other"),
        )) {
            assertFalse(paths.instanceRelativePath.startsWith(other.instanceRelativePath))
            assertFalse(other.instanceRelativePath.startsWith(paths.instanceRelativePath))
        }
    }

    @Test
    fun rejectsPathTraversal() {
        for (appId in listOf(".", "..")) {
            assertThrows(IllegalArgumentException::class.java) { DataSpaceLayout.paths(root, AppId(appId), "id") }
        }
        for (dataSpace in listOf("", ".", "..", "../outside", "nested/name", "/absolute", "a\\b")) {
            assertThrows(IllegalArgumentException::class.java) { DataSpaceLayout.paths(root, AppId("probe"), dataSpace) }
        }
        assertThrows(IllegalArgumentException::class.java) { AppId("a/b") }
    }
}
