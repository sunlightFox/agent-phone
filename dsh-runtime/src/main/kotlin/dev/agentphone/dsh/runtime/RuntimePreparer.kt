package dev.agentphone.dsh.runtime

import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.ZipFile

sealed interface PreparationResult {
    data class Ready(
        val version: String, val generationDir: File, val nodeFile: File, val entryFile: File,
        val nativeLinks: File,
    ) : PreparationResult
    data class Failed(val stage: String, val code: String, val message: String, val retryable: Boolean) :
        PreparationResult
}

data class UnpackLimits(
    val entries: Int = 40_000,
    val fileBytes: Long = 128L * 1024 * 1024,
    val totalBytes: Long = 320L * 1024 * 1024,
    val zipBytes: Long = 128L * 1024 * 1024,
    val manifestBytes: Long = 8L * 1024 * 1024,
) {
    init { require(entries in 1..65_534 && minOf(fileBytes, totalBytes, zipBytes, manifestBytes) > 0) }
}

class RuntimePreparer(
    private val openAsset: (String) -> InputStream?,
    private val root: File,
    private val supportedAbis: List<String>,
    private val nativeLibraryDir: File?,
    private val limits: UnpackLimits = UnpackLimits(),
    private val checkCa: (File) -> CaCheck = { validateCa(it) },
    private val publish: AtomicGenerationPublisher = AtomicGenerationPublisher(File(root, "runtime")),
) {
    private val runtime = File(root, "runtime")
    private val home = File(root, "home")
    private val nativeLinks = File(root, "native-links")

    /** Desktop restore checks the published generation and installed native files without unpacking. */
    @Synchronized
    fun isCurrent(): Boolean = runCatching {
        val current = publish.currentGeneration() ?: return false
        val marker = File(current, ".asset-manifest")
        if (!marker.isFile || Files.isSymbolicLink(marker.toPath()) || marker.length() != 64L) return false
        val bytes = java.io.ByteArrayOutputStream()
        asset("dsh/manifest.json")?.use { transfer(it, limits.manifestBytes, bytes::write) } ?: return false
        val manifestBytes = bytes.toByteArray()
        val digest = MessageDigest.getInstance("SHA-256").digest(manifestBytes)
            .joinToString("") { "%02x".format(it) }
        if (marker.readText() != digest) return false
        val manifest = RuntimeManifestParser.parse(manifestBytes.toString(Charsets.UTF_8))
        if (manifest.abi != supportedAbis.firstOrNull() || manifest.nodePath != NODE_NAME) return false
        val native = nativeLibraryDir?.takeIf { it.isAbsolute } ?: return false
        checkNativeFiles(native)
        val required = (listOf(manifest.entryPath) + manifest.executables).distinct()
        required.all { relative ->
            val file = File(current, relative)
            !Files.isSymbolicLink(file.toPath()) && file.isFile &&
                file.canonicalFile.toPath().startsWith(current.canonicalFile.toPath()) &&
                (relative !in manifest.executables || file.canExecute())
        }
    }.getOrDefault(false)

    @Synchronized
    fun prepare(): PreparationResult {
        var stage = "asset"
        var scratch: File? = null
        val newSeeds = mutableListOf<File>()
        var committed = false
        try {
            val manifestText = asset("dsh/manifest.json")?.use {
                val bytes = java.io.ByteArrayOutputStream()
                transfer(it, limits.manifestBytes, bytes::write)
                Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes.toByteArray())).toString()
            } ?: return missing("dsh/manifest.json")
            val manifest = RuntimeManifestParser.parse(manifestText)
            val abi = supportedAbis.firstOrNull()
            if (abi == null || manifest.abi != abi) {
                return PreparationResult.Failed("verify", "ABI_MISMATCH",
                    "运行时 ABI ${manifest.abi} 与设备首选 ABI ${abi ?: "未知"} 不符", false)
            }
            val zip = asset("dsh/runtime.zip") ?: return missing("dsh/runtime.zip")
            zip.use {
                val files = manifest.files.associateBy { file -> file.path }
                stage = "verify"
                if (CA_PATH !in files) reject("ca", "CA_MISSING", "清单缺少 $CA_PATH")
                if (manifest.nodePath != NODE_NAME || files.keys.any {
                        it.substringBefore('/') in setOf("node", "lib", NODE_NAME)
                    }) {
                    reject("verify", "NATIVE_LAYOUT_INVALID", "需要 nativeLibraryDir/$NODE_NAME，请重新生成 final2 资产")
                }
                val missing = (listOf(manifest.entryPath) + manifest.executables).distinct()
                    .filterNot(files::containsKey)
                if (missing.isNotEmpty()) reject("verify", "REQUIRED_EDGE_MISSING", missing.joinToString())
                require(manifest.files.size <= limits.entries)
                stage = "native"
                val native = nativeLibraryDir?.takeIf { it.isAbsolute }
                    ?: reject(stage, "NATIVE_FILES_INVALID", "nativeLibraryDir=$nativeLibraryDir 无效，$EXTRACTION_HINT")
                checkNativeFiles(native)
                stage = "links"
                prepareNativeLinks(nativeLinks, native)
                val node = File(native, NODE_NAME)

                stage = "verify"
                val digest = MessageDigest.getInstance("SHA-256").digest(manifestText.toByteArray())
                    .joinToString("") { byte -> "%02x".format(byte) }
                val verifier = ManifestVerifier(abi)
                val current = publish.currentGeneration()
                val currentIsValid = current != null &&
                    runCatching { isCurrent(current, digest, manifest, verifier) }.getOrDefault(false)
                if (current != null && currentIsValid) {
                    checkDependencies(current, manifest)
                    stage = "publish"
                    seedHome(current, manifest, newSeeds)
                    committed = true
                    return ready(current, manifest, node)
                }

                stage = "unpack"
                Files.createDirectories(runtime.toPath())
                val work = Files.createTempDirectory(runtime.toPath(), ".prepare-").toFile()
                scratch = work
                val archive = File(work, "runtime.zip")
                archive.outputStream().use { output -> transfer(zip, limits.zipBytes, output::write) }
                val staging = File(work, "staging")
                Files.createDirectory(staging.toPath())
                unpack(archive, staging, files.keys)

                stage = "verify"
                val verification = verifier.verify(staging, manifest)
                if (!verification.valid) {
                    val issue = verification.issues.first()
                    val code = if (issue.path == CA_PATH && issue.code == "MISSING") "CA_MISSING" else issue.code
                    reject(if (code == "CA_MISSING") "ca" else "verify", code,
                        verification.issues.joinToString("；") { "${it.path} ${it.code}: ${it.detail}" })
                }
                checkDependencies(staging, manifest)
                makeExecutable(staging, manifest)
                File(staging, ".asset-manifest").writeText(digest)

                stage = "publish"
                val generation = publish.publishOrThrow(staging, beforeCommit = { target ->
                    // 复制代次后重新设置模式，再准备可写 home。
                    makeExecutable(target, manifest)
                    seedHome(target, manifest, newSeeds)
                }) { verifier.verify(it, manifest) }
                committed = true
                return ready(generation, manifest, node)
            }
        } catch (e: PreparationException) {
            return e.failure.copy(message = safeDiagnostic("${e.javaClass.simpleName}: ${e.failure.message}"))
        } catch (e: Exception) {
            val code = when (stage) {
                "asset" -> "MANIFEST_INVALID"
                "native" -> "NATIVE_FILES_INVALID"
                "links" -> "NATIVE_LINK_FAILED"
                "unpack" -> "UNPACK_FAILED"
                "verify" -> "VERIFY_FAILED"
                else -> "PUBLISH_FAILED"
            }
            return PreparationResult.Failed(stage, code, safeDiagnostic(exceptionDetail(e)), true)
        } finally {
            if (!committed) newSeeds.asReversed().forEach { it.delete() }
            scratch?.deleteRecursively()
        }
    }

    private fun isCurrent(dir: File, digest: String, manifest: RuntimeManifest, verifier: ManifestVerifier): Boolean {
        val marker = File(dir, ".asset-manifest")
        if (Files.isSymbolicLink(marker.toPath()) || !marker.isFile || marker.length() != 64L ||
            marker.readText() != digest) return false
        val declared = manifest.files.mapTo(mutableSetOf("COMPLETE", ".asset-manifest")) { it.path }
        fun cleanTree(directory: File): Boolean = directory.listFiles()?.all {
            when {
                Files.isSymbolicLink(it.toPath()) -> false
                it.isDirectory -> cleanTree(it)
                else -> it.isFile && it.relativeTo(dir).invariantSeparatorsPath in declared
            }
        } ?: false
        val clean = cleanTree(dir)
        return clean && verifier.verify(dir, manifest).valid &&
            manifest.executables.all { File(dir, it).canExecute() }
    }

    private fun checkDependencies(dir: File, manifest: RuntimeManifest) {
        val ca = checkCa(File(dir, CA_PATH))
        if (!ca.ok) reject("ca", ca.code, ca.message)
        val plan = syncPlan(manifest.presets)
        val available = manifest.provides.toSet()
        if (!available.containsAll(plan.provide)) {
            val missing = validatePresets(manifest.presets, available)
            reject("preset", "PRESET_REFERENCE_MISSING", missing.joinToString("；") { "${it.preset} → ${it.reference}" })
        }
    }

    private fun makeExecutable(dir: File, manifest: RuntimeManifest) {
        for (path in manifest.executables.distinct()) {
            if (!File(dir, path).setExecutable(true, true)) {
                reject("verify", "EXECUTABLE_MODE_FAILED", "无法设置执行位：$path")
            }
        }
    }

    private fun seedHome(dir: File, manifest: RuntimeManifest, created: MutableList<File>) {
        Files.createDirectories(home.toPath())
        require(!Files.isSymbolicLink(home.toPath())) { "home 不能是符号链接" }
        for (file in manifest.files.filter { it.path.startsWith("seed/") }) {
            val destination = File(home, file.path.removePrefix("seed/"))
            var parent = destination
            while (parent != home) {
                require(!Files.isSymbolicLink(parent.toPath())) { "种子目标不能是符号链接" }
                parent = parent.parentFile
            }
            if (destination.isFile) continue
            require(!destination.exists()) { "种子目标已存在且不是文件 $destination" }
            Files.createDirectories(destination.parentFile.toPath())
            val temporary = File.createTempFile(".seed-", ".tmp", destination.parentFile)
            try {
                // 可写种子使用独立 inode，后续写入不会破坏运行时代次。
                Files.copy(File(dir, file.path).toPath(), temporary.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                linkOrCopy(temporary, destination) { candidate ->
                    ManifestVerifier(manifest.abi).verify(candidate.parentFile,
                        manifest.copy(files = listOf(file.copy(path = candidate.name)))).valid
                }
                created += destination
            } finally {
                temporary.delete()
            }
        }
    }

    private fun unpack(archive: File, staging: File, declared: Set<String>) {
        val entryCount = checkZipDirectory(archive, limits.entries)
        var total = 0L
        val paths = mutableSetOf<String>()
        ZipFile(archive).use { zip ->
            require(zip.size() == entryCount) { "ZIP 条目数不一致" }
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                val path = if (entry.isDirectory) entry.name.removeSuffix("/") else entry.name
                if (!validAssetPath(path) || !paths.add(path)) reject("unpack", "ZIP_PATH_INVALID", "ZIP 路径无效或重复")
                if (lockPath(path)) continue
                val target = File(staging, path)
                if (entry.isDirectory) {
                    require(entry.size == 0L) { "ZIP 目录条目含数据" }
                    Files.createDirectories(target.toPath())
                    continue
                }
                if (path !in declared) reject("unpack", "ZIP_UNDECLARED_FILE", "ZIP 含清单外文件：$path")
                val budget = minOf(limits.fileBytes, limits.totalBytes - total)
                if (entry.size !in 0..budget) reject("unpack", "ZIP_LIMIT", "ZIP 展开体积超限")
                Files.createDirectories(target.parentFile.toPath())
                Files.newOutputStream(target.toPath(), java.nio.file.StandardOpenOption.CREATE_NEW,
                    java.nio.file.StandardOpenOption.WRITE).use { output ->
                    zip.getInputStream(entry).use { total += transfer(it, budget, output::write) }
                }
            }
        }
    }

    private fun ready(dir: File, manifest: RuntimeManifest, node: File) =
        PreparationResult.Ready(manifest.version, dir, node, File(dir, manifest.entryPath), nativeLinks)

    private fun asset(path: String): InputStream? = try {
        openAsset(path)
    } catch (e: java.io.IOException) {
        reject("asset", "ASSET_READ_FAILED", "无法读取随包运行时资产 $path\n${exceptionDetail(e)}")
    }

    private fun missing(path: String) =
        PreparationResult.Failed("asset", "RUNTIME_MISSING", "随包运行时资产缺失：$path", true)
}

