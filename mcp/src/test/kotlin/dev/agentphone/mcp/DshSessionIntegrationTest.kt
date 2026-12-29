package dev.agentphone.mcp

import com.sun.net.httpserver.HttpServer
import dev.agentphone.bridge.*
import dev.agentphone.dsh.runtime.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class DshSessionIntegrationTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun handshakeSupportsFormalClientAndRequiresBearer() {
        Fixture(temp.root).use { fixture ->
            val running = fixture.start()
            assertEquals(1, running.toolCount)
            assertEquals(ModelReadiness.UNVERIFIED, running.modelReadiness)
            assertEquals(401, post(fixture.endpoint, "invalid", "initialize").first)
            val (status, session) = post(fixture.endpoint, fixture.token, "initialize")
            assertEquals(200, status)
            assertNotNull(session)
            assertEquals(202, post(fixture.endpoint, fixture.token, "notifications/initialized", session).first)
            assertEquals(200, post(fixture.endpoint, fixture.token, "tools/list", session).first)
            val endpoint = fixture.endpoint
            val token = fixture.token
            fixture.manager.stop().get(5, TimeUnit.SECONDS)
            assertThrows(IOException::class.java) { post(endpoint, token, "initialize") }
            fixture.start()
            assertEquals(401, post(fixture.endpoint, token, "initialize").first)
        }
    }

    @Test fun joinsClicksAndReusesSessionUntilDeath() {
        Fixture(temp.root, gated = true).use { fixture ->
            val first = fixture.manager.start()
            assertTrue(fixture.launchEntered.await(5, TimeUnit.SECONDS))
            assertSame(first, fixture.manager.start())
            fixture.resumeLaunch.countDown()
            val original = first.get(5, TimeUnit.SECONDS) as SessionResult.Running
            assertEquals(original, fixture.start())
            assertEquals(1, fixture.launches)
            val oldEndpoint = fixture.endpoint
            val oldToken = fixture.token
            fixture.alive = false
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (fixture.manager.status !is SessionResult.Failed && System.nanoTime() < deadline) Thread.sleep(25)
            val died = fixture.manager.status as SessionResult.Failed
            assertEquals("PROCESS_DIED", died.code)
            assertTrue(died.message.contains("exitCode=127"))
            assertTrue(died.message.contains("libcrypto.so.4"))
            assertFalse(died.message.contains(oldToken))
            assertFalse(died.message.contains("fixture-1"))
            assertThrows(IOException::class.java) { post(oldEndpoint, oldToken, "initialize") }
            assertNotEquals(original.sessionId, fixture.start().sessionId)
            assertEquals(2, fixture.launches)
        }
    }

    @Test fun webTimeoutClosesProcessAndMcp() {
        Fixture(temp.root, web = false).use { fixture ->
            val result = fixture.manager.start().get(5, TimeUnit.SECONDS) as SessionResult.Failed
            assertEquals("web", result.stage)
            assertEquals("WEB_TIMEOUT", result.code)
            assertFalse(fixture.alive)
            assertThrows(IOException::class.java) { post(fixture.endpoint, fixture.token, "initialize") }
        }
    }

    @Test fun webRedirectIsReadyWithoutFollowingLocation() {
        Fixture(temp.root, webStatus = 302).use { fixture ->
            val running = fixture.start()
            assertTrue(fixture.alive)
            assertEquals(running, fixture.start())
            assertEquals(1, fixture.launches)
        }
    }

    @Test fun missingAssetsNeverStartMcpOrNode() {
        Fixture(temp.root, missing = true).use { fixture ->
            val result = fixture.manager.start().get(5, TimeUnit.SECONDS) as SessionResult.Failed
            assertEquals("RUNTIME_MISSING", result.code)
            assertEquals(0, fixture.launches)
            assertEquals("", fixture.endpoint)
        }
    }

    @Test fun commandPassesTokenOnlyInEnvironment() {
        val root = temp.root
        val generation = File(root, "generation")
        val runtime = ready(root)
        val layout = RuntimeLayout(File(root, "home"), generation, File(root, "work"), File(root, "tmp"))
        val token = "test-token"
        val endpoint = "http://127.0.0.1:8000/mcp"
        val environment = buildEnvironment(layout, endpoint, token)
        val spec = nodeLaunchSpec(runtime, layout, environment, 8080)
        assertEquals(listOf(runtime.nodeFile.absolutePath, "--expose-internals", runtime.entryFile.absolutePath,
            "--profile", "web", "--no-open", "--host", "127.0.0.1", "--port", "8080"), spec.argv)
        assertFalse(spec.argv.any { token in it || endpoint in it })
        assertEquals(layout.workspace, spec.cwd)
        assertEquals(token, spec.environment["MCP_TOKEN"])
        assertEquals(endpoint, spec.environment["MCP_ENDPOINT"])
        assertEquals(File(generation, "ca/ca-bundle.pem").path, spec.environment["NODE_EXTRA_CA_CERTS"])
        assertEquals(spec.environment["NODE_EXTRA_CA_CERTS"], spec.environment["SSL_CERT_FILE"])
        assertEquals("danger-full-access", spec.environment["DSH_PERMISSION_MODE"])
        assertEquals("8080", spec.environment["DSH_WEB_PORT"])
        assertEquals(listOf(runtime.nodeFile.parentFile.absolutePath, runtime.nativeLinks.absolutePath,
            File(generation, "bin").absolutePath),
            spec.environment.getValue("PATH").split(File.pathSeparator))
        assertEquals(listOf(runtime.nodeFile.parentFile.absolutePath, runtime.nativeLinks.absolutePath),
            spec.environment.getValue("LD_LIBRARY_PATH").split(File.pathSeparator))

        val searchPaths = mapOf("PATH" to "/custom/bin", "LD_LIBRARY_PATH" to "/custom/lib")
        val custom = nodeLaunchSpec(runtime, layout, RuntimeEnvironment(environment.values + searchPaths), 8080)
        assertEquals(listOf(runtime.nodeFile.parentFile.absolutePath, runtime.nativeLinks.absolutePath,
            File(generation, "bin").absolutePath, "/custom/bin"),
            custom.environment.getValue("PATH").split(File.pathSeparator))
        assertEquals(listOf(runtime.nodeFile.parentFile.absolutePath, runtime.nativeLinks.absolutePath, "/custom/lib"),
            custom.environment.getValue("LD_LIBRARY_PATH").split(File.pathSeparator))
    }

    private class Fixture(
        root: File,
        gated: Boolean = false,
        web: Boolean = true,
        missing: Boolean = false,
        webStatus: Int = 200,
    ) : AutoCloseable {
        val launchEntered = CountDownLatch(1)
        val resumeLaunch = CountDownLatch(if (gated) 1 else 0)
        @Volatile var alive = false
        var launches = 0
        var endpoint = ""
        var token = ""
        private var webServer: HttpServer? = null
        private val noWeb = if (web) null else ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))
        val manager = DshSessionManager(
            prepare = { if (missing) PreparationResult.Failed("asset", "RUNTIME_MISSING", "asset", true) else ready(root) },
            launcher = object : ProcessLauncher {
                private var address: String? = null

                override fun launch(runtime: PreparationResult.Ready, layout: RuntimeLayout, environment: RuntimeEnvironment, port: Int): ProcessHandle {
                    launches++
                    launchEntered.countDown()
                    check(resumeLaunch.await(5, TimeUnit.SECONDS))
                    val query = "token=fixture-$launches"
                    address = "http://127.0.0.1:$port/?$query"
                    if (web) {
                        val server = HttpServer.create(InetSocketAddress("127.0.0.1", port), 0)
                        server.createContext("/") { exchange ->
                            val status = if (exchange.requestURI.rawQuery == query) webStatus else 401
                            if (status == 302) exchange.responseHeaders.set("Location", "/login")
                            exchange.sendResponseHeaders(status, -1)
                            exchange.close()
                        }
                        server.createContext("/login") { exchange ->
                            exchange.sendResponseHeaders(404, -1)
                            exchange.close()
                        }
                        server.start()
                        webServer = server
                    }
                    alive = true
                    return ProcessHandle("node-$launches")
                }

                override fun stop(handle: ProcessHandle) {
                    address = null
                    alive = false
                    webServer?.stop(0)
                    webServer = null
                }

                override fun isAlive(handle: ProcessHandle) = alive
                override fun webUrl(handle: ProcessHandle) = address
                override fun exitInfo(handle: ProcessHandle) =
                    "exitCode=127\nCANNOT LINK EXECUTABLE libcrypto.so.4 $token fixture-$launches"
            },
            startMcp = { bearer ->
                token = bearer
                val registry = ToolRegistry().apply {
                    register(ToolDescriptor("echo", ContractVersion("1"), "echo", JsonSchema(JsonType.OBJECT), SideEffect.READ_ONLY)) {
                        ToolResult(emptyMap())
                    }
                }
                val server = VerifiedLoopbackMcp(registry, bearer)
                endpoint = server.endpoint
                object : DshMcpSession {
                    override val endpoint = server.endpoint
                    override fun verifyTools() = server.verifyTools()
                    override fun close() = server.close()
                }
            },
            root = root,
            redact = Redaction::text,
            allocatePort = { noWeb?.localPort ?: PortAllocator().allocate() },
            checkCa = { CaCheck(true, "OK", "") },
            webTimeoutMillis = if (web) 2_000 else 100,
        )

        fun start() = manager.start().get(5, TimeUnit.SECONDS) as SessionResult.Running

        override fun close() {
            resumeLaunch.countDown()
            manager.stop().get(5, TimeUnit.SECONDS)
            noWeb?.close()
        }
    }

    private companion object {
        fun ready(root: File) = PreparationResult.Ready("r1", File(root, "generation"), File(root, "native/libnode.so"),
            File(root, "generation/entry"), File(root, "native-links"))

        fun post(endpoint: String, token: String, method: String, session: String? = null): Pair<Int, String?> {
            val connection = URL(endpoint).openConnection(Proxy.NO_PROXY) as HttpURLConnection
            return try {
                connection.requestMethod = "POST"
                connection.connectTimeout = 1_000
                connection.readTimeout = 1_000
                connection.doOutput = true
                connection.setRequestProperty("Authorization", "Bearer $token")
                session?.let { connection.setRequestProperty("Mcp-Session-Id", it) }
                val id = if (method.startsWith("notifications/")) "" else """"id":1,"""
                val body = """{"jsonrpc":"2.0",$id"method":"$method"}""".toByteArray()
                connection.setFixedLengthStreamingMode(body.size)
                connection.outputStream.use { it.write(body) }
                connection.responseCode to connection.getHeaderField("Mcp-Session-Id")
            } finally {
                connection.disconnect()
            }
        }
    }
}
