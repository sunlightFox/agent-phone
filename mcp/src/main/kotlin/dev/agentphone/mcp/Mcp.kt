package dev.agentphone.mcp

import dev.agentphone.bridge.*
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.UUID
import kotlin.concurrent.thread

data class HttpRequest(val method: String, val path: String, val headers: Map<String,String> = emptyMap(), val body: String = "", val remoteAddress: String = "127.0.0.1")
data class HttpResponse(val status: Int, val headers: Map<String,String> = emptyMap(), val body: String = "")

private fun String.hasLineBreak() = '\r' in this || '\n' in this

object Redaction {
    fun token(value: String): String = "<redacted>"
    fun text(value: String, secret: String): String = if (secret.isEmpty()) value else value.replace(secret, "<redacted>")
    fun headers(headers: Map<String, String>, secret: String): Map<String, String> = headers.mapValues { (key, value) ->
        if (key.equals("Authorization", true) || (secret.isNotEmpty() && value.contains(secret))) "<redacted>" else value
    }
}
object ConstantTime { fun equals(a: String, b: String): Boolean { val aa=a.toByteArray(); val bb=b.toByteArray(); var d=aa.size xor bb.size; val n=maxOf(aa.size,bb.size); for(i in 0 until n) d = d or ((if(i<aa.size) aa[i].toInt() else 0) xor (if(i<bb.size) bb[i].toInt() else 0)); return d==0 } }

class McpProtocol(private val registry: ToolRegistry, private val dispatcher: ToolDispatcher, private val bearerToken: String = UUID.randomUUID().toString(), private val sessionIdFactory: () -> String = { UUID.randomUUID().toString() }) {
    companion object { val SUPPORTED_VERSIONS = listOf("2025-03-26", "2024-11-05") }
    private var sessionId: String? = null
    @Volatile private var revoked = false

    @Synchronized internal fun resetSession() { sessionId = null }
    internal fun revoke() { revoked = true }

    @Synchronized fun handle(request: HttpRequest): HttpResponse {
        if (request.headers.any { (key, value) -> key.hasLineBreak() || value.hasLineBreak() }) return HttpResponse(400)
        val auth=request.headers.entries.firstOrNull{it.key.equals("Authorization",true)}?.value
        if(revoked || auth == null || !auth.startsWith("Bearer ") || !ConstantTime.equals(auth.removePrefix("Bearer "), bearerToken)) return HttpResponse(401, mapOf("WWW-Authenticate" to "Bearer"))
        if(request.remoteAddress != "127.0.0.1" && request.remoteAddress != "::1") return HttpResponse(403, body="forbidden")
        val origin=request.headers.entries.firstOrNull{it.key.equals("Origin",true)}?.value
        if(origin != null && !isLoopbackOrigin(origin)) return HttpResponse(403, body="forbidden origin")
        if(request.method.uppercase() != "POST" || request.path != "/mcp") return HttpResponse(404)
        if(request.body.toByteArray().size > 1_048_576) return HttpResponse(413)
        val value=try { JsonCodec.parse(request.body) } catch(_: Exception) { return rpcError(null,-32700,"Parse error") }
        val obj=value as? Map<*,*> ?: return rpcError(null,-32600,"Invalid Request")
        val id=obj["id"]
        if (obj["jsonrpc"] != "2.0" || (obj.containsKey("id") && id !is String && id !is Number && id != null)) return rpcError(id,-32600,"Invalid Request")
        val method=obj["method"] as? String ?: return rpcError(id,-32600,"Invalid Request")
        val notification = !obj.containsKey("id")
        if (notification && method != "notifications/initialized") {
            if (sessionId != null && !matchesSession(request)) return HttpResponse(404, body = "invalid session")
            return HttpResponse(202)
        }
        val rawParams=obj["params"]
        if (rawParams != null && rawParams !is Map<*,*>) return rpcError(id,-32602,"Invalid params")
        val params=(rawParams as? Map<*,*>)?.entries?.associate { it.key.toString() to it.value } ?: emptyMap()
        if(method=="initialize") {
            val requested=params["protocolVersion"] as? String
            val version=if(requested in SUPPORTED_VERSIONS) requested!! else SUPPORTED_VERSIONS.first()
            val newSession = sessionIdFactory()
            if (newSession.hasLineBreak()) return HttpResponse(500)
            sessionId = newSession
            return result(id,mapOf("protocolVersion" to version,"capabilities" to mapOf("tools" to emptyMap<String,Any?>()),"serverInfo" to mapOf("name" to "agent-phone-mcp","version" to "0.1")), mapOf("Mcp-Session-Id" to newSession))
        }
        val activeSession = sessionId ?: return rpcError(id, -32600, "Not initialized")
        if (!matchesSession(request)) return HttpResponse(404, body = "invalid session")
        if (notification) return HttpResponse(202, mapOf("Mcp-Session-Id" to activeSession))
        return when(method) {
            "ping" -> result(id, emptyMap<String,Any?>())
            "tools/list" -> result(id,mapOf("tools" to registry.list().map { mapOf("name" to it.name,"description" to it.description,"inputSchema" to (JsonCodec.parse(it.inputSchema.toJson()) as Map<*,*>)) }))
            "tools/call" -> callTool(id,params)
            else -> rpcError(id,-32601,"Method not found")
        }
    }
    private fun matchesSession(request: HttpRequest): Boolean =
        request.headers.entries.firstOrNull { it.key.equals("Mcp-Session-Id", true) }?.value == sessionId