private class PreparationException(val failure: PreparationResult.Failed) : IllegalArgumentException(failure.message)
private fun reject(stage: String, code: String, message: String): Nothing =
    throw PreparationException(PreparationResult.Failed(stage, code, safeDiagnostic(message), true))

private fun transfer(input: InputStream, limit: Long, write: (ByteArray, Int, Int) -> Unit): Long {
    val buffer = ByteArray(32 * 1024)
    var total = 0L
    while (true) {
        val count = input.read(buffer)
        if (count < 0) return total
        require(count <= limit - total) { "资产字节数超限" }
        write(buffer, 0, count)
        total += count
    }
}

/** ZipFile 不公开 Unix 类型位，先验证中央目录再交给 ZipFile 流式解压。 */
private fun checkZipDirectory(archive: File, limit: Int): Int = RandomAccessFile(archive, "r").use { zip ->
    val length = zip.length()
    require(length >= 22) { "ZIP 结束记录缺失" }
    val tailOffset = (length - 65_557).coerceAtLeast(0)
    val tail = ByteArray((length - tailOffset).toInt())
    zip.seek(tailOffset)
    zip.readFully(tail)
    val end = (tail.size - 22 downTo 0).firstOrNull {
        tail.u32(it) == 0x06054b50L && it + 22 + tail.u16(it + 20) == tail.size
    } ?: error("ZIP 结束记录无效")
    val count = tail.u16(end + 10)
    val start = tail.u32(end + 16)
    val centralEnd = tailOffset + end
    require(tail.u16(end + 4) == 0 && tail.u16(end + 6) == 0 && tail.u16(end + 8) == count &&
        count <= limit && start + tail.u32(end + 12) == centralEnd) { "ZIP 中央目录不受支持或超限" }
    zip.seek(start)
    val header = ByteArray(46)
    repeat(count) {
        require(zip.filePointer + header.size <= centralEnd) { "ZIP 中央目录截断" }
        zip.readFully(header)
        require(header.u32(0) == 0x02014b50L && header.u16(34) == 0) { "ZIP 条目头无效" }
        val kind = (header.u32(38) ushr 28).toInt()
        if (kind !in setOf(0, 4, 8)) reject("unpack", "ZIP_ENTRY_TYPE", "ZIP 含符号链接或特殊文件")
        zip.seek(zip.filePointer + header.u16(28) + header.u16(30) + header.u16(32))
    }
    require(zip.filePointer == centralEnd) { "ZIP 中央目录长度无效" }
    count
}

private fun ByteArray.u16(i: Int) = (this[i].toInt() and 255) or ((this[i + 1].toInt() and 255) shl 8)
private fun ByteArray.u32(i: Int) = u16(i).toLong() or (u16(i + 2).toLong() shl 16)
