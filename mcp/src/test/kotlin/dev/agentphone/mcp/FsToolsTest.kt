package dev.agentphone.mcp

import dev.agentphone.bridge.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class FsToolsTest {
    @get:Rule val temp = TemporaryFolder()

    private fun fixture(): Fixture {
        val root = temp.newFolder("files")
        File(root, "dsh/home/profiles/web").mkdirs()
        File(root, "dsh/home/AGENTS.md").writeText("container guide")
        File(root, "dsh/home/profiles/web/cordis.patch.yml").writeText("tools: []")
        File(root, "downloads").mkdir()
        File(root, "install-staging").mkdir()
        File(root, "readme.txt").writeText("hello")
        val registry = ToolRegistry().apply { registerFsTools(root) }
        return Fixture(root, ToolDispatcher(registry), registry)
    }

    private data class Fixture(val root: File, val dispatcher: ToolDispatcher, val registry: ToolRegistry) {
        fun call(name: String, vararg args: Pair<String, Any?>) =
            dispatcher.call(ToolCall(name, args.toMap()))
    }

    private fun content(result: ToolResult) = result.content

    @Test fun registersReadOnlyToolsWithClosedSchemasAndEmptyPathListsRoot() {
        val fixture = fixture()
        assertEquals(setOf("fs_list", "fs_read"), fixture.registry.list().map { it.name }.toSet())
        fixture.registry.list().forEach {
            assertEquals(SideEffect.READ_ONLY, it.sideEffect)
            assertFalse(it.inputSchema.additionalProperties)
        }
        val result = fixture.call("fs_list", "path" to "")
        assertFalse(result.isError)
        val entries = content(result)["entries"] as List<*>
        assertEquals(listOf("downloads", "dsh", "install-staging", "readme.txt"),
            entries.map { (it as Map<*, *>)["name"] })
        assertEquals(listOf("dir", "dir", "dir", "file"), entries.map { (it as Map<*, *>)["type"] })
        assertEquals(content(fixture.call("fs_list", "path" to "."))["entries"], entries)
    }

    @Test fun listsChildrenRecursivelyAndStopsAtBoundedTotal() {
        val fixture = fixture()
        val sub = content(fixture.call("fs_list", "path" to "dsh/home/profiles"))
        assertEquals("web", (((sub["entries"] as List<*>).single() as Map<*, *>)["name"]))
        val recursive = content(fixture.call("fs_list", "path" to "dsh", "recursive" to true, "maxDepth" to 4))
        assertTrue((recursive["entries"] as List<*>).any { (it as Map<*, *>)["path"] == "dsh/home/AGENTS.md" })
        assertTrue((recursive["entries"] as List<*>).any { (it as Map<*, *>)["path"] == "dsh/home/profiles/web/cordis.patch.yml" })

        val many = File(fixture.root, "many").apply { mkdir() }
        repeat(1_005) { File(many, "%04d.txt".format(it)).writeText("x") }
        val bounded = content(fixture.call("fs_list", "path" to "many", "recursive" to true))
        assertEquals(1_000, (bounded["entries"] as List<*>).size)
        assertEquals(1_001, bounded["total"])
        assertEquals(false, bounded["totalExact"])
        assertEquals(true, bounded["truncated"])
        val page = content(fixture.call("fs_list", "path" to "many", "offset" to 500))
        assertEquals(500, (page["entries"] as List<*>).size)
        assertEquals(1_005, page["total"])
        assertEquals(1_000, page["nextOffset"])
    }

    @Test fun readsWholeAndUtf8BytePagesWithoutSplittingCharacters() {
        val fixture = fixture()
        val whole = content(fixture.call("fs_read", "path" to "dsh/home/AGENTS.md"))
        assertEquals("container guide", whole["text"])
        assertEquals(false, whole["truncated"])
        File(fixture.root, "utf8.txt").writeText("aéz")
        val first = content(fixture.call("fs_read", "path" to "utf8.txt", "limit" to 2))
        assertEquals("a", first["text"])
        assertEquals(1L, first["nextOffset"])
        assertEquals(true, first["truncated"])
        val second = content(fixture.call("fs_read", "path" to "utf8.txt", "offset" to first["nextOffset"], "limit" to 3))
        assertEquals("éz", second["text"])
        assertEquals(false, second["truncated"])
    }

    @Test fun rejectsBinaryAndMissingFileSuggestsExistingParentEntries() {
        val fixture = fixture()
        File(fixture.root, "nul.bin").writeBytes(byteArrayOf(65, 0, 66))
        File(fixture.root, "bad.bin").writeBytes(byteArrayOf(0xc3.toByte(), 0x28))
        for (name in listOf("nul.bin", "bad.bin")) {
            val result = fixture.call("fs_read", "path" to name)
            assertTrue(result.isError)
            assertEquals("BINARY_FILE", content(result)["code"])
            assertEquals(2L.takeIf { name == "bad.bin" } ?: 3L, content(result)["size"])
            assertFalse(content(result).containsKey("text"))
        }
        val missing = fixture.call("fs_read", "path" to "dsh/home/package.json")
        assertTrue(missing.isError)
        assertEquals("NOT_FOUND", content(missing)["code"])
        assertEquals("dsh/home", content(missing)["parentPath"])
        assertEquals(listOf("profiles", "AGENTS.md"), content(missing)["parentEntries"])
    }

    @Test fun confinesPathsAndRejectsAllSymlinks() {
        val fixture = fixture()
        for (path in listOf("../outside", "dsh/../../outside", File(fixture.root.parentFile, "outside").absolutePath)) {
            val result = fixture.call("fs_list", "path" to path)
            assertTrue(result.isError)
            assertEquals("PATH_DENIED", content(result)["code"])
        }
        val outside = temp.newFile("outside-secret").apply { writeText("private") }
        val escape = File(fixture.root, "escape")
        Files.createSymbolicLink(escape.toPath(), outside.toPath())
        assertEquals("PATH_DENIED", content(fixture.call("fs_read", "path" to "escape"))["code"])
        val inside = File(fixture.root, "internal-link")
        Files.createSymbolicLink(inside.toPath(), File(fixture.root, "readme.txt").toPath())
        assertEquals("PATH_DENIED", content(fixture.call("fs_read", "path" to "internal-link"))["code"])
    }

    @Test fun toolDispatcherValidatesUnknownFieldsAndReadErrorsRemainStructured() {
        val fixture = fixture()
        val invalid = fixture.call("fs_list", "madeUp" to true)
        assertTrue(invalid.isError)
        assertEquals("INVALID_PARAMS", content(invalid)["code"])
        val missing = fixture.call("fs_read", "path" to "absent")
        assertTrue(missing.isError)
        assertEquals("NOT_FOUND", content(missing)["code"])
    }
}
