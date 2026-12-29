package dev.agentphone.app

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.SystemClock
import dev.agentphone.probe.AndroidEndpointConnector
import dev.agentphone.probe.EndpointClock
import dev.agentphone.probe.EndpointProbeRunner
import dev.agentphone.probe.EndpointTimeouts
import dev.agentphone.probe.selectEndpointProxy
import dev.agentphone.offscreen.OpenStatistics
import java.net.URI
import java.net.URL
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
                "dnsServers", "privateDnsMode", "privateDnsHostname", "httpProxy", "host", "dnsAnswers",
                "networkType", "dnsMs", "tcpConnectMs", "tlsHandshakeMs", "httpsTtfbMs", "httpsTotalMs",
                "totalMs", "httpStatus", "tlsVersion", "tlsCipher", "certSha256", "exitIp", "serverTimeIso",
                "dnsError", "tcpError", "tlsError", "serverObservedIpReason", "sni", "tlsSource", "error"),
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
            observe("networkType", caps?.let(::transports)?.sorted()?.joinToString("+")?.ifBlank { "UNKNOWN" }, "capabilities_unavailable")
            if (host == null) {
                observe("dnsAnswers", null, "host_not_requested")
                for (field in listOf("dnsMs", "tcpConnectMs", "tlsHandshakeMs", "httpsTtfbMs", "httpsTotalMs", "totalMs", "httpStatus", "tlsVersion", "tlsCipher", "certSha256", "exitIp")) {
                    observe(field, null, "host_not_requested")
                }
                observe("dnsError", null, "host_not_requested")
                observe("error", null, "host_not_requested")
            } else resolveAndProbe(host, fields, links)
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

    private fun resolveAndProbe(host: String, fields: ProbeFields, links: android.net.LinkProperties?) {
        val totalStart = SystemClock.elapsedRealtime()
        val url = runCatching { URI("https", null, host, -1, "/", null, null).toURL() }.getOrNull()
        if (url == null) {
            fields.observe("dnsAnswers", null, "invalid_host")
            fields.observe("dnsMs", null, "invalid_host")
            fields.observe("dnsError", "InvalidHost")
            fields.observe("error", "InvalidHost")
            listOf("tcpConnectMs", "tlsHandshakeMs", "httpsTtfbMs", "httpsTotalMs", "httpStatus", "tlsVersion", "tlsCipher", "certSha256", "exitIp", "serverTimeIso", "tcpError", "tlsError", "serverObservedIpReason", "sni", "tlsSource")
                .forEach { fields.observe(it, null, "invalid_host") }
            fields.observe("totalMs", SystemClock.elapsedRealtime() - totalStart)
            return
        }
        val result = runCatching {
            val systemProxy = links?.httpProxy
            val proxy = selectEndpointProxy(url, systemProxy?.host, systemProxy?.port ?: 0,
                systemProxy?.pacFileUrl?.toString())
            EndpointProbeRunner(
                EndpointClock { SystemClock.elapsedRealtime() }, AndroidEndpointConnector(proxy),
                EndpointTimeouts(dnsMs = 900, tcpMs = 1_000, tlsMs = 1_000, httpsMs = 1_500, totalMs = 3_500),
            ).collect(url.toString(), host, url.port.takeIf { it >= 0 } ?: 443,
                host.contains(':') || host.split('.').let { parts -> parts.size == 4 && parts.all { it.toIntOrNull() in 0..255 } })
        }
        val values = result.getOrElse { failure -> mapOf(
            "dns_answers" to null, "dns_ms" to null, "dns_error" to "",
            "tcp_connect_ms" to null, "tls_handshake_ms" to null, "https_ttfb_ms" to null,
            "https_total_ms" to null, "total_ms" to null, "http_status" to null,
            "tls_version" to null, "tls_cipher" to null, "cert_sha256" to null,
            "server_observed_ip" to null, "server_observed_ip_reason" to "endpoint_probe_unavailable",
            "server_time_iso" to null, "tcp_error" to failure.javaClass.simpleName,
            "tls_error" to "not_run_after_endpoint_failure", "error" to failure.javaClass.simpleName,
        ) }
        fields.observe("dnsAnswers", values["dns_answers"], "dns_unavailable")
        fields.observe("dnsMs", values["dns_ms"], (values["dns_error"] as? String)?.takeIf { it.isNotEmpty() } ?: "dns_unavailable")
        fields.observe("dnsError", values["dns_error"] ?: "")
        fields.observe("tcpConnectMs", values["tcp_connect_ms"], (values["tcp_error"] as? String)?.takeIf { it.isNotEmpty() } ?: "tcp_unavailable")
        fields.observe("tcpError", values["tcp_error"] ?: "")
        fields.observe("tlsHandshakeMs", values["tls_handshake_ms"], (values["tls_error"] as? String)?.takeIf { it.isNotEmpty() } ?: "tls_unavailable")
        fields.observe("tlsError", values["tls_error"] ?: "")
        fields.observe("httpsTtfbMs", values["https_ttfb_ms"], (values["error"] as? String)?.takeIf { it.isNotEmpty() } ?: "https_ttfb_unavailable")
        fields.observe("httpsTotalMs", values["https_total_ms"], (values["error"] as? String)?.takeIf { it.isNotEmpty() } ?: "https_total_unavailable")
        fields.observe("totalMs", values["total_ms"], "probe_total_unavailable")
        fields.observe("httpStatus", values["http_status"], (values["error"] as? String)?.takeIf { it.isNotEmpty() } ?: "http_status_unavailable")
        fields.observe("tlsVersion", values["tls_version"], (values["tls_error"] as? String)?.takeIf { it.isNotEmpty() } ?: "tls_version_unavailable")
        fields.observe("tlsCipher", values["tls_cipher"], (values["tls_error"] as? String)?.takeIf { it.isNotEmpty() } ?: "tls_cipher_unavailable")
        fields.observe("certSha256", values["cert_sha256"], (values["tls_error"] as? String)?.takeIf { it.isNotEmpty() } ?: "certificate_unavailable")
        fields.observe("exitIp", values["server_observed_ip"], (values["server_observed_ip_reason"] as? String)?.takeIf { it.isNotEmpty() } ?: "endpoint_echo_missing")
        fields.observe("serverObservedIpReason", values["server_observed_ip_reason"] ?: "endpoint_echo_missing")
        fields.observe("serverTimeIso", values["server_time_iso"], "endpoint_time_echo_missing")
        fields.observe("sni", host.takeUnless { it.contains(':') || it.split('.').let { parts -> parts.size == 4 && parts.all { part -> part.toIntOrNull()?.let { n -> n in 0..255 } == true } } }, "ip_literal_sni_omitted")
        fields.observe("tlsSource", "single platform-default SSLSocket connection for TCP, TLS, and HTTPS")
        fields.observe("error", values["error"] ?: "")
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