    private fun callTool(id: Any?, p: Map<String,Any?>): HttpResponse {
        val name=p["name"] as? String ?: return rpcError(id,-32602,"name is required")
        val rawArgs=p["arguments"]
        if (rawArgs != null && rawArgs !is Map<*,*>) return rpcError(id,-32602,"arguments must be an object")
        val args=(rawArgs as? Map<*,*>)?.entries?.associate { it.key.toString() to it.value } ?: emptyMap()
        val supplied = listOfNotNull(p["operationId"], args["operationId"]).distinct()
        if (supplied.size > 1 || supplied.any { it !is String || it.isBlank() }) {
            return rpcError(id, -32602, "Invalid operationId")
        }
        // A JSON-RPC id is only a correlation id. Never deduplicate writes by it.
        val operationId = supplied.firstOrNull() as? String ?: UUID.randomUUID().toString()
        val r = dispatcher.call(ToolCall(name, args, operationId))
        val content = LinkedHashMap(r.content)
        r.code?.let { content["code"] = it.name }
        if (r.isError) {
            when (content["code"]) {
                "UNKNOWN_TOOL" -> return rpcError(id, -32601, "Unknown tool")
                "INVALID_PARAMS" -> return rpcError(id, -32602, "Invalid tool arguments")
            }
        }
        val body=mapOf("content" to listOf(mapOf("type" to "text","text" to JsonCodec.stringify(content))),"isError" to r.isError,"structuredContent" to content)
        return result(id,body)
    }
    private fun isLoopbackOrigin(value:String):Boolean { val uri=try { java.net.URI(value) } catch(_:Exception) { return false }; if (uri.scheme != "http" && uri.scheme != "https") return false; if (uri.rawUserInfo != null || uri.rawPath.isNotEmpty() || uri.rawQuery != null || uri.rawFragment != null) return false; return uri.host in setOf("127.0.0.1","localhost","[::1]","::1") }
    private fun result(id:Any?, value:Any?, headers:Map<String,String> = emptyMap())=HttpResponse(200, mapOf("Content-Type" to "application/json")+headers, JsonCodec.stringify(mapOf("jsonrpc" to "2.0","id" to id,"result" to value)))
    private fun rpcError(id:Any?,code:Int,message:String)=HttpResponse(200,mapOf("Content-Type" to "application/json"),JsonCodec.stringify(mapOf("jsonrpc" to "2.0","id" to id,"error" to mapOf("code" to code,"message" to message))))
}

