package dev.agentphone.engine

import dev.agentphone.contracts.AppId
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Paths
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PrivatePathsTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun rejectsEscapesAndRootDeletion() {
        val root = temp.newFolder("private").toPath()
        val sibling = temp.newFolder("private-other").toPath()
        for (path in listOf(Paths.get(""), Paths.get("."), Paths.get("../private-other"), sibling)) {
            assertThrows(IllegalArgumentException::class.java) { PrivatePaths.deleteTree(root, path) }
        }
        assertTrue(Files.isDirectory(root))
        assertTrue(Files.isDirectory(sibling))
    }

    @Test
    fun doesNotTraverseSymlinkAncestorsOrChildren() {
        val root = temp.newFolder("private").toPath()
        val outside = temp.newFolder("outside").toPath()
        val marker = Files.createFile(outside.resolve("keep"))
        Files.createSymbolicLink(root.resolve("escape"), outside)
        assertThrows(IOException::class.java) { PrivatePaths.deleteTree(root, Paths.get("escape", "keep")) }

        val instance = Files.createDirectory(root.resolve("instance"))
        Files.createSymbolicLink(instance.resolve("escape"), outside)
        PrivatePaths.deleteTree(root, Paths.get("instance"))
        assertFalse(Files.exists(instance))
        assertTrue(Files.exists(marker))
    }

    @Test
    fun sameDataNamesAreIndependentAndRevokeDeletesOnlyTargetInstance() {
        val root = temp.newFolder("private")
        val data = DataSpaceManager(root)
        val first = data.create(AppId("probe"), "id")
        val second = data.create(AppId("probe.other"), "id")
        val otherId = data.create(AppId("probe"), "other-id")
        val firstFile = first.root.resolve(first.files).resolve("same").toFile().apply { writeText("first") }
        val secondFile = second.root.resolve(second.files).resolve("same").toFile().apply { writeText("second") }
        assertEquals("first", firstFile.readText())
        assertEquals("second", secondFile.readText())
        assertTrue(first.directories.all { Files.isDirectory(first.root.resolve(it)) })

        data.revoke(AppId("probe"), "id")
        data.revoke(AppId("probe"), "id")
        assertFalse(Files.exists(first.root.resolve(first.instanceRelativePath)))
        assertEquals("second", secondFile.readText())
        assertTrue(Files.isDirectory(otherId.root.resolve(otherId.files)))
    }
}
