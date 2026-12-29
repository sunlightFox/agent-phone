package dev.agentphone.probe

import android.app.ActivityManager
import android.content.IntentFilter
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Choreographer
import android.view.FrameMetrics
import android.view.Window
import android.view.Window.OnFrameMetricsAvailableListener
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import org.json.JSONObject

class AndroidProbeCollector(
    private val context: Context,
    private val windowProvider: (() -> Window?)? = null,
    private val guestProbePort: GuestProbePort? = null,
) : ProbeCollector {
    override fun collect(request: ProbeRequest): Map<String, Any?> {
        require(request.appId.isNotBlank()) { "appId is required" }
        require(request.side == "native" || request.side == "container") { "side must be native or container" }
        require(request.pairId?.isNotBlank() == true) { "pairId is required" }
        val rawSample = when (request.kind) {
            "network" -> network(request)
            "cold_launch" -> coldLaunch(request)
            "frames" -> frames(request)
            "crash_count" -> crashCount(request)
            else -> throw IllegalArgumentException("kind must be network, cold_launch, frames, or crash_count")
        }
        val actorKnown = request.actor in setOf("manual", "agent")
        val guest = request.side == "container"
        val port = guestProbePort ?: UnavailableGuestProbePort
        val guestIdentity = if (guest && request.kind != "network") port.processIdentity() else emptyMap()
        val guestFields = if (guest) {
            when (request.kind) {
                "cold_launch" -> port.launchCallbacks()
                "frames" -> port.frameSnapshot()
                "network" -> port.networkSnapshot()
                else -> port.exitReason()
            }
        } else emptyMap()
        val unavailable = buildSet<Any?> {
            for (fields in listOf(rawSample, guestIdentity, guestFields)) {
                addAll((fields["api_unavailable"] as? List<*>).orEmpty())
            }
            if (!actorKnown) add("actor_missing")
            if (guest && guestProbePort == null) add("guest_kernel_not_wired")
        }
        val mergedSample = metadata(request) + rawSample + guestIdentity + guestFields + mapOf(
            "actor" to request.actor,
            "actor_missing" to !actorKnown,
            "guest_ownership" to guestOwnershipFields(request.side, guestProbePort != null)["guest_ownership"],
            "api_unavailable" to unavailable.toList(),
        )
        return sampleEnvelope(mergedSample, request.evidenceLevel)
    }

    private fun coldLaunch(request: ProbeRequest): Map<String, Any?> {
        require(request.launchType in setOf("cold_guest", "cold_all", "hot")) { "invalid launchType" }
        val packageName = request.packageName ?: context.packageName
        require(packageName.isNotBlank()) { "packageName is required" }
        val base = perfBase(request, listOf("duration_ms", "first_frame_ms", "interactive_ms"))
        val intent = context.packageManager.getLaunchIntentForPackage(packageName)
            ?: return base + dispatchOnlyFields(null, "launch_intent_unavailable")
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val timer = LaunchTimer(MonotonicClock { SystemClock.elapsedRealtime() }, LaunchPort {
            context.startActivity(intent)
        })
        return try {
            timer.start(packageName)
            base + dispatchOnlyFields(timer.finish())
        } catch (failure: Exception) {
            base + dispatchOnlyFields(null, failure.javaClass.simpleName)
        }
    }

    private fun frames(request: ProbeRequest): Map<String, Any?> {
        require(request.durationSeconds in 1..3600) { "durationSeconds must be 1..3600" }
        require(request.frameSource in setOf("choreographer", "frame_metrics")) { "invalid frameSource" }
        val hz = refreshRate()
        val capture = when {
            Looper.myLooper() == Looper.getMainLooper() -> FrameCapture(failure = "frame_capture_requires_worker_thread")
            request.frameSource == "choreographer" -> captureFrames(null, request.durationSeconds, hz)
            else -> windowProvider?.invoke()?.let { captureFrames(it, request.durationSeconds, hz) }
                ?: FrameCapture(failure = "window_metrics_unavailable")
        }
        val unavailable = buildList {
            if (capture.counts == null) addAll(listOf("frames_total", "frames_late"))
            if (capture.elapsedSeconds == null) add("scroll_seconds")
        }
        val expected = request.scrollSeconds ?: request.durationSeconds.toDouble()
        return perfBase(request, unavailable) + capture.fields(request.frameSource, expected) + ("refresh_hz" to hz)
    }

    private fun captureFrames(window: Window?, seconds: Int, hz: Double): FrameCapture {
        val handler = Handler(Looper.getMainLooper())
        val done = CountDownLatch(1)
        val values = mutableListOf<Long>()
        val started = AtomicLong(-1L)
        fun elapsed() = started.get().takeIf { it >= 0 }?.let { (SystemClock.elapsedRealtime() - it) / 1000.0 }

        // Only the main looper mutates the sample. The worker reads it after countDown.
        var detach: (() -> Unit)? = null
        var elapsedSeconds: Double? = null
        var failure: String? = null
        val stop = Runnable {
            if (done.count == 0L) return@Runnable
            elapsedSeconds = elapsed()
            try {
                detach?.invoke()
            } catch (e: Exception) {
                failure = "frame_detach_" + e.javaClass.simpleName
            } finally {
                done.countDown()
            }
        }
        val start = Runnable {
            try {
                if (window == null) {
                    val choreographer = Choreographer.getInstance()
                    val callback = object : Choreographer.FrameCallback {
                        override fun doFrame(frameTimeNanos: Long) {
                            if (done.count == 0L) return
                            values += frameTimeNanos
                            choreographer.postFrameCallback(this)
                        }
                    }
                    choreographer.postFrameCallback(callback)
                    detach = { choreographer.removeFrameCallback(callback) }
                } else {
                    val listener = OnFrameMetricsAvailableListener { _, metrics, _ ->
                        if (done.count != 0L) values += metrics.getMetric(FrameMetrics.TOTAL_DURATION)
                    }
                    window.addOnFrameMetricsAvailableListener(listener, handler)
                    detach = { window.removeOnFrameMetricsAvailableListener(listener) }
                }
                started.set(SystemClock.elapsedRealtime())
                // Stop independently of callbacks, including a completely idle window.
                if (!handler.postDelayed(stop, seconds * 1000L)) {
                    failure = "frame_stop_schedule_failed"
                    stop.run()
                }
            } catch (e: Exception) {
                failure = "frame_start_" + e.javaClass.simpleName
                stop.run()
            }
        }
        if (!handler.post(start)) return FrameCapture(failure = "frame_start_schedule_failed")
        val waitFailure = try {
            if (done.await(seconds + 10L, TimeUnit.SECONDS)) null else "frame_capture_timeout"
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            "frame_capture_interrupted"
        }
        if (waitFailure != null) {
            handler.removeCallbacks(start)
            handler.removeCallbacks(stop)
            handler.post(stop)
            return FrameCapture(elapsedSeconds = elapsed(), failure = waitFailure)
        }
        if (failure != null) return FrameCapture(elapsedSeconds = elapsedSeconds, failure = failure)
        return try {
            val counts = if (window == null) FrameCounter.choreographer(values, hz)
                else FrameCounter.frameMetrics(values, hz)
            FrameCapture(counts, elapsedSeconds)
        } catch (_: IllegalArgumentException) {
            FrameCapture(elapsedSeconds = elapsedSeconds, failure = "invalid_frame_metrics")
        }
    }

    private fun crashCount(request: ProbeRequest): Map<String, Any?> {
        val pkg = request.packageName ?: context.packageName
        val base = perfBase(request) + mapOf("status" to "ok", "launch_type" to "stability", "run_minutes" to request.runMinutes)
        if (Build.VERSION.SDK_INT < 30) return base + mapOf("crash_count" to null, "anr_count" to null, "api_unavailable" to listOf("crash_count", "anr_count"), "unavailable_reason" to "getHistoricalProcessExitReasons_requires_api_30")
        if (pkg != context.packageName) return base + mapOf("crash_count" to null, "anr_count" to null, "api_unavailable" to listOf("crash_count", "anr_count"), "unavailable_reason" to "exit_reasons_only_available_for_own_package")
        val end = System.currentTimeMillis()
        val start = end - request.windowMinutes.coerceAtLeast(1) * 60_000L
        val manager = context.getSystemService(ActivityManager::class.java)
        val exits = manager.getHistoricalProcessExitReasons(pkg, 0, 0).filter { it.timestamp in start..end }
        return base + mapOf(
            // Android ApplicationExitInfo reason constants are CRASH=4 and ANR=6.
            "crash_count" to exits.count { it.reason == 4 },
            "anr_count" to exits.count { it.reason == 6 },
            "window_minutes" to request.windowMinutes,
        )
    }

    private fun network(request: ProbeRequest): Map<String, Any?> {
        val endpoint = request.endpointUrl ?: throw IllegalArgumentException("endpointUrl is required for network")
        val url = URL(endpoint)
        require(url.protocol.equals("https", ignoreCase = true) && url.host.isNotBlank() && url.userInfo == null) { "endpointUrl must be HTTPS and contain no user credentials" }
        val host = url.host
        val sniHost = host.removePrefix("[").removeSuffix("]")
        val ipLiteral = isIpLiteral(sniHost)
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val active = cm.activeNetwork
        val caps = active?.let(cm::getNetworkCapabilities)
        val lp = active?.let(cm::getLinkProperties)
        val transports = caps?.let { c -> listOf(
            NetworkCapabilities.TRANSPORT_WIFI to "WIFI", NetworkCapabilities.TRANSPORT_CELLULAR to "CELLULAR",
            NetworkCapabilities.TRANSPORT_ETHERNET to "ETHERNET", NetworkCapabilities.TRANSPORT_BLUETOOTH to "BLUETOOTH",
            NetworkCapabilities.TRANSPORT_VPN to "VPN", NetworkCapabilities.TRANSPORT_USB to "USB",
        ).filter { c.hasTransport(it.first) }.map { it.second } }
        val privateDns = lp?.isPrivateDnsActive
        val privateHost = lp?.privateDnsServerName
        val proxy = lp?.httpProxy?.let { p ->
            val pacUrl = p.pacFileUrl?.toString()?.takeIf { it.isNotBlank() }
            if (p.host.isNullOrBlank() && pacUrl == null) "DIRECT"
            else mapOf("host" to p.host, "port" to p.port, "pac_url" to pacUrl, "exclusion_list" to p.exclusionList.toList())
        } ?: if (lp != null) "DIRECT" else null
        val fields = linkedMapOf<String, Any?>(
            "probe_id" to "${request.pairId}-${request.side}-${SystemClock.elapsedRealtimeNanos()}", "pair_id" to request.pairId,
            "side" to request.side, "app_id" to request.appId, "timestamp_iso" to nowIso(),
            "endpoint_id" to host, "dns_query_name" to host,
            "dns_servers" to lp?.dnsServers?.mapNotNull { it.hostAddress }?.sorted(),
            "private_dns_mode" to if (privateDns == null) null else if (!privateDns) "off" else if (privateHost.isNullOrBlank()) "opportunistic" else "hostname",
            "private_dns_hostname" to if (privateDns == null) null else if (!privateDns) "off" else privateHost,
            "network_id" to active?.toString(), "transports" to transports,
            "validated" to caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
            "metered" to caps?.let { !it.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) },
            "roaming" to caps?.let { !it.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING) },
            "proxy" to proxy, "vpn_active" to caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN),
            "sni" to sniHost.takeUnless { ipLiteral },
            "sni_note" to if (ipLiteral) "IP literal host, SNI omitted from independent TLS handshake" else "SNI set to endpoint host on independent TLS handshake",
            "tls_source" to TLS_SOURCE,
            "nat_change_explained" to false, "explanation_note" to "",
        )
        return collectEndpoint(
            fields,
            resolveDns = { InetAddress.getAllByName(sniHost).mapNotNull { it.hostAddress }.distinct().sorted() },
            httpsGet = { response -> httpsGet(url, response) },
            tlsHandshake = { tlsHandshake(sniHost, url.port.takeIf { it >= 0 } ?: 443) },
        )
    }

    private fun httpsGet(url: URL, fields: MutableMap<String, Any?>) {
        val connection = url.openConnection() as HttpsURLConnection
        try {
            connection.connectTimeout = 15_000
            connection.readTimeout = 15_000
            connection.requestMethod = "GET"
            val status = connection.responseCode
            fields["http_status"] = status
            fields["tls_cipher"] = runCatching { connection.cipherSuite }.getOrNull()
            val host = url.host.removePrefix("[").removeSuffix("]")
            val ipLiteral = isIpLiteral(host)
            fields["sni"] = host.takeUnless { ipLiteral }
            fields["sni_note"] = if (ipLiteral) "IP literal host, SNI omitted from independent TLS handshake" else "SNI set to endpoint host on independent TLS handshake"
            fields["cert_sha256"] = runCatching {
                connection.serverCertificates.firstOrNull()?.encoded?.let(::sha256)
            }.getOrNull()
            val stream = if (status >= 400) connection.errorStream else connection.inputStream
            val body = stream?.use { readEndpointBody(it) }
            if (!body.isNullOrBlank()) runCatching {
                val json = JSONObject(body)
                fields["server_observed_ip"] = json.optString("server_observed_ip").takeIf { it.isNotBlank() }
                fields["server_time_iso"] = json.optString("server_time_iso").takeIf { it.isNotBlank() }
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun tlsHandshake(host: String, port: Int): TlsHandshakeResult {
        val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
        val socket = factory.createSocket() as SSLSocket
        socket.use {
            it.connect(InetSocketAddress(host, port), TLS_TIMEOUT_MS)
            it.soTimeout = TLS_TIMEOUT_MS
            val parameters = it.sslParameters
            parameters.endpointIdentificationAlgorithm = "HTTPS"
            if (!isIpLiteral(host)) parameters.serverNames = listOf(SNIHostName(host))
            it.sslParameters = parameters
            it.startHandshake()
            val session = it.session
            return TlsHandshakeResult(session.protocol, session.cipherSuite)
        }
    }

    private fun isIpLiteral(host: String): Boolean {
        if (host.contains(':')) return true
        val parts = host.split('.')
        return parts.size == 4 && parts.all { part ->
            part.isNotEmpty() && part.all(Char::isDigit) && part.toIntOrNull()?.let { it in 0..255 } == true
        }
    }

    private companion object {
        const val TLS_TIMEOUT_MS = 15_000
    }

    private fun perfBase(request: ProbeRequest, unavailable: List<String> = emptyList()): Map<String, Any?> {
        val temperature = temperatureC()
        return mapOf(
            "pair_id" to request.pairId, "app_id" to request.appId, "side" to request.side,
            "actor" to request.actor,
            "launch_type" to request.launchType, "duration_ms" to null,
            "first_frame_ms" to null, "frames_total" to null, "frames_late" to null,
            "scroll_seconds" to null, "run_minutes" to null, "crash_count" to null, "anr_count" to null,
            "order_index" to request.orderIndex, "temp_c" to temperature, "refresh_hz" to refreshRate(),
            "timestamp_iso" to nowIso(), "failure_reason" to null,
            "api_unavailable" to if (temperature == null) unavailable + "temp_c" else unavailable,
        )
    }

    private fun metadata(request: ProbeRequest): Map<String, Any?> = mapOf(
        "evidence_level" to request.evidenceLevel.name, "device_fingerprint" to Build.FINGERPRINT,
        "api_level" to Build.VERSION.SDK_INT, "abi" to Build.SUPPORTED_ABIS.firstOrNull(), "refresh_hz" to refreshRate(),
        "temperature_source" to "battery_sticky_broadcast",
        "package_name" to request.packageName,
    )

    @Suppress("DEPRECATION")
    private fun refreshRate(): Double = context.getSystemService(android.view.WindowManager::class.java).defaultDisplay.refreshRate.toDouble()
    @Suppress("DEPRECATION")
    private fun temperatureC(): Double? {
        return try {
            val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
            val value = intent.getIntExtra(android.os.BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
            if (value == Int.MIN_VALUE) null else value / 10.0
        } catch (_: Exception) { null }
    }
    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}

class FrameMetricsCapture(private val window: Window) {
    private val values = java.util.Collections.synchronizedList(mutableListOf<Long>())
    private val handler = Handler(Looper.getMainLooper())
    private val listener = OnFrameMetricsAvailableListener { _, metrics, _ -> values += metrics.getMetric(FrameMetrics.TOTAL_DURATION) }
    fun start() { check(Looper.myLooper() == Looper.getMainLooper()); window.addOnFrameMetricsAvailableListener(listener, handler) }
    fun stop(refreshHz: Double): FrameCounts {
        check(Looper.myLooper() == Looper.getMainLooper()); window.removeOnFrameMetricsAvailableListener(listener)
        return FrameCounter.frameMetrics(values.toList(), refreshHz)
    }
}
