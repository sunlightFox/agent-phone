package dev.agentphone.mcp

import dev.agentphone.bridge.ToolDispatcher
import dev.agentphone.bridge.ToolRegistry
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL

/** 自检会话在返回工具数之前释放，Node 随后建立正式会话。 */
class VerifiedLoopbackMcp(registry: ToolRegistry, private val token: String) : AutoCloseable {
    private val protocol = McpProtocol(registry, ToolDispatcher(registry), token)
    private val server = LoopbackHttpServer(StreamableHttpCore(protocol))
    val endpoint = "http://127.0.0.1:${server.start()}/mcp"

    fun verifyTools(): Int = try {
        val version = McpProtocol.SUPPORTED_VERSIONS.first()
        val initialized = post(mapOf(
            "jsonrpc" to "2.0", "id" to 1, "method" to "initialize", "params" to mapOf(
                "protocolVersion" to version, "capabilities" to emptyMap<String, Any>(),
                "clientInfo" to mapOf("name" to "agent-phone-self-check", "version" to "1"),
            ),
        ))
        check(initialized.status == 200 && initialized.result(1)["protocolVersion"] == version)
        val session = checkNotNull(initialized.session?.takeIf(String::isNotBlank))
        val notification = post(mapOf("jsonrpc" to "2.0", "method" to "notifications/initialized"), session, version)
        check(notification.status == 202 && notification.session == session)
        val listed = post(mapOf("jsonrpc" to "2.0", "id" to 2, "method" to "tools/list"), session, version)
        check(listed.status == 200)
        (listed.result(2)["tools"] as List<*>).size
    } finally {
        protocol.resetSession()
    }

    override fun close() {
        protocol.revoke()
        server.stop()
    }

    private data class Reply(val status: Int, val session: String?, val body: String) {
        fun result(id: Long): Map<*, *> {
            val rpc = JsonCodec.parse(body) as Map<*, *>
            check(rpc["jsonrpc"] == "2.0" && rpc["id"] == id && "error" !in rpc)
            return rpc["result"] as Map<*, *>
        }
    }

    private fun post(body: Map<String, Any>, session: String? = null, version: String? = null): Reply {
        val connection = URL(endpoint).openConnection(Proxy.NO_PROXY) as HttpURLConnection
        return try {
            connection.requestMethod = "POST"
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 2_000
            connection.readTimeout = 2_000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("Accept", "application/json, text/event-stream")
            connection.setRequestProperty("Authorization", "Bearer $token")
            session?.let { connection.setRequestProperty("Mcp-Session-Id", it) }
            version?.let { connection.setRequestProperty("MCP-Protocol-Version", it) }
            val payload = JsonCodec.stringify(body).toByteArray(Charsets.UTF_8)
            connection.setFixedLengthStreamingMode(payload.size)
            connection.outputStream.use { it.write(payload) }
            val status = connection.responseCode
            val response = if (status == 200) connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() } else ""
            Reply(status, connection.getHeaderField("Mcp-Session-Id"), response)
        } finally {
            connection.disconnect()
        }
    }
}
