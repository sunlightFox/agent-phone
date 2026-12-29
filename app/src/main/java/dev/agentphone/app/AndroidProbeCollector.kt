package dev.agentphone.app

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import dev.agentphone.offscreen.OpenStatistics
import java.net.InetAddress
import java.util.concurrent.Future
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Always emit the same keys. An unavailable observation carries a field-specific reason. */
internal class ProbeFields {
    private val values = mutableMapOf<String, Any?>()
    private val reasons = mutableMapOf<String, String>()

    fun observe(field: String, value: Any?, missing: String = "unavailable") {
        values[field] = value
        if (value == null) reasons[field] = missing
    }

    fun performance(stats: OpenStatistics) {
        observe("launchToWindowReadyMillis", stats.launchToWindowReadyMillis, "no_ready_window")
        observe("consumed", stats.frames?.consumed, "no_display_statistics")
        observe("dropped", stats.frames?.dropped, "no_display_statistics")
    }

    fun result(defaultReason: String = "unavailable"): Map<String, Any?> {
        val missing = linkedMapOf<String, String>()
        fun group(vararg keys: String) = keys.associateWith { key ->
            values[key].also { if (it == null) missing[key] = reasons[key] ?: defaultReason }
        }
        return mapOf(
            "claim" to "NOT_CLAIMED", "evidenceLevel" to "UNKNOWN",
            "network" to group("networkId", "transports", "validated", "metered", "roaming", "vpn",
                "dnsServers", "privateDnsMode", "privateDnsHostname", "httpProxy", "host", "dnsAnswers"),
            "performance" to group("launchToWindowReadyMillis", "consumed", "dropped", "crashCount", "anrCount"),
            "unavailable" to missing,
        )
    }
}

internal class AndroidProbeCollector(
    private val context: Context,
    private val statistics: () -> OpenStatistics,
) {
    // No unbounded queue if the platform resolver or Binder call outlives its caller.
    private companion object {
        val workers = ThreadPoolExecutor(0, 4, 20, TimeUnit.SECONDS, SynchronousQueue())
    }

    fun collect(host: String?): Map<String, Any?> {
        val job = try {
            workers.submit<Map<String, Any?>> { sample(host?.trim()?.takeIf(String::isNotEmpty)) }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            return ProbeFields().result("collector_busy")
        }
        return try {
            job.get(4, TimeUnit.SECONDS)
        } catch (e: Exception) {
            job.cancel(true)
            ProbeFields().result(if (e is TimeoutException) "collector_timeout" else "collector_unavailable")
        }
    }

    private fun sample(host: String?): Map<String, Any?> {
        val fields = ProbeFields()
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val network = runCatching { cm?.activeNetwork }.getOrNull()
        val caps = network?.let { runCatching { cm?.getNetworkCapabilities(it) }.getOrNull() }
        val links = network?.let { runCatching { cm?.getLinkProperties(it) }.getOrNull() }
        with(fields) {
            observe("networkId", network?.networkHandle, "active_network_unavailable")
            observe("transports", caps?.let(::transports), "capabilities_unavailable")
            observe("validated", caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED), "capabilities_unavailable")
            observe("metered", caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)?.not(), "capabilities_unavailable")
            observe("roaming", caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING)?.not(), "capabilities_unavailable")
            observe("vpn", caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN), "capabilities_unavailable")
            observe("dnsServers", links?.dnsServers?.mapNotNull { it.hostAddress }, "link_properties_unavailable")
            observe("privateDnsMode", links?.let {
                when {
                    it.privateDnsServerName != null -> "strict"
                    it.isPrivateDnsActive -> "opportunistic"
                    else -> "inactive"
                }
            }, "link_properties_unavailable")
            observe("privateDnsHostname", links?.privateDnsServerName,
                if (links == null) "link_properties_unavailable" else "no_private_dns_hostname")
            observe("httpProxy", links?.let { it.httpProxy?.toString() ?: "DIRECT" }, "link_properties_unavailable")
            observe("host", host, "host_not_requested")
            if (host == null) observe("dnsAnswers", null, "host_not_requested") else resolve(host, fields)
            runCatching { performance(statistics()) }
            val exits = if (Build.VERSION.SDK_INT >= 30) runCatching {
                val manager = context.getSystemService(ActivityManager::class.java)
                manager?.getHistoricalProcessExitReasons(context.packageName, 0, 0)?.takeIf { it.isNotEmpty() }?.let { events ->
                    val crashes = events.count {
                        it.reason == ApplicationExitInfo.REASON_CRASH || it.reason == ApplicationExitInfo.REASON_CRASH_NATIVE
                    }
                    crashes to events.count { it.reason == ApplicationExitInfo.REASON_ANR }
                }
            }.getOrNull() else null
            val reason = if (Build.VERSION.SDK_INT < 30) "requires_api_30" else "exit_history_unavailable_or_empty"
            observe("crashCount", exits?.first, reason)
            observe("anrCount", exits?.second, reason)
        }
        return fields.result()
    }

    private fun resolve(host: String, fields: ProbeFields) {
        var task: Future<List<String>>? = null
        try {
            task = workers.submit<List<String>> { InetAddress.getAllByName(host).mapNotNull { it.hostAddress } }
            fields.observe("dnsAnswers", task.get(2, TimeUnit.SECONDS).takeIf { it.isNotEmpty() }, "empty_dns_answer")
        } catch (e: Exception) {
            task?.cancel(true)
            fields.observe("dnsAnswers", null, if (e is TimeoutException) "dns_timeout" else "resolver_unavailable")
        }
    }

    private fun transports(caps: NetworkCapabilities): List<String> = buildList {
        fun record(id: Int, name: String) { if (caps.hasTransport(id)) add(name) }
        record(NetworkCapabilities.TRANSPORT_CELLULAR, "CELLULAR")
        record(NetworkCapabilities.TRANSPORT_WIFI, "WIFI")
        record(NetworkCapabilities.TRANSPORT_BLUETOOTH, "BLUETOOTH")
        record(NetworkCapabilities.TRANSPORT_ETHERNET, "ETHERNET")
        record(NetworkCapabilities.TRANSPORT_VPN, "VPN")
        record(NetworkCapabilities.TRANSPORT_WIFI_AWARE, "WIFI_AWARE")
        record(NetworkCapabilities.TRANSPORT_LOWPAN, "LOWPAN")
        if (Build.VERSION.SDK_INT >= 31) record(NetworkCapabilities.TRANSPORT_USB, "USB")
        if (Build.VERSION.SDK_INT >= 35) {
            record(NetworkCapabilities.TRANSPORT_THREAD, "THREAD")
            record(NetworkCapabilities.TRANSPORT_SATELLITE, "SATELLITE")
        }
    }
}
