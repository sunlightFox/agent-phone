package dev.agentphone.app

import android.content.Context
import dev.agentphone.bridge.ToolRegistry
import dev.agentphone.catalog.AndroidDownloadConfigurationProbe
import dev.agentphone.catalog.AndroidHostPackageProbe
import dev.agentphone.catalog.AndroidPreinstalledChromeProbe
import dev.agentphone.catalog.BuiltInApps
import dev.agentphone.contracts.AppId
import dev.agentphone.dsh.runtime.DshMcpSession
import dev.agentphone.dsh.runtime.DshSessionManager
import dev.agentphone.dsh.runtime.NodeProcessLauncher
import dev.agentphone.mcp.Redaction
import dev.agentphone.mcp.VerifiedLoopbackMcp
import dev.agentphone.app.tier.registerTierTools
import dev.agentphone.mcp.registerFsTools
import dev.agentphone.offscreen.ActivityWindowRegistry
import dev.agentphone.offscreen.AndroidOffscreenSessionManager
import dev.agentphone.offscreen.DisplayBackendFactory
import dev.agentphone.offscreen.GuestLaunchIntentProvider
import dev.agentphone.offscreen.VirtualDisplayBackend
import java.io.File

internal object AndroidDshSessions {
    private var instance: DshSessionManager? = null
    @Volatile private var offscreen: AndroidOffscreenSessionManager? = null

    @Synchronized
    fun get(context: Context): DshSessionManager = instance ?: create(context.applicationContext).also { instance = it }

    fun userTookOver(appId: AppId) {
        val sessions = offscreen ?: return
        sessions.currentSession()?.takeIf { it.appId == appId }?.let { sessions.userTookOver(it.lease) }
    }

    private fun create(context: Context): DshSessionManager {
        val services = AppServices.get(context)
        val catalog = services.catalog
        val root = File(context.filesDir, "dsh")
        val windows = services.windowRegistry
        val sessions = services.sessions
        offscreen = sessions
        val probe = AndroidHostPackageProbe(context)
        val apps = ContainerApps(
            catalog.store, MainActivity.engineFor(context),
            sessions, sessions::currentSession, MainActivity.launchExecutor, context.packageName,
            probe::find, probe::inspect,
            trustedSigner = { id ->
                if (id == BuiltInApps.CHROME.appId) AndroidPreinstalledChromeProbe(context).chrome()?.signingCertificateSha256
                else AndroidDownloadConfigurationProbe(context).config(id)?.signingCertificateSha256
            },
            publishBuiltInHost = catalog.coordinator::publishHostInstall,
            removeBuiltIn = { catalog.coordinator.markUserRemoved(it) },
        )
        val registry = ToolRegistry.builtIns(
            sessions = sessions, guest = services.bridge,
            catalog = apps, browser = ContainerChrome(apps, sessions), appManager = apps,
        )
        registry.registerProbeTool(AndroidProbeCollector(context, services.sessions::statistics)::collect)
        registry.registerNetworkRiskDiagnosticsTool(
            NetworkRiskDiagnostics(
                context = context,
                recordProvider = catalog.store::record,
                guestSnapshot = { appId, endpoints ->
                    MainActivity.bcoreBridgeFor(context).guestSignalSnapshot(appId, endpoints)
                },
            )::collect,
        )
        registry.registerTierTools(context)
        registry.registerFsTools(context.filesDir)
        return DshSessionManager(
            prepare = catalog.dshRuntime::prepare,
            launcher = NodeProcessLauncher(File(root, "logs"), Redaction::text),
            redact = Redaction::text,
            startMcp = { token ->
                val server = VerifiedLoopbackMcp(registry, token)
                object : DshMcpSession {
                    override val endpoint = server.endpoint
                    override fun verifyTools() = server.verifyTools()
                    override fun close() {
                        server.close()
                        sessions.currentSession()?.let { sessions.onTransportDied(it.lease) }
                    }
                }
            },
            root = root,
        )
    }
}
