package dev.agentphone.dsh.runtime

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class RuntimePreparerTest {
    @get:Rule val temp = TemporaryFolder()

    private val files = linkedMapOf("bin/helper" to "tool", "server.js" to "entry", CA_PATH to "test CA", "seed/profile" to "seed")
    private val validCa: (File) -> CaCheck = { CaCheck(true, "OK", "") }
    private val native by lazy { installed("install-1") }

    private fun installed(name: String) = temp.newFolder(name).also { directory ->
        for (file in nativeNames) File(directory, file).writeText("ELF fixture")
        assertTrue(File(directory, "libnode.so").setExecutable(true, true))
    }

    private fun manifest(
        version: String = "r1",
        declared: Map<String, String> = files,
        provides: String = """["tool-document"]""",
    ): String {
        val records = declared.entries.joinToString(",") { (path, data) ->
            val hash = MessageDigest.getInstance("SHA-256").digest(data.toByteArray()).joinToString("") { "%02x".format(it) }
            """{"path":"$path","size":${data.toByteArray().size},"sha256":"$hash"}"""
        }
        return """{"version":"$version","abi":"arm64-v8a","source":"fixture","license":"test",
            "nodePath":"libnode.so","entryPath":"server.js","files":[$records],"executables":["bin/helper"],
            "provides":$provides,"presets":[{"name":"default","references":["tool-document"]}]}"""
    }

    private fun zip(entries: Map<String, String>): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { output ->
            entries.forEach { (name, data) ->
                output.putNextEntry(ZipEntry(name))
                output.write(data.toByteArray())
                output.closeEntry()
            }
        }
        return bytes.toByteArray()
    }

    private fun preparer(
        root: File = temp.root,
        text: String? = manifest(),
        archive: ByteArray? = zip(files),
        abis: List<String> = listOf("arm64-v8a"),
        ca: (File) -> CaCheck = validCa,
        limits: UnpackLimits = UnpackLimits(),
        nativeDir: File? = native,
    ) = RuntimePreparer({ path ->
        when (path) {
            "dsh/manifest.json" -> text?.byteInputStream()
            "dsh/runtime.zip" -> archive?.inputStream()
            else -> null
        }
    }, root, abis, nativeDir, limits, ca)

    @Test fun parserRejectsGarbageTypesAndDuplicateKeys() {
        val text = manifest()
        val parsed = RuntimeManifestParser.parse(text)
        assertEquals("libnode.so", parsed.nodePath)
        assertEquals(files.keys, parsed.files.map { it.path }.toSet())
        for (invalid in listOf(text + "{}", text.replace(""""version":"r1"""", """"version":7"""),
            text.replace(""""version":"r1"""", """"version":"r1","version":"r2""""),
            text.replace(""""size":4""", """"size":04"""))) {
            assertThrows(IllegalArgumentException::class.java) { RuntimeManifestParser.parse(invalid) }
        }
    }

    @Test fun preparesAndReusesGenerationWithoutReadingZipAgain() {
        val archive = zip(files + ("seed/.lock" to "locked"))
        var reads = 0
        val preparer = RuntimePreparer({ path ->
            if (path.endsWith("manifest.json")) manifest().byteInputStream()
            else object : java.io.ByteArrayInputStream(archive) {
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    reads++
                    return super.read(b, off, len)
                }
            }
        }, temp.root, listOf("arm64-v8a", "x86_64"), native, checkCa = validCa)
        val ready = preparer.prepare() as PreparationResult.Ready
        assertEquals(File(native, "libnode.so"), ready.nodeFile)
        assertTrue(ready.nodeFile.canExecute())
        assertEquals(File(ready.generationDir, "server.js"), ready.entryFile)
        assertTrue(File(ready.generationDir, "bin/helper").canExecute())
        for (name in listOf("node", "lib", "libnode.so")) assertFalse(File(ready.generationDir, name).exists())
        val seed = File(temp.root, "home/profile")
        assertEquals("seed", seed.readText())
        assertFalse(File(temp.root, "home/.lock").exists())
        seed.writeText("edited")
        val readsAfterFirst = reads
        assertEquals(ready, preparer.prepare())
        assertEquals(readsAfterFirst, reads)
        assertEquals("seed", seed.readText())
        val backupPrefix = seed.name + ".bak-" +
            MessageDigest.getInstance("SHA-256").digest("edited".toByteArray())
                .joinToString("") { "%02x".format(it) }.take(12)
        val backup = seed.parentFile.listFiles()!!.single { it.name.startsWith(backupPrefix) }
        assertEquals("edited", backup.readText())
        assertEquals("seed", File(ready.generationDir, "seed/profile").readText())
        assertTrue(preparer.isCurrent())
        val restarted = this.preparer(archive = null)
        assertTrue(restarted.isCurrent())
        ready.entryFile.delete()
        assertFalse(preparer.isCurrent())
        assertFalse(restarted.isCurrent())
    }

    @Test fun updatesUneditedSeedsAndLeavesUserSettingsAndCredentialsUntouched() {
        val first = preparer().prepare() as PreparationResult.Ready
        val config = File(temp.root, "home/settings/model.json").apply {
            parentFile.mkdirs()
            writeText("""{"model":"user-model"}""")
        }
        val key = File(temp.root, "home/.credentials").apply { writeText("secret-user-key") }
        val updated = files + ("seed/profile" to "seed-v2")
        val ready = preparer(text = manifest("r2", updated), archive = zip(updated)).prepare() as PreparationResult.Ready
        assertNotEquals(first.generationDir, ready.generationDir)
        assertEquals("seed-v2", File(temp.root, "home/profile").readText())
        val pristineBackupPrefix = "profile.bak-" +
            MessageDigest.getInstance("SHA-256").digest("seed".toByteArray())
                .joinToString("") { "%02x".format(it) }.take(12)
        assertFalse(File(temp.root, "home").listFiles()!!.any { it.name.startsWith(pristineBackupPrefix) })
        assertEquals("""{"model":"user-model"}""", config.readText())
        assertEquals("secret-user-key", key.readText())
    }

    @Test fun backsUpEditedSeedAndMigratesHomesWithoutState() {
        preparer().prepare() as PreparationResult.Ready
        val seed = File(temp.root, "home/profile")
        seed.writeText("manual edit")
        val updated = files + ("seed/profile" to "seed-v2")
        preparer(text = manifest("r2", updated), archive = zip(updated)).prepare() as PreparationResult.Ready
        val digest = MessageDigest.getInstance("SHA-256").digest("manual edit".toByteArray())
            .joinToString("") { "%02x".format(it) }.take(12)
        assertEquals("manual edit", seed.parentFile.listFiles()!!.single { it.name.startsWith("profile.bak-$digest") }.readText())
        assertEquals("seed-v2", seed.readText())

        val oldHome = temp.newFolder("legacy", "home")
        File(oldHome, "profile").writeText("legacy seed")
        val legacyRoot = File(temp.root, "legacy")
        val legacyNative = installed("legacy-native")
        val migrated = RuntimePreparer({ path ->
            when (path) {
                "dsh/manifest.json" -> manifest("r3", updated).byteInputStream()
                "dsh/runtime.zip" -> zip(updated).inputStream()
                else -> null
            }
        }, legacyRoot, listOf("arm64-v8a"), legacyNative, checkCa = validCa).prepare()
        assertTrue(migrated is PreparationResult.Ready)
        val legacy = File(oldHome, "profile")
        val oldDigest = MessageDigest.getInstance("SHA-256").digest("legacy seed".toByteArray())
            .joinToString("") { "%02x".format(it) }.take(12)
        assertEquals("legacy seed", oldHome.listFiles()!!.single { it.name.startsWith("profile.bak-$oldDigest") }.readText())
        assertEquals("seed-v2", legacy.readText())
    }

    @Test fun failedSeedUpdateRestoresEveryOriginalFileAndSeedState() {
        preparer().prepare() as PreparationResult.Ready
        val original = File(temp.root, "home/profile").readText()
        val oldState = File(temp.root, ".seed-state").readText()
        File(temp.root, "home/blocked").mkdir()
        val updated = files + ("seed/profile" to "seed-v2") + ("seed/blocked" to "blocked")
        assertFailure("publish", "PUBLISH_FAILED", preparer(text = manifest("r2", updated), archive = zip(updated)))
        assertEquals(original, File(temp.root, "home/profile").readText())
        assertEquals(oldState, File(temp.root, ".seed-state").readText())
        val backupPrefix = "profile.bak-" +
            MessageDigest.getInstance("SHA-256").digest(original.toByteArray())
                .joinToString("") { "%02x".format(it) }.take(12)
        assertFalse(File(temp.root, "home").listFiles()!!.any { it.name.startsWith(backupPrefix) })
        assertFalse(temp.root.walkTopDown().any { it.name.startsWith(".seed-rollback-") })
    }

    @Test fun assetAbiHashAndCaFailuresAreDistinct() {
        assertFailure("asset", "RUNTIME_MISSING", preparer(text = null))
        assertFailure("asset", "RUNTIME_MISSING", preparer(archive = null))
        assertFailure("verify", "ABI_MISMATCH", preparer(abis = listOf("x86")))
        assertFailure("verify", "HASH_MISMATCH", preparer(archive = zip(files + ("bin/helper" to "oops"))))
        assertFailure("verify", "REQUIRED_EDGE_MISSING", preparer(text = manifest(declared = files - "bin/helper")))
        assertFailure("verify", "NATIVE_LAYOUT_INVALID", preparer(text = manifest().replace("libnode.so", "../node")))
        assertFailure("verify", "NATIVE_LAYOUT_INVALID", preparer(text = manifest(declared = files + ("lib/libz.so.1" to "old"))))
        assertFailure("ca", "CA_MISSING", preparer(text = manifest(declared = files - CA_PATH), archive = zip(files - CA_PATH)))
        assertFailure("ca", "CA_MISSING", preparer(archive = zip(files - CA_PATH)))
        assertFailure("ca", "CA_INVALID", preparer(ca = { validateCa(it) }))
        val preset = assertFailure("preset", "PRESET_REFERENCE_MISSING", preparer(text = manifest(provides = "[]")))
        assertTrue(preset.message.contains("default → tool-document"))
    }

    @Test fun rejectsZipTraversalLinksAndLimits() {
        assertFailure("unpack", "ZIP_PATH_INVALID", preparer(archive = zip(files + ("../escaped" to "no"))))
        assertFalse(File(temp.root, "escaped").exists())
        val linked = zip(files)
        val central = (0 until linked.size - 46).first {
            linked[it] == 0x50.toByte() && linked[it + 1] == 0x4b.toByte() &&
                linked[it + 2] == 1.toByte() && linked[it + 3] == 2.toByte()
        }
        linked[central + 41] = 0xa0.toByte()
        assertFailure("unpack", "ZIP_ENTRY_TYPE", preparer(archive = linked))
        assertFailure("unpack", "ZIP_LIMIT", preparer(limits = UnpackLimits(fileBytes = 3)))
    }

    @Test fun failedPublicationLeavesPreviousGenerationAndCleansStaging() {
        val previous = preparer().prepare() as PreparationResult.Ready
        val blocker = File(temp.root, "home/blocked").apply { mkdir() }
        val added = files + ("seed/new-profile" to "new") + ("seed/blocked" to "new")
        val failed = assertFailure("publish", "PUBLISH_FAILED", preparer(text = manifest("r2", added), archive = zip(added)))
        assertTrue(failed.message.contains("IllegalArgumentException"))
        assertTrue(failed.message.contains(blocker.path))
        assertEquals(previous.generationDir, AtomicGenerationPublisher(File(temp.root, "runtime")).currentGeneration())
        assertTrue(blocker.isDirectory)
        assertFalse(File(temp.root, "home/new-profile").exists())
        assertFalse(File(temp.root, "runtime").listFiles()!!.any { it.name.startsWith(".prepare-") })
    }

    @Test fun replacesFinal1GenerationWithoutTouchingHomeOrWorkspace() {
        val root = temp.root
        val old = temp.newFolder("runtime", "generation-final1")
        File(old, "COMPLETE").writeText("final1")
        File(old, "node").writeText("old")
        File(old, "lib").mkdir()
        File(old, "lib/libcrypto.so.4").writeText("old")
        val oldManifest = manifest("final1", files + ("node" to "old") + ("lib/libcrypto.so.4" to "old"))
            .replace("libnode.so", "node")
        File(old, ".asset-manifest").writeText(MessageDigest.getInstance("SHA-256")
            .digest(oldManifest.toByteArray()).joinToString("") { "%02x".format(it) })
        File(root, "runtime/current").writeText(old.absolutePath)
        val publisher = AtomicGenerationPublisher(File(root, "runtime"))
        assertEquals(old, publisher.currentGeneration())
        val profile = File(temp.newFolder("home"), "settings/model.json").apply {
            parentFile.mkdirs()
            writeText("user config")
        }
        val work = File(temp.newFolder("workspace"), "draft").apply { writeText("user work") }

        val prep = preparer()
        val ready = prep.prepare() as PreparationResult.Ready
        assertNotEquals(old, ready.generationDir)
        assertEquals(ready.generationDir, publisher.currentGeneration())
        assertEquals(ready, prep.prepare())
        assertEquals("entry", ready.entryFile.readText())
        assertFalse(File(ready.generationDir, "node").exists())
        assertFalse(File(ready.generationDir, "lib").exists())
        assertEquals("user config", profile.readText())
        assertEquals("user work", work.readText())
    }

    @Test fun checksAllLibrariesAndRepairsLinksAfterInstallPathChangesEvenOnReuse() {
        val expected = mapOf("node" to "libnode.so", "libz.so.1" to "libz.so", "libssl.so.4" to "libssl.so",
            "libcrypto.so.4" to "libcrypto.so", "libicudata.so.79" to "libicudata.so",
            "libicuuc.so.79" to "libicuuc.so", "libicui18n.so.79" to "libicui18n.so")
        assertEquals(expected.values.toSet() + setOf("libc++_shared.so", "libsqlite3.so", "libcares.so"), nativeNames.toSet())
        val before = preparer().prepare() as PreparationResult.Ready
        val next = installed("install-2")
        assertTrue(native.deleteRecursively())
        val prep = preparer(nativeDir = next)
        val ready = prep.prepare() as PreparationResult.Ready
        assertEquals(before.generationDir, ready.generationDir)
        assertEquals(File(next, "libnode.so"), ready.nodeFile)
        assertEquals(expected.keys, ready.nativeLinks.list()!!.toSet())
        for ((alias, name) in expected) {
            val link = File(ready.nativeLinks, alias).toPath()
            assertEquals(File(next, name).toPath(), Files.readSymbolicLink(link))
        }
        val missing = File(next, "libcares.so")
        assertTrue(missing.delete())
        assertTrue(assertFailure("native", "NATIVE_FILES_INVALID", prep).message.contains(missing.path))
    }

    @Test fun missingOrUnusableNativeNodeExplainsExtractionAndNeverFallsBackToFilesDir() {
        assertFailure("native", "NATIVE_FILES_INVALID", preparer(nativeDir = null))
        val node = File(native, "libnode.so")
        assertTrue(node.setExecutable(false, false))
        val prep = preparer()
        assertTrue(assertFailure("native", "NATIVE_FILES_INVALID", prep).message.contains("canExecute=false"))
        node.writeText("")
        assertTrue(node.setExecutable(true, true))
        assertTrue(assertFailure("native", "NATIVE_FILES_INVALID", prep).message.contains("length=0"))
        assertTrue(node.delete())
        val failed = assertFailure("native", "NATIVE_FILES_INVALID", prep)
        assertTrue(failed.message.contains(node.absolutePath))
        assertTrue(failed.message.contains("exists=false"))
        assertTrue(failed.message.contains("extractNativeLibs=true"))
    }

    @Test fun linkAndAssetFailuresIncludeActualReason() {
        val blocker = File(temp.newFolder("native-links"), "libz.so.1").apply { writeText("keep") }
        val failed = assertFailure("links", "NATIVE_LINK_FAILED", preparer())
        assertTrue(failed.message.contains(blocker.absolutePath))
        assertTrue(failed.message.contains("IllegalArgumentException"))
        assertEquals("keep", blocker.readText())
        val unreadable = RuntimePreparer({ throw IOException("EIO MCP_TOKEN=sensitive") }, temp.root,
            listOf("arm64-v8a"), native)
        val error = assertFailure("asset", "ASSET_READ_FAILED", unreadable)
        assertTrue(error.message.contains("IOException: EIO"))
        assertTrue(error.message.contains("dsh/manifest.json"))
        assertFalse(error.message.contains("sensitive"))
    }

    private fun assertFailure(stage: String, code: String, preparer: RuntimePreparer): PreparationResult.Failed {
        val result = preparer.prepare() as PreparationResult.Failed
        assertEquals(stage, result.stage)
        assertEquals(code, result.code)
        return result
    }
}
