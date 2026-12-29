package dev.agentphone.dsh.runtime

import com.sun.net.httpserver.HttpServer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetSocketAddress
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

class DshSessionWebTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun initialAndReusedProbesUseAnnouncedUrlWithoutFollowingRedirects() {
        for (status in listOf(303, 302)) {
            Fixture(temp.root, status).use { fixture ->
                val result = fixture.start() as SessionResult.Running
                assertEquals(fixture.url, result.webUrl)
                assertSame(result, fixture.start())
                assertEquals(1, fixture.launches)
                assertTrue(fixture.authorized.size >= 2 && fixture.authorized.all { it })
            }
        }
    }

    @Test fun missingAnnouncementTimesOutEvenWhenRootReturnsSuccess() {
        Fixture(temp.root, 200, announce = false).use { fixture ->
            val result = fixture.start() as SessionResult.Failed
            assertEquals("WEB_TIMEOUT", result.code)
            assertTrue(fixture.authorized.isEmpty())
            assertFalse(fixture.alive)
            assertTrue(fixture.mcpClosed)
        }
    }

    @Test fun startFailureIncludesNodeStateErrnoAndWxxHintWithoutCredentials() {
        val root = temp.root
        val node = File(root, "installed/libnode.so")
        val token = "mcp-secret-fixture"
        val manager = DshSessionManager(
            prepare = { PreparationResult.Ready("v2", File(root, "generation"), node,
                File(root, "generation/entry"), File(root, "native-links")) },
            launcher = object : ProcessLauncher {
                override fun launch(runtime: PreparationResult.Ready, layout: RuntimeLayout,
                                    environment: RuntimeEnvironment, port: Int): ProcessHandle =
                    throw IOException("Cannot run ${node.absolutePath}: error=13, Permission denied token=$token")
                override fun webUrl(handle: ProcessHandle) = null
                override fun exitInfo(handle: ProcessHandle) = "exitCode=13"
                override fun stop(handle: ProcessHandle) = Unit
                override fun isAlive(handle: ProcessHandle) = false
            },
            startMcp = { bearer ->
                assertEquals(token, bearer)
                object : DshMcpSession {
                    override val endpoint = "http://127.0.0.1:8081/mcp"
                    override fun verifyTools() = 1
                    override fun close() = Unit
                }
            },
            root = root,
            newToken = { token },
            checkCa = { CaCheck(true, "OK", "") },
        )
        try {
            val result = manager.start().get(5, TimeUnit.SECONDS) as SessionResult.Failed
            assertEquals("start", result.stage)
            assertEquals("START_FAILED", result.code)
            assertTrue(result.message.contains("java.io.IOException"))
            assertTrue(result.message.contains(node.absolutePath))
            assertTrue(result.message.contains("exists=false"))
            assertTrue(result.message.contains("canExecute=false"))
            assertTrue(result.message.contains("length=0"))
            assertTrue(result.message.contains("errno=13"))
            assertTrue(result.message.contains("W^X"))
            assertTrue(result.message.contains("error=13, Permission denied"))
            assertFalse(result.message.contains(token))
            assertTrue(result.message.length <= 3072)
        } finally {
            manager.stop().get(5, TimeUnit.SECONDS)
        }
    }

    private class Fixture(root: File, status: Int, announce: Boolean = true) : AutoCloseable {
        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        private val query = "token=${UUID.randomUUID()}"
        val url = "http://127.0.0.1:${server.address.port}/?$query"
        val authorized = CopyOnWriteArrayList<Boolean>()
        var launches = 0
        var alive = false
        var mcpClosed = false

        init {
            server.createContext("/") { request ->
                val valid = request.requestURI.rawQuery == query
                authorized.add(valid)
                if (valid) request.responseHeaders.set("Location", "/")
                request.sendResponseHeaders(if (valid || !announce) status else 401, -1)
                request.close()
            }
            server.start()
        }

        private val manager = DshSessionManager(
            prepare = { PreparationResult.Ready("v1", root, File(root, "native/libnode.so"),
                File(root, "entry"), File(root, "native-links")) },
            launcher = object : ProcessLauncher {
                private var polls = 0
                override fun launch(runtime: PreparationResult.Ready, layout: RuntimeLayout,
                                    environment: RuntimeEnvironment, port: Int): ProcessHandle {
                    launches++
                    alive = true
                    return ProcessHandle("test")
                }
                override fun webUrl(handle: ProcessHandle) = url.takeIf { announce && ++polls > 1 }
                override fun isAlive(handle: ProcessHandle) = alive
                override fun exitInfo(handle: ProcessHandle) = "exitCode=1"
                override fun stop(handle: ProcessHandle) { alive = false }
            },
            startMcp = {
                object : DshMcpSession {
                    override val endpoint = "http://127.0.0.1:8081/mcp"
                    override fun verifyTools() = 1
                    override fun close() { mcpClosed = true }
                }
            },
            root = root,
            allocatePort = { server.address.port },
            checkCa = { CaCheck(true, "OK", "") },
            webTimeoutMillis = if (announce) 2_000 else 100,
        )

        fun start() = manager.start().get(5, TimeUnit.SECONDS)

        override fun close() {
            try {
                manager.stop().get(5, TimeUnit.SECONDS)
            } finally {
                server.stop(0)
            }
        }
    }
}
