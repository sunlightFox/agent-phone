package dev.agentphone.bridge

import dev.agentphone.contracts.AppId

@JvmInline value class ContractVersion(val value: String) { init { require(value.isNotBlank()) } }
enum class SideEffect { READ_ONLY, SESSION_CONTROL, UI_WRITE, NAVIGATION }
enum class JsonType { OBJECT, STRING, NUMBER, BOOLEAN, ARRAY }
data class JsonSchema(
    val type: JsonType,
    val properties: Map<String, JsonSchema> = emptyMap(),
    val required: Set<String> = emptySet(),
    val additionalProperties: Boolean = false,
    val description: String? = null,
) {
    init { require(required.all { it in properties }); require(type == JsonType.OBJECT || properties.isEmpty()) }
    fun toJson(): String = buildString { appendSchema(this@JsonSchema) }
    private fun StringBuilder.appendSchema(schema: JsonSchema) {
        append("{\"type\":").append(quote(schema.type.name.lowercase()))
        if (schema.description != null) append(",\"description\":").append(quote(schema.description))
        if (schema.type == JsonType.OBJECT) {
            append(",\"properties\":{")
            schema.properties.entries.forEachIndexed { index, entry ->
                if (index > 0) append(',')
                append(quote(entry.key)).append(':'); appendSchema(entry.value)
            }
            append("},\"required\":[")
            schema.required.sorted().forEachIndexed { index, name -> if (index > 0) append(','); append(quote(name)) }
            append("],\"additionalProperties\":").append(schema.additionalProperties)
        }
        append('}')
    }
    private fun quote(value: String): String = buildString {
        append('"')
        value.forEach { c -> when (c) { '"' -> append("\\\""); '\\' -> append("\\\\"); '\n' -> append("\\n"); '\r' -> append("\\r"); '\t' -> append("\\t"); else -> if (c.code < 0x20) append("\\u%04x".format(c.code)) else append(c) } }
        append('"')
    }
}
data class ToolDescriptor(val name: String, val contractVersion: ContractVersion, val description: String, val inputSchema: JsonSchema, val sideEffect: SideEffect) {
    init { require(name.matches(Regex("[a-z][a-z0-9_]*")) && description.isNotBlank()) }
}
data class ToolCall(val name: String, val arguments: Map<String, Any?>, val operationId: String? = null)
data class ToolResult(val content: Map<String, Any?>, val isError: Boolean = false, val code: ErrorCode? = null)
fun interface ToolHandler { fun invoke(call: ToolCall): ToolResult }

