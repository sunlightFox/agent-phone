package dev.agentphone.app

import android.content.Context
import dev.agentphone.bridge.ContractVersion
import dev.agentphone.bridge.JsonSchema
import dev.agentphone.bridge.JsonType
import dev.agentphone.bridge.SideEffect
import dev.agentphone.bridge.ToolDescriptor
import dev.agentphone.bridge.ToolRegistry
import dev.agentphone.bridge.ToolResult
import dev.agentphone.contracts.BuiltInAppIds
import dev.agentphone.dsh.runtime.DshMcpSession
import dev.agentphone.dsh.runtime.DshSessionManager
import dev.agentphone.dsh.runtime.NodeProcessLauncher
import dev.agentphone.mcp.Redaction
import dev.agentphone.mcp.VerifiedLoopbackMcp
import java.io.File

internal object AndroidDshSessions {
    private var instance: DshSessionManager? = null

    @Synchronized
    fun get(context: Context): DshSessionManager = instance ?: create(context.applicationContext).also { instance = it }

    private fun create(context: Context): DshSessionManager {
        val catalog = MainActivity.catalogFor(context)
        val root = File(context.filesDir, "dsh")
        return DshSessionManager(
            prepare = catalog.dshRuntime::prepare,
            launcher = NodeProcessLauncher(File(root, "logs"), Redaction::text),
            redact = Redaction::text,
            startMcp = { token ->
                val registry = ToolRegistry.builtIns(sessions = null, guest = null, catalog = null, browser = null)
                registry.register(ToolDescriptor("apps_list", ContractVersion("1.0"), "列出已就绪的容器应用",
                    JsonSchema(JsonType.OBJECT), SideEffect.READ_ONLY)) {
                    ToolResult(mapOf("apps" to catalog.store.snapshot().entries.map { it.appId }
                        .filterNot { it == BuiltInAppIds.DSH }.map { it.value }))
                }
                val server = VerifiedLoopbackMcp(registry, token)
                object : DshMcpSession {
                    override val endpoint = server.endpoint
                    override fun verifyTools() = server.verifyTools()
                    override fun close() = server.close()
                }
            },
            root = root,
        )
    }
}
