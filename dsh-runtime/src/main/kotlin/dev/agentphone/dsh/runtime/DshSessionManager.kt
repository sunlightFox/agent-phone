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
) {
    private val worker = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "dsh-session").apply { isDaemon = true }
    }
    private data class Active(val result: SessionResult.Running, val process: ProcessHandle, val mcp: DshMcpSession)
    private var active: Active? = null // 只在 worker 访问。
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
        try {
            if (stopRequested) return cancelled()
            active?.let {
                if (launcher.isAlive(it.process)) {
                    return if (webOk(URL(it.result.webUrl), 500) && launcher.isAlive(it.process)) it.result
                    else if (launcher.isAlive(it.process)) failure("web", "WEB_UNAVAILABLE", "本机 Web 暂时无法连接")
                    else {
                        disposeActive()
                        processDied()
                    }
                }
                disposeActive()
                status = processDied()
            }
            val runtime = when (val result = prepare()) {
                is PreparationResult.Failed -> return SessionResult.Failed(result.stage, result.code, result.message, result.retryable)
                is PreparationResult.Ready -> result
            }
            stage = "ca"
            val ca = checkCa(File(runtime.generationDir, CA_PATH))
            if (!ca.ok) return SessionResult.Failed(stage, ca.code, ca.message, true)
            if (stopRequested) return cancelled()
            stage = "mcp"
            val token = newToken()
            val server = startMcp(token)
            mcp = server
            stage = "handshake"
            val count = server.verifyTools()
            if (count <= 0) return failure(stage, "MCP_NO_TOOLS", "MCP 工具清单为空")
            if (stopRequested) return cancelled()

            stage = "start"
            val port = allocatePort()
            val layout = RuntimeLayout(
                File(root, "home"), runtime.generationDir,
                File(root, "workspace"), File(root, "tmp"),
            )
            val env = buildEnvironment(layout, server.endpoint, token)
            val handle = launcher.launch(runtime, layout, env, port)
            process = handle
            stage = "web"
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(webTimeoutMillis)
            while (!stopRequested) {
                if (!launcher.isAlive(handle)) return processDied()
                val url = launcher.webUrl(handle)
                val remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
                if (remaining <= 0) return failure(stage, "WEB_TIMEOUT",
                    if (url == null) "未在时限内收到本机 Web 鉴权地址" else "本机 Web 未在时限内就绪")
                if (url != null && webOk(URL(url), remaining.coerceIn(1, 250).toInt()) &&
                    launcher.isAlive(handle) && !stopRequested) {
                    val result = SessionResult.Running(url, handle.sessionId, count)
                    val running = Active(result, handle, server)
                    active = running
                    watch(running)
                    return result
                }
                Thread.sleep(remaining.coerceIn(1, 75))
            }
            return cancelled()
        } catch (_: Exception) {
            // 下游异常可能携带请求配置，状态只返回本层已知的事实。
            return when (stage) {
                "handshake" -> failure(stage, "MCP_HANDSHAKE_FAILED", "本机 MCP 握手自检失败")
                "mcp" -> failure(stage, "MCP_START_FAILED", "本机 MCP 无法启动")
                "start" -> failure(stage, "START_FAILED", "无法启动 Node 进程")
                "web" -> failure(stage, "WEB_CHECK_FAILED", "本机 Web 健康检查失败")
                "ca" -> failure(stage, "CA_INVALID", "无法验证运行时 CA")
                else -> failure(stage, "PREPARE_FAILED", "无法准备本机运行时")
            }
        } finally {
            if (active == null) release(mcp, process)
        }
    }

    private fun watch(expected: Active) {
        worker.schedule({
            if (active === expected) {
                if (launcher.isAlive(expected.process)) watch(expected)
                else {
                    disposeActive()
                    status = processDied()
                }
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
    }

    private fun processDied() = failure("process", "PROCESS_DIED", "Node 进程已经退出")
    private fun cancelled() = failure("start", "START_CANCELLED", "启动已取消")
    private fun failure(stage: String, code: String, message: String) = SessionResult.Failed(stage, code, message, true)
}

private fun randomBearer(): String {
    val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
}

private fun webOk(url: URL, timeout: Int): Boolean {
    val connection = url.openConnection(Proxy.NO_PROXY) as HttpURLConnection
    return try {
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        connection.connectTimeout = timeout
        connection.readTimeout = timeout
        connection.responseCode in 200..399
    } catch (_: java.io.IOException) {
        false
    } finally {
        connection.disconnect()
    }
}