/** Registry is capability-derived. Missing ports mean their tools are omitted from tools/list. */
class ToolRegistry {
    private val tools = linkedMapOf<String, Pair<ToolDescriptor, ToolHandler>>()
    @Synchronized fun register(descriptor: ToolDescriptor, handler: ToolHandler) {
        require(descriptor.name !in tools) { "Duplicate tool ${descriptor.name}" }
        tools[descriptor.name] = descriptor to handler
    }
    @Synchronized fun list(): List<ToolDescriptor> = tools.values.map { it.first }
    @Synchronized internal fun resolve(name: String) = tools[name]
    companion object {
        fun builtIns(sessions: OffscreenSessionManager?, guest: GuestBridge?, catalog: AppCatalogPort?, browser: BrowserPort?): ToolRegistry {
            val registry = ToolRegistry()
            fun add(name: String, effect: SideEffect, fields: Map<String, JsonSchema>, required: Set<String>, handler: ToolHandler) {
                registry.register(ToolDescriptor(name, ContractVersion("1.0"), "Agent phone $name tool", JsonSchema(JsonType.OBJECT, fields, required), effect), handler)
            }
            val str = JsonSchema(JsonType.STRING); val num = JsonSchema(JsonType.NUMBER)
            fun session(args: Map<String, Any?>) = SessionLease(SessionId(args.getValue("sessionId") as String), (args.getValue("epoch") as Number).toLong())
            fun timeout(args: Map<String, Any?>) = (args["timeoutMillis"] as? Number)?.toLong() ?: 10_000L
            fun result(value: PortResult<*>): ToolResult = if (value.isSuccess) ToolResult(mapOf("result" to (value.value?.toString() ?: "ok"))) else ToolResult(mapOf("code" to value.code?.name, "message" to value.message), true, value.code)
            if (catalog != null) add("apps_list", SideEffect.READ_ONLY, emptyMap(), emptySet(), ToolHandler {
                val r = catalog.listApps(10_000); if (r.isSuccess) ToolResult(mapOf("apps" to r.value!!.map { it.value })) else result(r)
            })
            if (sessions != null) {
                add("app_open", SideEffect.SESSION_CONTROL, mapOf("appId" to str, "timeoutMillis" to num), setOf("appId"), ToolHandler { c -> result(sessions.open(OpenSessionRequest(AppId(c.arguments.getValue("appId") as String), timeout(c.arguments)))) })
                add("session_status", SideEffect.READ_ONLY, mapOf("sessionId" to str, "epoch" to num, "timeoutMillis" to num), setOf("sessionId", "epoch"), ToolHandler { c -> result(sessions.status(session(c.arguments), timeout(c.arguments))) })
                add("session_close", SideEffect.SESSION_CONTROL, mapOf("sessionId" to str, "epoch" to num, "timeoutMillis" to num), setOf("sessionId", "epoch"), ToolHandler { c -> result(sessions.close(session(c.arguments), timeout(c.arguments))) })
            }
            if (guest != null && sessions != null) {
                add("ui_inspect", SideEffect.READ_ONLY, mapOf("sessionId" to str, "epoch" to num, "windowId" to str, "cursor" to str, "maxNodes" to num, "timeoutMillis" to num), setOf("sessionId", "epoch"), ToolHandler { c -> result(guest.inspect(InspectRequest(session(c.arguments), c.arguments["windowId"] as? String, c.arguments["cursor"] as? String, (c.arguments["maxNodes"] as? Number)?.toInt() ?: 256), timeout(c.arguments))) })
                add("ui_wait", SideEffect.READ_ONLY, mapOf("sessionId" to str, "epoch" to num, "text" to str, "resourceId" to str, "role" to str, "timeoutMillis" to num), setOf("sessionId", "epoch", "timeoutMillis"), ToolHandler { c ->
                    val a = c.arguments
                    val role = try { (a["role"] as? String)?.let { UiRole.valueOf(it.uppercase()) } } catch (_: IllegalArgumentException) { null }
                    if (a["role"] != null && role == null) ToolResult(mapOf("code" to "INVALID_PARAMS", "message" to "Unknown role"), true)
                    else if (a["text"] == null && a["resourceId"] == null && role == null) ToolResult(mapOf("code" to "INVALID_PARAMS", "message" to "A wait predicate is required"), true)
                    else result(guest.waitFor(WaitRequest(session(a), NodePredicate(a["text"] as? String, a["resourceId"] as? String, role), timeout(a))))
                })
                fun action(name: String, extra: Map<String, JsonSchema>, extraRequired: Set<String> = emptySet(), make: (Map<String, Any?>) -> UiAction) {
                    val fields = linkedMapOf("sessionId" to str, "epoch" to num, "windowId" to str, "treeRevision" to num, "handle" to str, "timeoutMillis" to num).apply { putAll(extra) }
                    val required = setOf("sessionId", "epoch", "windowId", "treeRevision") + (if (name == "ui_back") emptySet() else setOf("handle")) + extraRequired
                    add(name, SideEffect.UI_WRITE, fields, required, ToolHandler { c ->
                        val a = c.arguments
                        val out = guest.perform(UiActionRequest(session(a), a["windowId"] as String, (a["treeRevision"] as Number).toLong(), a["handle"] as? String, c.operationId ?: a["operationId"] as String, make(a), timeout(a)))
                        when (out) {
                            is ActionResult.Verified -> ToolResult(mapOf("status" to "verified", "evidence" to out.evidence, "revision" to out.revision))
                            is ActionResult.DispatchedUnverified -> ToolResult(mapOf("status" to "dispatched_unverified", "detail" to out.detail))
                            is ActionResult.Rejected -> ToolResult(mapOf("status" to "rejected", "code" to out.code.name, "detail" to out.detail), true, out.code)
                            is ActionResult.UnknownOutcome -> ToolResult(mapOf("status" to "unknown_outcome", "detail" to out.detail), true, ErrorCode.UNKNOWN_OUTCOME)
                        }
                    })
                }
                action("ui_click", emptyMap()) { UiAction.Click }
                action("ui_scroll", mapOf("forward" to JsonSchema(JsonType.BOOLEAN))) { a -> UiAction.Scroll(a["forward"] as? Boolean ?: true) }
                action("ui_input", mapOf("text" to str), setOf("text")) { a -> UiAction.SetText(a["text"] as String) }
                action("ui_back", emptyMap()) { UiAction.Back }
            }
            if (browser != null && sessions != null) {
                add("browser_open", SideEffect.SESSION_CONTROL, mapOf("sessionId" to str, "epoch" to num, "timeoutMillis" to num), setOf("sessionId", "epoch"), ToolHandler { c -> result(browser.open(session(c.arguments), timeout(c.arguments))) })
                add("browser_navigate", SideEffect.NAVIGATION, mapOf("sessionId" to str, "epoch" to num, "url" to str, "timeoutMillis" to num), setOf("sessionId", "epoch", "url"), ToolHandler { c -> result(browser.navigate(session(c.arguments), c.arguments["url"] as String, timeout(c.arguments))) })
            }
            return registry
        }

    }
}

