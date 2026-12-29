package dev.agentphone.dsh.runtime

import java.io.File
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

interface DshMcpSession : AutoCloseable {
    val endpoint: String
    fun verifyTools(): Int
}

enum class ModelReadiness { UNVERIFIED }

sealed interface SessionResult {
    /** webUrl 含进程令牌，只存内存，不写日志或错误消息。模型状态只能由 dsh 上游确认。 */
    data class Running(val webUrl: String, val sessionId: String, val toolCount: Int) : SessionResult {
        val modelReadiness: ModelReadiness = ModelReadiness.UNVERIFIED
        override fun toString() = "Running(sessionId=$sessionId, toolCount=$toolCount, modelReadiness=$modelReadiness)"
    }
    data class Failed(val stage: String, val code: String, val message: String, val retryable: Boolean) : SessionResult
}

class DshSessionManager(
    private val prepare: () -> PreparationResult,
    private val launcher: ProcessLauncher,
    private val startMcp: (String) -> DshMcpSession,
    private val root: File,
    private val allocatePort: () -> Int = PortAllocator()::allocate,
    private val newToken: () -> String = ::randomBearer,
    private val checkCa: (File) -> CaCheck = { validateCa(it) },
    private val webTimeoutMillis: Long = 90_000,
    private val redact: (String, String) -> String = ::replaceSecret,
) {
    private val worker = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "dsh-session").apply { isDaemon = true }
    }
    private data class Active(val result: SessionResult.Running, val process: ProcessHandle, val mcp: DshMcpSession)
    private var active: Active? = null // 只在 worker 访问。
    // 与当前进程同寿命，启动、复用和死亡监控共用同一套脱敏值。
    private var mcpToken = ""
    private var webToken = ""
    private var startFlight: CompletableFuture<SessionResult>? = null
    @Volatile private var stopRequested = false
    @Volatile var status: SessionResult? = null
        private set

    @Synchronized
    fun start(): CompletableFuture<SessionResult> {
        startFlight?.let { return it }
        val future = CompletableFuture<SessionResult>()
        startFlight = future
        worker.execute {
            val result = startOnWorker()
            synchronized(this) {
                status = result
                startFlight = null
            }
            future.complete(result)
        }
        return future
    }

    @Synchronized
    fun stop(): CompletableFuture<Unit> {
        stopRequested = true
        val stopped = CompletableFuture<Unit>()
        worker.execute {
            disposeActive()
            status = null
            stopRequested = false
            stopped.complete(Unit)
        }
        return stopped
    }

    private fun startOnWorker(): SessionResult {
        var stage = "prepare"
        var mcp: DshMcpSession? = null
        var process: ProcessHandle? = null
        var node: File? = null
        try {
            if (stopRequested) return cancelled()
            active?.let {
                stage = "web"
                if (launcher.isAlive(it.process)) {
                    val error = webError(URL(it.result.webUrl), 500)
                    if (!launcher.isAlive(it.process)) return processDied(it.process).also { disposeActive() }
                    return if (error == null) it.result
                    else failure(stage, "WEB_UNAVAILABLE", "本机 Web 暂时无法连接\n$error")
                }
                val died = processDied(it.process)
                disposeActive()
                status = died
            }
            stage = "prepare"
            val runtime = when (val result = prepare()) {
                is PreparationResult.Failed -> return failure(result.stage, result.code, result.message, result.retryable)
                is PreparationResult.Ready -> result
            }
            stage = "ca"
            val ca = checkCa(File(runtime.generationDir, CA_PATH))
            if (!ca.ok) return failure(stage, ca.code, ca.message)
            if (stopRequested) return cancelled()
            stage = "mcp"
            mcpToken = newToken()
            val server = startMcp(mcpToken)
            mcp = server
            stage = "handshake"
            val count = server.verifyTools()
            if (count <= 0) return failure(stage, "MCP_NO_TOOLS", "MCP 工具清单为空")
            if (stopRequested) return cancelled()

            node = runtime.nodeFile
            stage = "start"
            val port = allocatePort()
            val layout = RuntimeLayout(
                File(root, "home"), runtime.generationDir,
                File(root, "workspace"), File(root, "tmp"),
            )
            val env = buildEnvironment(layout, server.endpoint, mcpToken)
            val handle = launcher.launch(runtime, layout, env, port)
            process = handle
            stage = "web"
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(webTimeoutMillis)
            var lastError: String? = null
            while (!stopRequested) {
                if (!launcher.isAlive(handle)) return processDied(handle)
                val url = launcher.webUrl(handle)
                if (url != null) webToken = url.substringAfter("?token=", "")
                val remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
                if (remaining <= 0) return failure(stage, "WEB_TIMEOUT",
                    if (url == null) "未在时限内收到本机 Web 鉴权地址"
                    else "本机 Web 未在时限内就绪" + (lastError?.let { "\n$it" } ?: ""))
                if (url != null) lastError = webError(URL(url), remaining.coerceIn(1, 250).toInt())
                if (url != null && lastError == null && launcher.isAlive(handle) && !stopRequested) {
                    val result = SessionResult.Running(url, handle.sessionId, count)
                    val running = Active(result, handle, server)
                    active = running
                    watch(running)
                    return result
                }
                Thread.sleep(remaining.coerceIn(1, 75))
            }
            return cancelled()
        } catch (e: Exception) {
            val (code, summary) = when (stage) {
                "handshake" -> "MCP_HANDSHAKE_FAILED" to "本机 MCP 握手自检失败"
                "mcp" -> "MCP_START_FAILED" to "本机 MCP 无法启动"
                "start" -> return failure(stage, "START_FAILED", startDetail(checkNotNull(node), e))
                "web" -> "WEB_CHECK_FAILED" to "本机 Web 健康检查失败"
                "ca" -> "CA_INVALID" to "无法验证运行时 CA"
                else -> "PREPARE_FAILED" to "无法准备本机运行时"
            }
            return failure(stage, code, "$summary\n${exceptionDetail(e)}")
        } finally {
            if (active == null) release(mcp, process)
        }
    }

    private fun watch(expected: Active) {
        worker.schedule({
            if (active === expected) {
                val failed = try {
                    if (launcher.isAlive(expected.process)) {
                        watch(expected)
                        return@schedule
                    }
                    processDied(expected.process)
                } catch (e: Exception) {
                    failure("process", "PROCESS_CHECK_FAILED", exceptionDetail(e))
                }
                disposeActive()
                status = failed
            }
        }, 500, TimeUnit.MILLISECONDS)
    }

    private fun disposeActive() {
        val previous = active ?: return
        active = null
        release(previous.mcp, previous.process)
    }

    private fun release(mcp: DshMcpSession?, process: ProcessHandle?) {
        runCatching { mcp?.close() }
        runCatching { process?.let(launcher::stop) }
        mcpToken = ""
        webToken = ""
    }

    private fun processDied(handle: ProcessHandle): SessionResult.Failed {
        val details = try {
            val info = launcher.exitInfo(handle)
            if (webToken.isEmpty()) webToken = launcher.webUrl(handle)?.substringAfter("?token=", "").orEmpty()
            info
        } catch (e: Exception) {
            exceptionDetail(e)
        }
        return failure("process", "PROCESS_DIED", "Node 进程已经退出\n$details")
    }

    private fun cancelled() = failure("start", "START_CANCELLED", "启动已取消")
    private fun failure(stage: String, code: String, message: String, retryable: Boolean = true) =
        SessionResult.Failed(stage, code, safeDiagnostic(message, mcpToken, webToken, redact), retryable)
}

private fun randomBearer(): String {
    val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
}

/** null 表示就绪。瞬时连接失败可重试，超时或复用失败时保留最后一次的原因。 */
private fun webError(url: URL, timeout: Int): String? {
    val connection = url.openConnection(Proxy.NO_PROXY) as HttpURLConnection
    return try {
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        connection.connectTimeout = timeout
        connection.readTimeout = timeout
        val status = connection.responseCode
        if (status in 200..399) null else "HTTP $status"
    } catch (e: java.io.IOException) {
        exceptionDetail(e)
    } finally {
        connection.disconnect()
    }
}
