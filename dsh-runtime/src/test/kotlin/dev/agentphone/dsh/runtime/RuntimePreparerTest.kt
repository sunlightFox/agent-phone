package dev.agentphone.dsh.runtime

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class RuntimePreparerTest {
    @get:Rule val temp = TemporaryFolder()

    private val files = linkedMapOf("bin/node" to "node", "server.js" to "entry", CA_PATH to "test CA", "seed/profile" to "seed")
    private val validCa: (File) -> CaCheck = { CaCheck(true, "OK", "") }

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
            "nodePath":"bin/node","entryPath":"server.js","files":[$records],"executables":["bin/node"],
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
    ) = RuntimePreparer({ path ->
        when (path) {
            "dsh/manifest.json" -> text?.byteInputStream()
            "dsh/runtime.zip" -> archive?.inputStream()
            else -> null
        }
    }, root, abis, limits, ca)

    @Test fun parserRejectsGarbageTypesAndDuplicateKeys() {
        val text = manifest()
        val parsed = RuntimeManifestParser.parse(text)
        assertEquals("bin/node", parsed.nodePath)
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
        }, temp.root, listOf("arm64-v8a", "x86_64"), checkCa = validCa)
        val ready = preparer.prepare() as PreparationResult.Ready
        assertTrue(ready.nodeFile.canExecute())
        val seed = File(temp.root, "home/profile")
        assertEquals("seed", seed.readText())
        assertFalse(File(temp.root, "home/.lock").exists())
        seed.writeText("edited")
        val readsAfterFirst = reads
        assertEquals(ready, preparer.prepare())
        assertEquals(readsAfterFirst, reads)
        assertEquals("edited", seed.readText())
        assertEquals("seed", File(ready.generationDir, "seed/profile").readText())
    }

    @Test fun assetAbiHashAndCaFailuresAreDistinct() {
        assertFailure("asset", "RUNTIME_MISSING", preparer(text = null))
        assertFailure("asset", "RUNTIME_MISSING", preparer(archive = null))
        assertFailure("verify", "ABI_MISMATCH", preparer(abis = listOf("x86")))
        assertFailure("verify", "HASH_MISMATCH", preparer(archive = zip(files + ("bin/node" to "oops"))))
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
        assertFailure("publish", "PUBLISH_FAILED", preparer(text = manifest("r2", added), archive = zip(added)))
        assertEquals(previous.generationDir, AtomicGenerationPublisher(File(temp.root, "runtime")).currentGeneration())
        assertTrue(blocker.isDirectory)
        assertFalse(File(temp.root, "home/new-profile").exists())
        assertFalse(File(temp.root, "runtime").listFiles()!!.any { it.name.startsWith(".prepare-") })
    }

    private fun assertFailure(stage: String, code: String, preparer: RuntimePreparer): PreparationResult.Failed {
        val result = preparer.prepare() as PreparationResult.Failed
        assertEquals(stage, result.stage)
        assertEquals(code, result.code)
        return result
    }
}