/** Bounded operation-id cache. UNKNOWN_OUTCOME is cached and never causes an automatic replay. */
class ToolDispatcher(private val registry: ToolRegistry, private val maxCachedOperations: Int = 512) {
    private val operations = LinkedHashMap<String, ToolResult>(16, .75f, true)
    init { require(maxCachedOperations > 0) }
    @Synchronized fun call(call: ToolCall): ToolResult {
        val entry = registry.resolve(call.name) ?: return error("UNKNOWN_TOOL", "Unknown tool ${call.name}")
        val descriptor = entry.first
        val schema = descriptor.inputSchema
        // operationId belongs to the envelope. Legacy callers may still send it in arguments.
        val input = call.arguments.filterKeys { it != "operationId" }
        val validation = validate(schema, input)
        if (validation != null) return error("INVALID_PARAMS", validation)
        val isWrite = descriptor.sideEffect == SideEffect.UI_WRITE || descriptor.sideEffect == SideEffect.NAVIGATION || descriptor.sideEffect == SideEffect.SESSION_CONTROL
        val normalizedId = call.operationId ?: (call.arguments["operationId"] as? String)
        val id = if (isWrite) normalizedId ?: return error("INVALID_PARAMS", "operationId is required for side effects") else null
        if (id != null) operations[id]?.let { return it }
        val result = try { entry.second.invoke(call.copy(operationId = normalizedId)) }
        catch (e: IllegalArgumentException) { return error("INVALID_PARAMS", e.message ?: "Invalid parameters") }
        catch (e: Exception) { ToolResult(mapOf("message" to (e.message ?: "operation failed")), true, ErrorCode.UNKNOWN_OUTCOME) }
        if (id != null) {
            operations[id] = result
            while (operations.size > maxCachedOperations) operations.remove(operations.entries.first().key)
        }
        return result
    }
    private fun validate(schema: JsonSchema, args: Map<String, Any?>): String? {
        if (schema.type != JsonType.OBJECT) return "Root input schema must be object"
        val missing = schema.required - args.keys
        if (missing.isNotEmpty()) return "Missing required parameters: ${missing.sorted().joinToString()}"
        if (!schema.additionalProperties) {
            val extra = args.keys - schema.properties.keys
            if (extra.isNotEmpty()) return "Unknown parameters: ${extra.sorted().joinToString()}"
        }
        for ((key, value) in args) {
            val child = schema.properties[key] ?: continue
            val valid = when (child.type) {
                JsonType.STRING -> value is String
                JsonType.NUMBER -> value is Number
                JsonType.BOOLEAN -> value is Boolean
                JsonType.OBJECT -> value is Map<*, *>
                JsonType.ARRAY -> value is List<*>
            }
            if (!valid) return "Parameter $key has wrong type"
        }
        return null
    }
    private fun error(code: String, message: String) = ToolResult(mapOf("code" to code, "message" to message), true)
}