/** Pure request core is separate from the socket so protocol behavior is unit-testable. */
class StreamableHttpCore(private val protocol: McpProtocol) { fun handle(method:String,path:String,headers:Map<String,String>,body:String,remoteAddress:String="127.0.0.1")=protocol.handle(HttpRequest(method,path,headers,body,remoteAddress)) }
class LoopbackHttpServer(private val core: StreamableHttpCore, private val bodyLimit:Int=1_048_576) {
    @Volatile private var server: ServerSocket? = null
    private val clients = mutableSetOf<Socket>()
    val port: Int get() = server?.localPort ?: -1

    @Synchronized fun start(): Int {
        if (server != null) return port
        val listener = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        server = listener
        thread(isDaemon = true, name = "mcp-loopback") {
            while (!listener.isClosed) {
                val client = try { listener.accept() } catch (_: IOException) { break }
                synchronized(this) {
                    if (server !== listener) client.close()
                    else {
                        clients += client
                        thread(isDaemon = true) {
                            try { handle(client) } finally {
                                synchronized(this) { clients -= client }
                            }
                        }
                    }
                }
            }
        }
        return listener.localPort
    }

    private fun handle(socket: Socket) = socket.use {
        it.soTimeout = 5000
        try {
            val response = try {
                readRequest(it.getInputStream().buffered())
            } catch (_: SocketTimeoutException) {
                HttpResponse(408)
            }
            writeResponse(it, response)
        } catch (_: IOException) {
            // A disconnected client cannot receive a response.
        }
    }

    // Read headers and body from the same byte stream. No character decoder can read ahead into the body.
    private fun readLine(input: InputStream): String? {
        val line = StringBuilder()
        while (line.length <= 8192) {
            when (val byte = input.read()) {
                -1, 10 -> return null
                13 -> return if (input.read() == 10) line.toString() else null
                else -> line.append(byte.toChar())
            }
        }
        return null
    }

    private fun readRequest(input: InputStream): HttpResponse {
        val parts = readLine(input)?.split(' ') ?: return HttpResponse(400)
        if (parts.size != 3) return HttpResponse(400)
        val headers = linkedMapOf<String, String>()
        while (true) {
            val line = readLine(input) ?: return HttpResponse(400)
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon <= 0 || headers.size >= 100) return HttpResponse(400)
            val key = line.substring(0, colon).lowercase()
            if (key.any { it.isWhitespace() } || key == "transfer-encoding") return HttpResponse(400)
            if (headers.put(key, line.substring(colon + 1).trim()) != null) return HttpResponse(400)
        }
        val length = (headers["content-length"] ?: "0").toIntOrNull() ?: return HttpResponse(400)
        if (length < 0) return HttpResponse(400)
        if (length > bodyLimit) return HttpResponse(413)
        val body = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val count = input.read(body, offset, length - offset)
            if (count < 0) return HttpResponse(400)
            offset += count
        }
        return core.handle(parts[0], parts[1], headers, body.toString(Charsets.UTF_8))
    }

    private fun writeResponse(socket: Socket, response: HttpResponse) {
        val invalid = response.headers.any { (key, value) -> key.hasLineBreak() || value.hasLineBreak() }
        val safe = if (invalid) HttpResponse(500) else response
        val reason = when (safe.status) {
            200 -> "OK"
            202 -> "Accepted"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            403 -> "Forbidden"
            404 -> "Not Found"
            408 -> "Request Timeout"
            413 -> "Content Too Large"
            500 -> "Internal Server Error"
            else -> ""
        }
        val bytes = safe.body.toByteArray(Charsets.UTF_8)
        val head = buildString {
            append("HTTP/1.1 ${safe.status} $reason\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n")
            safe.headers.forEach { (key, value) -> append("$key: $value\r\n") }
            append("\r\n")
        }
        val output = socket.getOutputStream()
        output.write(head.toByteArray(Charsets.UTF_8))
        output.write(bytes)
        output.flush()
    }

    @Synchronized fun stop() {
        server?.close()
        server = null
        clients.forEach { runCatching { it.close() } }
        clients.clear()
    }
}
