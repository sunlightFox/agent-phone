package dev.agentphone.engine.guest

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.Display
import dev.agentphone.contracts.AppId
import dev.agentphone.engine.SingleAdapterEngine
import dev.agentphone.engine.api.DisplayLease
import dev.agentphone.engine.api.EngineResult
import dev.agentphone.engine.api.InstallRequest
import dev.agentphone.engine.api.InstallResult
import dev.agentphone.engine.api.OpenMode
import dev.agentphone.engine.api.OpenResult
import dev.agentphone.engine.blackbox.BcoreBridge
import dev.agentphone.engine.blackbox.NewBlackboxKernel
import org.json.JSONObject
import java.util.UUID

/** Self-instrument the engine test APK. Only this test samples the guest Binder. */
class BcoreProbeInstrumentation : Instrumentation() {
    private lateinit var args: Bundle
    private val trace = JSONObject()

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        args = arguments ?: Bundle.EMPTY
        start()
    }

    override fun onStart() {
        super.onStart()
        Thread({
            val result = runCatching { probe() }
            result.exceptionOrNull()?.let {
                trace.put("error", it.message ?: it.javaClass.simpleName)
                event("failed")
            }
            finish(if (result.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED, Bundle().apply {
                putString("stream", "$trace\n")
                putString("result", trace.toString())
            })
        }, "BcoreGuestProbe").start()
    }

    private fun event(stage: String) {
        Log.i("BcoreGuestProbe", trace.put("stage", stage).toString())
    }

    private fun probe() {
        val host = args.getString("pkg")?.takeIf { it.isNotBlank() }
        val path = args.getString("apk")?.takeIf { it.isNotBlank() }
        require((host == null) != (path == null)) { "Provide exactly one pkg or apk" }
        val pkg = host ?: requireNotNull(targetContext.packageManager.getPackageArchiveInfo(path!!, 0)) {
            "APK unreadable or invalid"
        }.packageName
        val display = args.getString("displayId")?.toInt()?.also { require(it > 0) }
        val mode = if (display == null) OpenMode.MANUAL_FOREGROUND else OpenMode.AGENT_OFFSCREEN
        val id = AppId("probe-" + UUID.nameUUIDFromBytes(pkg.toByteArray()))
        val request = if (host != null) InstallRequest.HostReference(pkg, id)
            else InstallRequest.ImportedFiles(id, listOf(path!!))
        trace.put("package", pkg).put("mode", mode.name).put("source", if (host != null) "host" else "apk")
            .put("requestedDisplay", display ?: Display.DEFAULT_DISPLAY)
            .put("sdk", android.os.Build.VERSION.SDK_INT).put("targetSdk", targetContext.applicationInfo.targetSdkVersion)
            .put("abi", android.os.Build.SUPPORTED_ABIS.first()).put("hostPid", Process.myPid())
        event("starting")
        val bridge = BcoreBridge(targetContext)
        val engine = SingleAdapterEngine(targetContext, NewBlackboxKernel(bridge))
        check(bridge.isAvailable()) { bridge.unavailableReason() }
        val install = engine.install(request, restoredDataSpaceId = id.value)
        check(install is InstallResult.Installed) { install.toString() }
        try {
            val installed = install.installedPackage
            check(installed.identity.packageName == pkg)
            trace.put("generation", installed.generation).put("splits", installed.splits.size)
            event("installed")
            val lease = display?.let { DisplayLease(id, installed.generation, it, 1) }
            val start = SystemClock.elapsedRealtime()
            val launch = engine.open(id, mode, lease)
            check(launch is OpenResult.Accepted) { launch.toString() }
            trace.put("acceptedMs", SystemClock.elapsedRealtime() - start)
            event("accepted")
            var previous: Bundle? = null
            while (SystemClock.elapsedRealtime() - start < 30_000L) {
                val sample = bridge.guestActivity(id)
                if (sample != null && sample.getLong("resumedAtMs") >= start) {
                    val pid = sample.getInt("pid")
                    val actual = sample.getInt("displayId", -1)
                    trace.put("guestPid", pid).put("activity", sample.getString("activity"))
                        .put("process", sample.getString("process")).put("actualDisplay", actual)
                        .put("resumedAtMs", sample.getLong("resumedAtMs"))
                    check(pid > 0 && pid != Process.myPid() && sample.getString("package") == pkg)
                    check(!sample.getString("activity").isNullOrBlank() && !sample.getString("process").isNullOrBlank())
                    check(actual == (display ?: Display.DEFAULT_DISPLAY)) { "Wrong guest display" }
                    if (previous?.getInt("pid") == pid &&
                        previous.getLong("resumedAtMs") == sample.getLong("resumedAtMs")) {
                        trace.put("observedMs", SystemClock.elapsedRealtime() - start)
                        event("observed")
                        return
                    }
                }
                previous = sample
                SystemClock.sleep(500)
            }
            error("No stable resumed guest within 30s")
        } finally {
            val stop = engine.close(id)
            val revoke = engine.revoke(id)
            trace.put("close", stop.toString()).put("revoke", revoke.toString())
            check(stop == EngineResult.Completed && revoke == EngineResult.Completed) { "Probe cleanup failed" }
        }
    }
}
