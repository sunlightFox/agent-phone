package dev.agentphone.mcp
import dev.agentphone.bridge.*
import org.junit.Assert.*
import org.junit.Test
import java.net.Socket
class McpTest {
 private fun protocol():McpProtocol { val r=ToolRegistry();r.register(ToolDescriptor("echo",ContractVersion("1"),"echo",JsonSchema(JsonType.OBJECT,mapOf("value" to JsonSchema(JsonType.STRING)),setOf("value")),SideEffect.READ_ONLY)){ToolResult(mapOf("value" to it.arguments["value"]))}; return McpProtocol(r,ToolDispatcher(r),"tok") }
 private fun init(p:McpProtocol):String {val h=mapOf("Authorization" to "Bearer tok"); val x=p.handle(HttpRequest("POST","/mcp",h,"{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"unknown\"}}"));assertEquals(200,x.status);return x.headers["Mcp-Session-Id"]!!}
 @Test fun negotiatesAndListsTools(){val p=protocol();val s=init(p);val h=mapOf("Authorization" to "Bearer tok","Mcp-Session-Id" to s);val x=p.handle(HttpRequest("POST","/mcp",h,"{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}"));assertTrue(x.body.contains("echo"));assertTrue(x.body.contains("inputSchema"))}
 @Test fun authOriginAndErrors(){val p=protocol();assertEquals(401,p.handle(HttpRequest("POST","/mcp",emptyMap(),"{}" )).status);assertEquals(403,p.handle(HttpRequest("POST","/mcp",mapOf("Authorization" to "Bearer tok","Origin" to "https://evil"),"{}" )).status); val x=p.handle(HttpRequest("POST","/mcp",mapOf("Authorization" to "Bearer tok"),"{"));assertTrue(x.body.contains("-32700"))}
 @Test fun jsonRejectsTrailingGarbageAndRedacts(){assertThrows(JsonParseException::class.java){JsonCodec.parse("{}x")};assertEquals("Bearer <redacted>",Redaction.text("Bearer secret","secret"))}
 @Test fun toolErrorsMapToRpcCodesAndResultKeepsStructuredError(){
  val p=protocol(); val session=init(p); val h=mapOf("Authorization" to "Bearer tok","Mcp-Session-Id" to session)
  fun send(params:String)=p.handle(HttpRequest("POST","/mcp",h,"{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":$params}"))
  assertTrue(send("{\"name\":\"missing\",\"arguments\":{}}").body.contains("-32601"))
  assertTrue(send("{\"name\":\"echo\",\"arguments\":{\"extra\":true}}").body.contains("-32602"))
  assertTrue(send("{\"name\":\"echo\",\"arguments\":{\"value\":\"ok\"}}").body.contains("structuredContent"))
 }
 @Test fun enforcesSessionAndAcceptsLoopbackOrigin(){
  val p=protocol(); init(p)
  val h=mapOf("Authorization" to "Bearer tok","Mcp-Session-Id" to "wrong","Origin" to "http://localhost:5173")
  assertEquals(404,p.handle(HttpRequest("POST","/mcp",h,"{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}")).status)
 }

 @Test fun initializeReportsLatestSupportedVersionAndNotificationWorks(){
  val p=protocol(); val h=mapOf("Authorization" to "Bearer tok"); val initResponse=p.handle(HttpRequest("POST","/mcp",h,"{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"future\"}}"))
  assertTrue(initResponse.body.contains("2025-03-26")); val session=initResponse.headers["Mcp-Session-Id"]!!
  val n=p.handle(HttpRequest("POST","/mcp",h+mapOf("Mcp-Session-Id" to session),"{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}")); assertEquals(202,n.status)
 }

 @Test fun duplicateKeysAndEmptySecrets() {
  assertThrows(JsonParseException::class.java) { JsonCodec.parse("""{"k":null,"k":1}""") }
  val headers = mapOf("Authorization" to "Bearer tok", "Accept" to "text/plain", "X-Data" to "has tok")
  assertEquals(headers + ("Authorization" to "<redacted>"), Redaction.headers(headers, ""))
  assertEquals("<redacted>", Redaction.headers(headers, "tok")["X-Data"])
 }

 @Test fun unknownNotificationsHaveNoRpcResponse() {
  val p = protocol()
  val headers = mapOf("Authorization" to "Bearer tok", "Mcp-Session-Id" to init(p))
  fun send(body: String) = p.handle(HttpRequest("POST", "/mcp", headers, body))
  val notification = send("""{"jsonrpc":"2.0","method":"notifications/future"}""")
  assertEquals(202, notification.status)
  assertEquals("", notification.body)
  assertTrue(send("""{"jsonrpc":"2.0","id":7,"method":"notifications/future"}""").body.contains("-32601"))
  assertTrue(send("""{"jsonrpc":"2.0","id":null,"method":"future"}""").body.contains("-32601"))
 }

 @Test fun dispatcherErrorsUseContentCodeAndRetainExecutionErrors() {
  val registry = ToolRegistry()
  registry.register(ToolDescriptor("write", ContractVersion("1"), "write", JsonSchema(JsonType.OBJECT), SideEffect.UI_WRITE)) {
   ToolResult(emptyMap(), isError = true, code = ErrorCode.TIMEOUT)
  }
  val p = McpProtocol(registry, ToolDispatcher(registry), "tok")
  val headers = mapOf("Authorization" to "Bearer tok", "Mcp-Session-Id" to init(p))
  fun call(params: String): Map<*, *> {
   val body = """{"jsonrpc":"2.0","id":4,"method":"tools/call","params":$params}"""
   return JsonCodec.parse(p.handle(HttpRequest("POST", "/mcp", headers, body)).body) as Map<*, *>
  }
  val error = call("""{"name":"write","operationId":42}""")["error"] as Map<*, *>
  assertEquals(-32602L, error["code"])
  val generated = call("""{"name":"write"}""")["result"] as Map<*, *>
  assertEquals("TIMEOUT", (generated["structuredContent"] as Map<*, *>)["code"])
  val result = call("""{"name":"write","operationId":"op1"}""")["result"] as Map<*, *>
  assertEquals(true, result["isError"])
  assertEquals("TIMEOUT", (result["structuredContent"] as Map<*, *>)["code"])
 }

 private fun exchange(port: Int, body: String, headers: String = "Authorization: Bearer tok\r\n", path: String = "/mcp"): String =
  Socket("127.0.0.1", port).use { socket ->
   socket.soTimeout = 3000
   val bytes = body.toByteArray(Charsets.UTF_8)
   val out = socket.getOutputStream()
   out.write(("POST $path HTTP/1.1\r\n" + headers + "Content-Length: ${bytes.size}\r\n\r\n").toByteArray())
   out.write(bytes)
   out.flush()
   socket.getInputStream().readBytes().toString(Charsets.UTF_8)
  }

 @Test fun httpReadsUtf8ByByteCountAndReportsStatusReasons() {
  val server = LoopbackHttpServer(StreamableHttpCore(protocol()))
  val port = server.start()
  try {
   val response = exchange(port, """{"jsonrpc":"2.0","id":"中文🌐","method":"initialize"}""")
   assertTrue(response.startsWith("HTTP/1.1 200 OK\r\n"))
   val body = response.substringAfter("\r\n\r\n")
   assertEquals("中文🌐", (JsonCodec.parse(body) as Map<*, *>)["id"])
   assertTrue(response.contains("Content-Length: ${body.toByteArray().size}\r\n"))
   assertTrue(exchange(port, "{}", headers = "").startsWith("HTTP/1.1 401 Unauthorized\r\n"))
   assertTrue(exchange(port, "{}", "Authorization: Bearer tok\r\nOrigin: https://example.org\r\n")
    .startsWith("HTTP/1.1 403 Forbidden\r\n"))
   assertTrue(exchange(port, "{}", path = "/other").startsWith("HTTP/1.1 404 Not Found\r\n"))
  } finally {
   server.stop()
  }
 }

 @Test fun coreRejectsLineBreaksInRequestHeaders() {
  val headers = mapOf("Authorization" to "Bearer tok", "X-Test" to "one\r\ntwo")
  assertEquals(400, protocol().handle(HttpRequest("POST", "/mcp", headers, "{}")).status)
 }

 @Test fun httpRejectsInjectedResponseHeaders() {
  val registry = ToolRegistry()
  val p = McpProtocol(registry, ToolDispatcher(registry), "tok") { "id\r\nX-Injected: yes" }
  val server = LoopbackHttpServer(StreamableHttpCore(p))
  val port = server.start()
  try {
   val response = exchange(port, """{"jsonrpc":"2.0","id":1,"method":"initialize"}""")
   assertTrue(response.startsWith("HTTP/1.1 500 Internal Server Error\r\n"))
   assertFalse(response.contains("X-Injected"))
  } finally {
   server.stop()
  }
 }
}
