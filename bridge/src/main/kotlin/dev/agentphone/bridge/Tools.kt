package dev.agentphone.bridge

@JvmInline value class ContractVersion(val value: String) { init { require(value.isNotBlank()) } }
enum class SideEffect { READ_ONLY, SESSION_CONTROL, UI_WRITE, NAVIGATION }
enum class JsonType { OBJECT, STRING, NUMBER, BOOLEAN, ARRAY }

/** Small JSON Schema subset used by tools/list. New fields are optional for old callers. */
data class JsonSchema(
    val type: JsonType,
    val properties: Map<String, JsonSchema> = emptyMap(),
    val required: Set<String> = emptySet(),
    val additionalProperties: Boolean = false,
    val description: String? = null,
    val enumValues: List<String>? = null,
    val items: JsonSchema? = null,
) {
    init {
        require(required.all { it in properties })
        require(type == JsonType.OBJECT || properties.isEmpty())
        require(type == JsonType.ARRAY || items == null)
        require(enumValues == null || type == JsonType.STRING)
    }
    fun toJson(): String = buildString { appendSchema(this@JsonSchema) }
    private fun StringBuilder.appendSchema(schema: JsonSchema) {
        append("{\"type\":").append(quote(schema.type.name.lowercase()))
        schema.description?.let { append(",\"description\":").append(quote(it)) }
        schema.enumValues?.let { values ->
            append(",\"enum\":[")
            values.forEachIndexed { i, value -> if (i > 0) append(','); append(quote(value)) }
            append(']')
        }
        schema.items?.let { append(",\"items\":"); appendSchema(it) }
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
        value.forEach { c -> when (c) {
            '"' -> append("\\\""); '\\' -> append("\\\\"); '\n' -> append("\\n"); '\r' -> append("\\r"); '\t' -> append("\\t")
            else -> if (c.code < 0x20) append("\\u%04x".format(c.code)) else append(c)
        } }
        append('"')
    }
}

data class ToolDescriptor(val name: String, val contractVersion: ContractVersion, val description: String, val inputSchema: JsonSchema, val sideEffect: SideEffect) {
    init { require(name.matches(Regex("[a-z][a-z0-9_]*")) && description.isNotBlank()) }
}
data class ToolCall(val name: String, val arguments: Map<String, Any?>, val operationId: String? = null)
data class ToolResult(val content: Map<String, Any?>, val isError: Boolean = false, val code: ErrorCode? = null)
fun interface ToolHandler { fun invoke(call: ToolCall): ToolResult }

/** Missing ports preserve capability filtering for unit fixtures. Production passes every port. */
class ToolRegistry {
    private val tools = linkedMapOf<String, Pair<ToolDescriptor, ToolHandler>>()
    @Synchronized fun register(descriptor: ToolDescriptor, handler: ToolHandler) {
        require(descriptor.name !in tools) { "Duplicate tool ${descriptor.name}" }
        tools[descriptor.name] = descriptor to handler
    }
    @Synchronized fun list(): List<ToolDescriptor> = tools.values.map { it.first }
    @Synchronized internal fun resolve(name: String) = tools[name]

    companion object {
        fun builtIns(
            sessions: OffscreenSessionManager?, guest: GuestBridge?, catalog: AppCatalogPort?, browser: BrowserPort?,
            appManager: AppManagerPort? = null,
        ): ToolRegistry = ToolRegistry().apply {
            if (appManager != null) registerApps(appManager)
            else if (catalog != null) registerLegacyCatalog(catalog)
            if (sessions != null || appManager != null) registerOpen(sessions, appManager)
            if (sessions != null) {
                registerSessions(sessions)
                if (guest != null) registerGuest(guest)
            }
            if (browser != null) registerBrowser(browser)
        }
    }
}

/** Bounded operation-id cache. Unknown outcomes are cached and never replayed automatically. */
class ToolDispatcher(private val registry: ToolRegistry, private val maxCachedOperations: Int = 512) {
    private val operations = LinkedHashMap<Pair<String, String>, ToolResult>(16, .75f, true)
    init { require(maxCachedOperations > 0) }
    @Synchronized fun call(call: ToolCall): ToolResult {
        val entry = registry.resolve(call.name) ?: return error("UNKNOWN_TOOL", "Unknown tool ${call.name}")
        val descriptor = entry.first
        val input = call.arguments.filterKeys { it != "operationId" }
        validate(descriptor.inputSchema, input)?.let { return error("INVALID_PARAMS", it) }
        val isWrite = descriptor.sideEffect != SideEffect.READ_ONLY
        val requestedId = call.operationId ?: (call.arguments["operationId"] as? String)
        if (isWrite && requestedId.isNullOrBlank()) return error("INVALID_PARAMS", "operationId is required for side effects")
        val key = if (isWrite) call.name to requireNotNull(requestedId) else null
        if (key != null) operations[key]?.let { return it }
        val result = try { entry.second.invoke(call.copy(operationId = requestedId)) }
        catch (e: IllegalArgumentException) { return error("INVALID_PARAMS", e.message ?: "Invalid parameters") }
        catch (e: Exception) { ToolResult(mapOf("code" to ErrorCode.UNKNOWN_OUTCOME.name, "message" to (e.message ?: "operation failed")), true, ErrorCode.UNKNOWN_OUTCOME) }
        if (key != null) {
            operations[key] = result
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
            if (!validateItem(child, value)) return "Parameter $key has wrong type or value"
        }
        return null
    }
    private fun validateItem(schema: JsonSchema, value: Any?): Boolean = when (schema.type) {
        JsonType.STRING -> value is String && (schema.enumValues == null || value in schema.enumValues)
        JsonType.NUMBER -> value is Number && value.toDouble().isFinite()
        JsonType.BOOLEAN -> value is Boolean
        JsonType.OBJECT -> value is Map<*, *>
        JsonType.ARRAY -> value is List<*> && (schema.items == null || value.all { validateItem(schema.items, it) })
    }
    private fun error(code: String, message: String) = ToolResult(mapOf("code" to code, "message" to message), true)
}
