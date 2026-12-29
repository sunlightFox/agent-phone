package dev.agentphone.dsh.runtime

import java.io.File
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

data class ProcessHandle(val sessionId: String)

interface ProcessLauncher {
    fun launch(runtime: PreparationResult.Ready, layout: RuntimeLayout, environment: RuntimeEnvironment, port: Int): ProcessHandle
    /** 进程尚未输出带令牌的本机地址时返回 null。 */
    fun webUrl(handle: ProcessHandle): String?
    fun stop(handle: ProcessHandle)
    fun isAlive(handle: ProcessHandle): Boolean
}

class NodeLaunchSpec(val argv: List<String>, val cwd: File, val environment: Map<String, String>)

fun nodeLaunchSpec(runtime: PreparationResult.Ready, layout: RuntimeLayout, environment: RuntimeEnvironment, port: Int): NodeLaunchSpec {
    require(port in 1..65535)
    val nodeDir = runtime.nodeFile.absoluteFile.parentFile
    val launchEnvironment = environment.values.toMutableMap().apply {
        // 按运行时代次布局组装默认搜索路径，不检查目录是否存在，保留调用方已提供的值。
        putIfAbsent("PATH", listOf(nodeDir.path, File(runtime.generationDir, "bin").absolutePath)
            .distinct().joinToString(File.pathSeparator))
        putIfAbsent("LD_LIBRARY_PATH", listOf(File(runtime.generationDir, "lib").absolutePath, nodeDir.path)
            .distinct().joinToString(File.pathSeparator))
        put("DSH_WEB_HOST", "127.0.0.1")
        put("DSH_WEB_PORT", port.toString())
    }
    return NodeLaunchSpec(
        listOf(runtime.nodeFile.absolutePath, "--expose-internals", runtime.entryFile.absolutePath,
            "--profile", "web", "--no-open", "--host", "127.0.0.1", "--port", port.toString()),
        layout.workspace,
        launchEnvironment,
    )
}

private val webLine = Regex("""dsh web:[ \t]+(http://127\.0\.0\.1:([0-9]{1,5})/\?token=[A-Za-z0-9._~+/=-]+)""")

internal fun parseWebUrl(line: String, port: Int): String? {
    val match = webLine.matchEntire(line.trim()) ?: return null
    return match.groupValues[1].takeIf { port in 1..65535 && match.groupValues[2] == port.toString() }
}

/** 单个子进程的输出只由日志线程消费，会话线程只读已捕获的地址。 */
internal class NodeOutput(
    private val port: Int,
    private val mcpToken: String,
    private val redact: (String, String) -> String,
) {
    @Volatile var webUrl: String? = null
        private set

    fun consume(line: String): String {
        if (webUrl == null) webUrl = parseWebUrl(line, port)
        // 地址不合法或端口不符也不记录原行。后续日志若回显裸令牌，同样抹去。
        if (line.contains("dsh web:", ignoreCase = true) || line.contains("token=", ignoreCase = true)) {
            return "<redacted>"
        }
        val token = webUrl?.substringAfter("?token=")
        return redact(if (token == null) line else line.replace(token, "<redacted>"), mcpToken)
    }
}

class NodeProcessLauncher(
    private val logDir: File,
    private val redact: (String, String) -> String = { line, token -> line.replace(token, "<redacted>") },
) : ProcessLauncher {
    private class Child(val process: Process, val output: NodeOutput)
    private val processes = ConcurrentHashMap<ProcessHandle, Child>()

    override fun launch(runtime: PreparationResult.Ready, layout: RuntimeLayout, environment: RuntimeEnvironment, port: Int): ProcessHandle {
        val spec = nodeLaunchSpec(runtime, layout, environment, port)
        val token = spec.environment.getValue("MCP_TOKEN")
        val handle = ProcessHandle(UUID.randomUUID().toString())
        check(logDir.isDirectory || logDir.mkdirs())
        val builder = ProcessBuilder(spec.argv).directory(spec.cwd).redirectErrorStream(true)
        builder.environment().apply {
            clear()
            putAll(spec.environment)
        }
        val process = builder.start()
        val output = NodeOutput(port, token, redact)
        processes[handle] = Child(process, output)
        try {
            process.outputStream.close()
            thread(isDaemon = true, name = "dsh-node-log") {
                process.inputStream.use { input ->
                    runCatching { writeLog(input, File(logDir, "node.log"), output) }
                    // 日志写失败后继续排空管道，避免阻塞 Node。
                    runCatching { drain(input) }
                }
            }
        } catch (e: Exception) {
            stop(handle)
            throw e
        }
        return handle
    }

    override fun webUrl(handle: ProcessHandle): String? = processes[handle]?.output?.webUrl

    override fun isAlive(handle: ProcessHandle): Boolean = processes[handle]?.process?.isAlive == true

    override fun stop(handle: ProcessHandle) {
        val process = processes.remove(handle)?.process ?: return
        process.destroy()
        try {
            if (!process.waitFor(750, TimeUnit.MILLISECONDS)) {
                process.destroyForcibly()
                process.waitFor(750, TimeUnit.MILLISECONDS)
            }
        } catch (e: InterruptedException) {
            process.destroyForcibly()
            Thread.currentThread().interrupt()
        }
    }

    internal fun writeLog(stream: InputStream, file: File, output: NodeOutput) {
        // 每轮截断旧日志，最多写 1 MiB。超长行整行丢弃，避免泄露截断处的令牌。
        val line = ByteArray(16 * 1024)
        var used = 0
        var tooLong = false
        var budget = 1024 * 1024
        // 日志不可写或达到上限时，仍需从同一条管道等到 Web 地址。
        runCatching { file.outputStream().buffered() }.getOrNull().use { out ->
            val input = stream.buffered()
            while (output.webUrl == null || (out != null && budget > 0)) {
                val next = input.read()
                if (next == -1 || next == 10) {
                    if (!tooLong && (used > 0 || next == 10)) {
                        val safe = output.consume(String(line, 0, used, Charsets.UTF_8))
                        if (out != null && budget > 0) {
                            val bytes = (safe + "\n").toByteArray(Charsets.UTF_8)
                            budget = if (bytes.size <= budget && runCatching { out.write(bytes) }.isSuccess) {
                                budget - bytes.size
                            } else 0
                        }
                    }
                    if (next == -1) return
                    tooLong = false
                    used = 0
                } else if (used < line.size) {
                    line[used++] = next.toByte()
                } else {
                    tooLong = true
                }
            }
            drain(input)
        }
    }

    private fun drain(input: InputStream) {
        val buffer = ByteArray(8192)
        while (input.read(buffer) >= 0) Unit
    }
}
