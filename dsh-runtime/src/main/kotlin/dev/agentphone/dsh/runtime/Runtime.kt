package dev.agentphone.dsh.runtime

import dev.agentphone.contracts.AppId
import dev.agentphone.contracts.BuiltInAppIds
import java.io.File
import java.io.IOException
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/** dsh is deliberately represented as an ordinary desktop entry. */
data class DshAppDescriptor(val appId: AppId = BuiltInAppIds.DSH, val displayName: String = "DeepSeek Harness", val icon: String = "builtin:dsh")
fun isDshApp(appId: AppId) = appId == BuiltInAppIds.DSH
fun routeFor(entry: DshAppDescriptor, clicked: AppId): LaunchRoute = if (entry.appId == clicked) LaunchRoute.DSH_WEB else LaunchRoute.ORDINARY
enum class LaunchRoute { ORDINARY, DSH_WEB }

data class RuntimeManifest(
    val version: String, val abi: String, val files: List<RuntimeFile>, val source: String, val license: String,
    val nodePath: String = "", val entryPath: String = "", val executables: List<String> = emptyList(),
    val provides: List<String> = emptyList(), val presets: List<Preset> = emptyList(),
)
data class RuntimeFile(val path:String,val size:Long,val sha256:String)
data class ManifestIssue(val path:String,val code:String,val detail:String)
data class ManifestVerification(val issues:List<ManifestIssue>){val valid get()=issues.isEmpty()}
class ManifestVerifier(private val expectedAbi:String) {
    fun verify(root:File, manifest:RuntimeManifest):ManifestVerification { val issues=mutableListOf<ManifestIssue>(); if(manifest.abi!=expectedAbi)issues+=ManifestIssue("<manifest>","ABI_MISMATCH","${manifest.abi} != $expectedAbi"); if(manifest.files.isEmpty())issues+=ManifestIssue("<manifest>","REQUIRED_EDGE_MISSING","manifest has no files"); for(f in manifest.files){val file=File(root,f.path);if(!file.canonicalFile.toPath().startsWith(root.canonicalFile.toPath())){issues+=ManifestIssue(f.path,"PATH_INVALID","path escapes runtime root");continue};if(!file.isFile){issues+=ManifestIssue(f.path,"MISSING","required asset missing");continue};if(file.length()!=f.size){issues+=ManifestIssue(f.path,"SIZE_MISMATCH","${file.length()} != ${f.size}");continue};val digest=sha256(file);if(!digest.equals(f.sha256,true))issues+=ManifestIssue(f.path,"HASH_MISMATCH","sha256 mismatch")}; return ManifestVerification(issues)}
    private fun sha256(f:File):String { val digest=MessageDigest.getInstance("SHA-256"); f.inputStream().use { input -> val buffer=ByteArray(8192); while(true){val count=input.read(buffer);if(count<0)break;digest.update(buffer,0,count)} }; return digest.digest().joinToString(""){"%02x".format(it)} }
}
class AtomicGenerationPublisher(
    private val root: File,
    private val symlink: (Path, Path) -> Unit = { link, target -> Files.createSymbolicLink(link, target) },
) {
    private val current = File(root, "current")

    fun publish(
        staging: File,
        beforeCommit: (File) -> Unit = {},
        verify: (File) -> ManifestVerification,
    ): Boolean = try {
        publishOrThrow(staging, beforeCommit, verify)
        true
    } catch (_: Exception) {
        false
    }

    internal fun publishOrThrow(
        staging: File,
        beforeCommit: (File) -> Unit,
        verify: (File) -> ManifestVerification,
    ): File {
        fun checkGeneration(directory: File) {
            val issue = verify(directory).issues.firstOrNull() ?: return
            throw IOException("$directory/${issue.path} ${issue.code} ${issue.detail}")
        }
        checkGeneration(staging)
        val entries = staging.listFiles() ?: throw IOException("无法读取暂存目录 $staging")
        Files.createDirectories(root.toPath())
        val target = Files.createTempDirectory(root.toPath(), "generation-${System.currentTimeMillis()}-").toFile()
        val pointer = File(root, ".current-${target.name}")
        try {
            // COMPLETE belongs to the publisher. Never inherit a marker from staging.
            for (entry in entries) {
                if (entry.name != "COMPLETE") entry.copyRecursively(File(target, entry.name))
            }
            checkGeneration(target)
            beforeCommit(target)
            File(target, "COMPLETE").writeText(target.name.removePrefix("generation-"))
            try {
                symlink(pointer.toPath(), target.toPath().fileName)
            } catch (_: Exception) {
                Files.deleteIfExists(pointer.toPath())
                pointer.writeText(target.absolutePath)
            }
            Files.move(pointer.toPath(), current.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            return target
        } catch (e: Exception) {
            pointer.delete()
            target.deleteRecursively()
            throw e
        }
    }

    fun currentGeneration(): File? {
        return try {
            val target = when {
                Files.isSymbolicLink(current.toPath()) ->
                    root.toPath().resolve(Files.readSymbolicLink(current.toPath())).toFile().canonicalFile
                current.isFile -> root.resolve(current.readText().trim()).canonicalFile
                else -> return null
            }
            target.takeIf {
                it.parentFile == root.canonicalFile && it.name.startsWith("generation-") && File(it, "COMPLETE").isFile
            }
        } catch (_: IOException) {
            null
        }
    }
}

data class RuntimeLayout(val home:File,val runtime:File,val workspace:File,val tmp:File){fun create(){listOf(home,runtime,workspace,tmp).forEach{it.mkdirs()}}}
class RuntimeEnvironment(val values: Map<String, String>) {
    init { require(values["NODE_TLS_REJECT_UNAUTHORIZED"] != "0") }
}
/** Validate the bundle with validateCa before preparing the launch environment. */
fun buildEnvironment(layout: RuntimeLayout, endpoint: String, token: String): RuntimeEnvironment {
    val uri = URI.create(endpoint)
    require(uri.scheme?.lowercase() in setOf("http", "https") && uri.rawUserInfo == null &&
        uri.host?.lowercase() in setOf("127.0.0.1", "localhost", "[::1]", "::1")) {
        "MCP endpoint must be a loopback HTTP(S) URL"
    }
    layout.create()
    val ca = File(layout.runtime, CA_PATH).path
    return RuntimeEnvironment(mapOf(
        "DSH_HOME" to layout.home.path,
        "HOME" to layout.home.path,
        "TMPDIR" to layout.tmp.path,
        "DSH_PERMISSION_MODE" to "danger-full-access",
        // Termux 的共享 OpenSSL 默认指向原安装前缀，和 Node 一起显式使用随包 CA。
        "NODE_EXTRA_CA_CERTS" to ca,
        "SSL_CERT_FILE" to ca,
        "MCP_ENDPOINT" to endpoint,
        "MCP_TOKEN" to token,
    ))
}

class WorkspaceRegistry(private val root: File) {
    private val sessions = ConcurrentHashMap<String, File>()

    private fun validId(id: String) = id.isNotBlank() && id != "." && ".." !in id && '/' !in id && '\\' !in id

    fun workspace(sessionId: String): File {
        require(validId(sessionId)) { "Invalid workspace session ID" }
        val directory = File(root, sessionId)
        require(!Files.isSymbolicLink(directory.toPath())) { "Workspace cannot be a symbolic link" }
        return sessions.computeIfAbsent(sessionId) {
            Files.createDirectories(directory.toPath())
            directory
        }
    }

    fun snapshot(): Map<String, File> = sessions.toMap()

    fun restore() {
        root.listFiles()?.forEach {
            if (validId(it.name) && !Files.isSymbolicLink(it.toPath()) && it.isDirectory) sessions[it.name] = it
        }
    }
}

data class CaCheck(val ok:Boolean,val code:String,val message:String)
fun validateCa(file: File, nowMillis: Long = System.currentTimeMillis()): CaCheck {
    if (!file.isFile) return CaCheck(false, "CA_MISSING", "CA bundle missing $file")
    if (file.length() == 0L) return CaCheck(false, "CA_EMPTY", "CA bundle empty $file")
    return try {
        val factory = java.security.cert.CertificateFactory.getInstance("X.509")
        val certificates = file.inputStream().use { factory.generateCertificates(it) }
        if (certificates.isEmpty()) return CaCheck(false, "CA_INVALID", "CA bundle contains no certificates $file")
        certificates.forEach { (it as java.security.cert.X509Certificate).checkValidity(java.util.Date(nowMillis)) }
        CaCheck(true, "OK", "CA bundle valid")
    } catch (e: Exception) {
        val code = if (e is java.security.cert.CertificateExpiredException) "CA_EXPIRED" else "CA_INVALID"
        CaCheck(false, code, safeDiagnostic("$file\n${exceptionDetail(e)}"))
    }
}
data class LinkCopyResult(val usedHardLink:Boolean,val destination:File)
fun linkOrCopy(
    source: File,
    destination: File,
    copy: (File, File) -> Unit = { src, dst -> Files.copy(src.toPath(), dst.toPath(), StandardCopyOption.REPLACE_EXISTING) },
    link: (File, File) -> Unit = { src, dst -> Files.createLink(dst.toPath(), src.toPath()) },
    verify: (File) -> Boolean = { true },
): LinkCopyResult {
    require(source.name != ".lock" && destination.name != ".lock") { "lock files are never copied" }
    val parent = destination.absoluteFile.parentFile
    parent.mkdirs()
    try {
        link(source, destination)
    } catch (_: Exception) {
        val temp = File.createTempFile(".${destination.name}.", ".tmp", parent)
        try {
            copy(source, temp)
            if (!verify(temp)) throw IOException("Fallback copy verification failed")
            Files.move(temp.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            return LinkCopyResult(false, destination)
        } finally {
            temp.delete()
        }
    }

    // Verification failures must never trigger the copy fallback.
    try {
        if (!verify(destination)) throw IOException("Hard link verification failed")
    } catch (failure: Exception) {
        Files.deleteIfExists(destination.toPath())
        if (failure is IOException) throw failure
        throw IOException("Hard link verification failed", failure)
    }
    return LinkCopyResult(true, destination)
}

data class Preset(val name:String,val references:List<String>)
data class PresetIssue(val preset:String,val reference:String)
data class PresetPlan(val provide:List<String>,val consume:List<String>)
fun validatePresets(presets:List<Preset>, available:Set<String>):List<PresetIssue> = presets.flatMap{p->p.references.filter{it !in available}.map{PresetIssue(p.name,it)}}
fun syncPlan(presets:List<Preset>):PresetPlan { val refs=presets.flatMap{it.references}.distinct(); return PresetPlan(refs,presets.map{it.name}) }

data class Migration(val from:Int,val to:Int,val action:(File,File)->Unit)
data class MigrationResult(val success:Boolean,val version:Int,val rolledBack:Boolean)
class MigrationRunner(private val root: File, private val migrations: List<Migration>) {
    fun run(current: Int, target: Int): MigrationResult {
        if (current >= target) return MigrationResult(true, current, false)

        // Plan backwards so every selected step has a complete path to the target.
        val next = mutableMapOf<Int, Migration>()
        for (step in migrations.sortedByDescending { it.from }) {
            if (step.from >= current && step.from < step.to && (step.to == target || step.to in next)) {
                next[step.from] = step
            }
        }
        if (current !in next) return MigrationResult(false, current, false)

        val backup = File(root.parentFile, ".${root.name}.backup-$current")
        if (backup.exists()) backup.deleteRecursively()
        root.copyRecursively(backup, true)
        try {
            var version = current
            while (version < target) {
                val step = next.getValue(version)
                step.action(root, backup)
                version = step.to
            }
            File(root, "VERSION").writeText(version.toString())
        } catch (_: Exception) {
            root.deleteRecursively()
            backup.copyRecursively(root, true)
            return MigrationResult(false, current, true)
        }
        backup.deleteRecursively()
        return MigrationResult(true, target, false)
    }
}

class PortAllocator(private val first:Int=0,private val attempts:Int=5,private val probe:(Int)->Boolean={true}) { fun allocate():Int { repeat(attempts){val p=if(first==0)java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use{it.localPort}else first+it;if(probe(p))return p};throw IOException("No loopback port available") } }
