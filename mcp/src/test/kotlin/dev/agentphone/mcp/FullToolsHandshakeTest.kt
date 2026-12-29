package dev.agentphone.mcp

import dev.agentphone.bridge.*
import dev.agentphone.contracts.AppId
import org.junit.Assert.*
import org.junit.Test
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL

class FullToolsHandshakeTest {
    private val ports = UnavailablePorts()
    private val names = setOf(
        "apps_list", "app_open", "app_install", "app_install_status", "app_uninstall", "app_stop",
        "session_status", "session_close", "ui_snapshot", "ui_inspect", "ui_wait", "ui_click",
        "ui_scroll", "ui_input", "ui_back", "browser_open", "browser_navigate",
        "probe_collect",
    )

    @Test fun loopbackListsAllToolsAndPreservesInstallFailuresAndOperationIds() {
        val registry = ToolRegistry.builtIns(ports, ports, ports, ports, ports)
        registry.register(ToolDescriptor("probe_collect", ContractVersion("1.0"), "读取探针数据",
            JsonSchema(JsonType.OBJECT), SideEffect.READ_ONLY)) { ToolResult(mapOf("claim" to "NOT_CLAIMED")) }
        VerifiedLoopbackMcp(registry, "test-bearer").use { server ->
            assertEquals(names.size, server.verifyTools())
            var session: String? = null
            fun post(method: String, params: Map<String, Any?> = emptyMap()): Map<*, *> {
                val notification = method.startsWith("notifications/")
                // Deliberately reuse the RPC id. It cannot provide operation idempotency.
                val payload = mutableMapOf<String, Any>("jsonrpc" to "2.0", "method" to method, "params" to params)
                if (!notification) payload["id"] = 1
                val connection = URL(server.endpoint).openConnection(Proxy.NO_PROXY) as HttpURLConnection
                return try {
                    connection.requestMethod = "POST"
                    connection.connectTimeout = 2_000
                    connection.readTimeout = 2_000
                    connection.doOutput = true
                    connection.setRequestProperty("Authorization", "Bearer test-bearer")
                    connection.setRequestProperty("Content-Type", "application/json")
                    session?.let { connection.setRequestProperty("Mcp-Session-Id", it) }
                    val body = JsonCodec.stringify(payload).toByteArray()
                    connection.setFixedLengthStreamingMode(body.size)
                    connection.outputStream.use { it.write(body) }
                    assertEquals(if (notification) 202 else 200, connection.responseCode)
                    if (method == "initialize") session = requireNotNull(connection.getHeaderField("Mcp-Session-Id"))
                    if (notification) emptyMap<String, Any>() else {
                        val response = JsonCodec.parse(connection.inputStream.bufferedReader().use { it.readText() }) as Map<*, *>
                        assertFalse(response.containsKey("error"))
                        response["result"] as Map<*, *>
                    }
                } finally {
                    connection.disconnect()
                }
            }

            val version = McpProtocol.SUPPORTED_VERSIONS.first()
            assertEquals(version, post("initialize", mapOf("protocolVersion" to version))["protocolVersion"])
            post("notifications/initialized")
            val tools = post("tools/list")["tools"] as List<*>
            assertEquals(names, tools.map { (it as Map<*, *>)["name"] }.toSet())
            val base = mapOf("appName" to "示例", "source" to "yingyongbao")
            fun install(id: String? = null, inArguments: Boolean = false): Any? {
                val params = mutableMapOf<String, Any>("name" to "app_install", "arguments" to base)
                if (id != null && inArguments) params["arguments"] = base + ("operationId" to id)
                else if (id != null) params["operationId"] = id
                val result = post("tools/call", params)
                assertEquals(true, result["isError"])
                val content = result["structuredContent"] as Map<*, *>
                val text = ((result["content"] as List<*>).single() as Map<*, *>)["text"] as String
                assertEquals(content, JsonCodec.parse(text))
                assertEquals("ENGINE_UNAVAILABLE", content["code"])
                assertEquals("needs_ui_action", content["status"])
                assertEquals("market.test", content["targetAppId"])
                // status2: session is always present, explicit null when none.
                assertTrue(content.containsKey("session"))
                assertNull(content["session"])
                return content["installId"]
            }
            assertNotEquals(install(), install())
            assertEquals(install("same"), install("same", inArguments = true))
            assertEquals(3, ports.installCount)
        }
    }

    private class UnavailablePorts : AppManagerPort, OffscreenSessionManager, GuestBridge, BrowserPort {
        var installCount = 0
        private fun unavailable() = PortResult<Nothing>(code = ErrorCode.ENGINE_UNAVAILABLE, message = "无内核")
        override fun install(request: AppInstallRequest) = InstallOutcome(
            "install-${++installCount}", InstallStatus.NEEDS_UI_ACTION, code = "ENGINE_UNAVAILABLE",
            message = "市场离屏启动失败", targetAppId = AppId("market.test"),
        )
        override fun list(timeoutMillis: Long) = unavailable()
        override fun installStatus(installId: String, timeoutMillis: Long) = unavailable()
        override fun open(appId: AppId?, packageName: String?, timeoutMillis: Long) = unavailable()
        override fun stop(appId: AppId, timeoutMillis: Long) = unavailable()
        override fun uninstall(appId: AppId, timeoutMillis: Long) = unavailable()
        override fun open(request: OpenSessionRequest) = unavailable()
        override fun status(lease: SessionLease, timeoutMillis: Long) = unavailable()
        override fun close(lease: SessionLease, timeoutMillis: Long) = unavailable()
        override fun inspect(request: InspectRequest, timeoutMillis: Long) = unavailable()
        override fun waitFor(request: WaitRequest) = unavailable()
        override fun perform(request: UiActionRequest) = ActionResult.Rejected(ErrorCode.ENGINE_UNAVAILABLE, "无内核")
        override fun open(timeoutMillis: Long) = unavailable()
        override fun navigate(lease: SessionLease, url: String, timeoutMillis: Long) = unavailable()
    }
}
