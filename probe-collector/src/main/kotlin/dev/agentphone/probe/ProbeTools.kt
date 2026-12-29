package dev.agentphone.probe

import dev.agentphone.bridge.ContractVersion
import dev.agentphone.bridge.JsonSchema
import dev.agentphone.bridge.JsonType
import dev.agentphone.bridge.SideEffect
import dev.agentphone.bridge.ToolCall
import dev.agentphone.bridge.ToolDescriptor
import dev.agentphone.bridge.ToolHandler
import dev.agentphone.bridge.ToolRegistry
import dev.agentphone.bridge.ToolResult
import java.net.URL

object ProbeTools {
    private val string = JsonSchema(JsonType.STRING)
    private val number = JsonSchema(JsonType.NUMBER)

    fun collect(collector: ProbeCollector, arguments: Map<String, Any?>): Map<String, Any?> {
        val allowed = setOf("kind", "appId", "packageName", "pairId", "side", "actor", "endpointUrl", "signalEndpointUrls", "evidenceLevel", "launchType", "timeoutMs", "durationSeconds", "orderIndex", "scrollSeconds", "frameSource", "windowMinutes", "runMinutes")
        require(arguments.keys.all { it in allowed }) { "unknown probe parameter" }
        val kind = arguments.requiredString("kind")
        require(kind in setOf("network", "signals", "cold_launch", "frames", "crash_count")) { "unsupported kind" }
        val levelText = arguments.optionalString("evidenceLevel") ?: "UNKNOWN"
        val level = runCatching { EvidenceLevel.valueOf(levelText) }.getOrElse { throw IllegalArgumentException("invalid evidenceLevel") }
        val request = ProbeRequest(
            kind = kind,
            appId = arguments.requiredString("appId"),
            packageName = arguments.optionalString("packageName"),
            pairId = arguments.requiredString("pairId"),
            side = arguments.requiredString("side"),
            actor = arguments.optionalString("actor") ?: "unknown",
            endpointUrl = arguments.optionalString("endpointUrl"),
            signalEndpointUrls = arguments.optionalString("signalEndpointUrls")?.split(',')?.map(String::trim)?.filter(String::isNotEmpty).orEmpty(),
            evidenceLevel = level,
            launchType = arguments.optionalString("launchType") ?: "cold_all",
            timeoutMs = arguments.optionalInteger("timeoutMs") ?: 30_000L,
            durationSeconds = arguments.optionalInt("durationSeconds") ?: 60,
            orderIndex = arguments.optionalInt("orderIndex"),
            scrollSeconds = arguments.optionalNumber("scrollSeconds"),
            frameSource = arguments.optionalString("frameSource") ?: "choreographer",
            windowMinutes = arguments.optionalInt("windowMinutes") ?: 30,
            runMinutes = arguments.optionalNumber("runMinutes"),
        )
        require(request.side == "native" || request.side == "container") { "side must be native or container" }
        require(request.actor in setOf("manual", "agent", "unknown")) { "actor must be manual, agent, or unknown" }
        require(request.timeoutMs > 0) { "timeoutMs must be positive" }
        require(request.durationSeconds > 0) { "durationSeconds must be positive" }
        require(request.windowMinutes > 0) { "windowMinutes must be positive" }
        require(request.frameSource in setOf("choreographer", "frame_metrics")) { "invalid frameSource" }
        require(request.durationSeconds in 1..3600) { "durationSeconds must be 1..3600" }
        if (request.scrollSeconds != null) require(request.scrollSeconds > 0) { "scrollSeconds must be positive" }
        if (request.runMinutes != null) require(request.runMinutes > 0 && request.runMinutes <= request.windowMinutes) { "runMinutes must be positive and within windowMinutes" }
        if (kind == "cold_launch") require(request.launchType in setOf("cold_guest", "cold_all", "hot")) { "invalid launchType" }
        if (kind == "network") {
            val endpoint = arguments.requiredString("endpointUrl")
            val url = runCatching { URL(endpoint) }.getOrElse { throw IllegalArgumentException("endpointUrl is invalid") }
            require(url.protocol.equals("https", ignoreCase = true) && url.host.isNotBlank() && url.userInfo == null) { "endpointUrl must be HTTPS and contain no credentials" }
        }
        return collector.collect(request)
    }

    fun register(registry: ToolRegistry, collector: ProbeCollector) {
        val properties = linkedMapOf(
            "kind" to string, "appId" to string, "packageName" to string, "pairId" to string,
            "side" to string, "actor" to JsonSchema(JsonType.STRING, enumValues = listOf("manual", "agent")), "endpointUrl" to string, "signalEndpointUrls" to string, "evidenceLevel" to string,
            "launchType" to string, "timeoutMs" to number, "durationSeconds" to number,
            "orderIndex" to number, "scrollSeconds" to number, "frameSource" to string, "windowMinutes" to number,
            "runMinutes" to number,
        )
        registry.register(
            ToolDescriptor(
                "probe_collect", ContractVersion("1.0"),
                "Collect one performance or network probe sample. Collection can launch an app or send an HTTPS request.",
                JsonSchema(JsonType.OBJECT, properties, setOf("kind", "appId", "pairId", "side")),
                // The bridge currently has no telemetry side-effect type. SESSION_CONTROL requires an operationId and avoids caching a network request or launch as a read.
                SideEffect.SESSION_CONTROL,
            ),
            ToolHandler { call -> ToolResult(collect(collector, call.arguments)) },
        )
    }

    private fun Map<String, Any?>.requiredString(key: String): String = (this[key] as? String)?.takeIf { it.isNotBlank() } ?: throw IllegalArgumentException("$key is required")
    private fun Map<String, Any?>.optionalString(key: String): String? {
        val value = this[key] ?: return null
        return (value as? String)?.takeIf { it.isNotBlank() } ?: throw IllegalArgumentException("$key must be a non-empty string")
    }
    private fun Map<String, Any?>.optionalNumber(key: String): Double? {
        val value = this[key] ?: return null
        val number = value as? Number ?: throw IllegalArgumentException("$key must be numeric")
        val result = number.toDouble()
        require(result.isFinite() && result >= 0) { "$key must be finite and non-negative" }
        return result
    }
    private fun Map<String, Any?>.optionalInteger(key: String): Long? {
        val value = optionalNumber(key) ?: return null
        require(value % 1.0 == 0.0 && value <= Long.MAX_VALUE.toDouble()) { "$key must be an integer" }
        return value.toLong()
    }
    private fun Map<String, Any?>.optionalInt(key: String): Int? {
        val value = optionalInteger(key) ?: return null
        require(value <= Int.MAX_VALUE) { "$key is out of range" }
        return value.toInt()
    }
}
