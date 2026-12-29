package dev.agentphone.app

import dev.agentphone.bridge.*
import dev.agentphone.catalog.*
import dev.agentphone.contracts.AppId
import dev.agentphone.offscreen.FrameStatistics
import dev.agentphone.offscreen.OpenStatistics
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.concurrent.Executor

class ServiceToolsTest {
    @Test fun schemaRequiresOperationAndReturnsCatalogVisibility() {
        val registry = ToolRegistry()
        val local = object : HostPackageProbe, ArchiveInspector {
            override fun find(packageName: String) = HostPackageInfo(packageName, "小红书", "9", 9,
                "base.apk", emptyList(), "a".repeat(64), setOf("arm64-v8a"))
            override fun supportsAbi(abi: String) = true
            override fun inspect(file: File): HostPackageInfo? = null
        }
        var calls = 0
        registry.registerInstallTools(InstallCoordinator(local, local, EngineInstaller { calls++; null },
            MarketDriver { _, _, _ -> error("unexpected market") }, DownloadTakeover { error("unexpected scan") },
            CatalogStore(), object : BootstrapPersistence {
                override fun read(appId: AppId): PersistedItem? = null
                override fun write(appId: AppId, item: PersistedItem) {}
            }, File("unused"), Executor { it.run() }))
        registry.registerProbeTool { ProbeFields().result() }
        val schema = registry.list().associateBy { it.name }
        assertEquals(SideEffect.SESSION_CONTROL, schema.getValue("app_install").sideEffect)
        assertEquals(setOf("name", "packageName", "timeoutMillis"), schema.getValue("app_install").inputSchema.properties.keys)
        assertEquals(SideEffect.READ_ONLY, schema.getValue("app_install_status").sideEffect)
        assertEquals(SideEffect.READ_ONLY, schema.getValue("probe_collect").sideEffect)
        val dispatch = ToolDispatcher(registry)
        val call = ToolCall("app_install", mapOf("name" to "小红书"))
        assertTrue(dispatch.call(call).isError)
        val result = dispatch.call(call.copy(operationId = "one"))
        assertEquals(result, dispatch.call(call.copy(operationId = "one")))
        assertEquals(1, calls)
        assertEquals(setOf("status", "appId", "displayName", "packageName", "versionCode", "versionName", "phase",
            "code", "message", "desktopEntryVisible", "retryable"), result.content.keys)
        assertEquals(true, result.content["desktopEntryVisible"])
        assertEquals(result, dispatch.call(ToolCall("app_install_status", mapOf("appId" to "app.com.xingin.xhs"))))
        assertEquals("NOT_CLAIMED", dispatch.call(ToolCall("probe_collect", emptyMap())).content["claim"])
    }

    @Test fun missingMeasurementsStayNullAndObservedZeroSurvives() {
        val fields = ProbeFields()
        fields.observe("metered", false)
        fields.observe("crashCount", null, "requires_api_30")
        fields.performance(OpenStatistics(19, FrameStatistics(4, 0)))
        val result = fields.result()
        assertEquals("NOT_CLAIMED", result["claim"])
        assertEquals("UNKNOWN", result["evidenceLevel"])
        val perf = result["performance"] as Map<*, *>
        val network = result["network"] as Map<*, *>
        val unavailable = result["unavailable"] as Map<*, *>
        assertEquals(0L, perf["dropped"])
        assertEquals(19L, perf["launchToWindowReadyMillis"])
        assertNull(perf["crashCount"])
        assertEquals("requires_api_30", unavailable["crashCount"])
        assertEquals(false, network["metered"])
        assertNull(network["httpProxy"])
        assertNull(network["dnsMs"])
        assertNull(network["httpsTtfbMs"])
        assertNull(network["exitIp"])
        assertTrue(unavailable.containsKey("httpProxy"))
        assertEquals("unavailable", unavailable["dnsMs"])
        assertEquals("unavailable", unavailable["httpsTtfbMs"])
        assertEquals("unavailable", unavailable["exitIp"])
        assertFalse(unavailable.containsKey("dropped"))
    }
}
