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
import java.net.Proxy
import java.net.ProxySelector
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeoutException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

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
            "signals" -> if (request.side == "container") {
                if (guestProbePort == null) UnavailableGuestProbePort.signalSnapshot(request.signalEndpointUrls)
                else guestProbePort.signalSnapshot(request.signalEndpointUrls)
            } else SignalCollector.collect(
                context = context, side = request.side ?: "native", pairId = request.pairId!!,
                endpointUrls = request.signalEndpointUrls, hostPackage = context.packageName,
            )
            "network" -> if (request.side == "container") {
                if (guestProbePort == null) UnavailableGuestProbePort.networkProbe(request.endpointUrl.orEmpty())
                else guestProbePort.networkProbe(request.endpointUrl.orEmpty())
            } else network(request)
            "cold_launch" -> coldLaunch(request)
            "frames" -> frames(request)
            "crash_count" -> crashCount(request)
            else -> throw IllegalArgumentException("kind must be network, cold_launch, frames, or crash_count")
        }
        val actorKnown = request.actor in setOf("manual", "agent")
        val guest = request.side == "container"
        val port = guestProbePort ?: UnavailableGuestProbePort
        val guestIdentity = if (guest && request.kind !in setOf("network", "signals")) port.processIdentity() else emptyMap()
        val guestFields = if (guest && request.kind != "signals") {
            when (request.kind) {
                "cold_launch" -> port.launchCallbacks()
                "frames" -> port.frameSnapshot()
                "network" -> emptyMap()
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
            "network_type" to transports?.let { it.sorted().joinToString("+").ifBlank { "UNKNOWN" } },
            "validated" to caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
            "metered" to caps?.let { !it.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) },
            "roaming" to caps?.let { !it.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING) },
            "proxy" to proxy, "vpn_active" to caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN),
            "sni" to sniHost.takeUnless { ipLiteral },
            "sni_note" to if (ipLiteral) "IP literal host, SNI omitted" else "SNI set to endpoint host",
            "tls_source" to TLS_SOURCE,
            "nat_change_explained" to false, "explanation_note" to "",
        )
        val endpointFields = runCatching {
            val proxy = selectEndpointProxy(url, lp?.httpProxy?.host, lp?.httpProxy?.port ?: 0,
                lp?.httpProxy?.pacFileUrl?.toString())
            EndpointProbeRunner(
                EndpointClock { SystemClock.elapsedRealtime() }, AndroidEndpointConnector(proxy),
            ).collect(endpoint, sniHost, url.port.takeIf { it >= 0 } ?: 443, ipLiteral)
        }.getOrElse { failure -> mapOf(
            "dns_answers" to null, "dns_ms" to null, "dns_error" to "",
            "tcp_connect_ms" to null, "tcp_error" to failure.javaClass.simpleName,
            "tls_handshake_ms" to null, "tls_error" to "not_run_after_proxy_resolution_failure",
            "https_ttfb_ms" to null, "https_total_ms" to null, "total_ms" to null,
            "http_status" to null, "error" to failure.javaClass.simpleName,
            "tls_version" to null, "tls_cipher" to null, "cert_sha256" to null,
            "server_observed_ip" to null, "server_observed_ip_reason" to "proxy_resolution_unavailable",
            "server_time_iso" to null,
        ) }
        val merged = fields + endpointFields + mapOf(
            "sni" to sniHost.takeUnless { ipLiteral },
            "sni_note" to if (ipLiteral) "IP literal host, SNI omitted" else "SNI set to endpoint host",
            "tls_source" to "single platform-default SSLSocket connection for TCP, TLS, and HTTPS",
        )
        val missing = merged.filterValues { it == null }.keys.toList()
        return merged + ("api_unavailable" to missing)
    }

    private fun isIpLiteral(host: String): Boolean {
        if (host.contains(':')) return true
        val parts = host.split('.')
        return parts.size == 4 && parts.all { part ->
            part.isNotEmpty() && part.all(Char::isDigit) && part.toIntOrNull()?.let { it in 0..255 } == true
        }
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
}

fun selectEndpointProxy(url: URL, linkProxyHost: String?, linkProxyPort: Int, pacUrl: String?): Proxy {
    val selected = runCatching { ProxySelector.getDefault()?.select(URI(url.toString()))?.firstOrNull() }.getOrNull()
    if (selected != null && selected.type() != Proxy.Type.DIRECT) return selected
    if (!pacUrl.isNullOrBlank()) throw IOException("PAC proxy selector unavailable")
    // LinkProperties is authoritative when Android exposes an explicit proxy but
    // the JVM selector does not reflect it. Never silently send the sample direct.
    return if (!linkProxyHost.isNullOrBlank() && linkProxyPort in 1..65535) {
        Proxy(Proxy.Type.HTTP, InetSocketAddress(linkProxyHost, linkProxyPort))
    } else Proxy.NO_PROXY
}

class AndroidEndpointConnector(private val proxy: Proxy) : TimedEndpointConnector {
    override fun resolve(host: String, timeoutMs: Long): List<String> {
        val future = dnsExecutor.submit<List<String>> {
            InetAddress.getAllByName(host).mapNotNull { it.hostAddress }.distinct().sorted()
        }
        return try {
            future.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (failure: Exception) {
            future.cancel(true)
            if (failure is java.util.concurrent.ExecutionException && failure.cause is Exception) {
                throw failure.cause as Exception
            }
            if (failure is TimeoutException) throw SocketTimeoutException("DNS timeout")
            throw failure
        }
    }

    override fun connect(address: String, host: String, port: Int, timeoutMs: Long): TimedEndpointSession {
        val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
        val socket: SSLSocket
        if (proxy.type() == Proxy.Type.HTTP) {
            val proxyAddress = proxy.address() as? InetSocketAddress
                ?: throw IOException("HTTP proxy address unavailable")
            val tunnel = Socket()
            val connectDeadline = SystemClock.elapsedRealtime() + timeoutMs
            fun useRemainingConnectBudget() {
                val remaining = connectDeadline - SystemClock.elapsedRealtime()
                if (remaining <= 0) throw SocketTimeoutException("Proxy connect timeout")
                tunnel.soTimeout = remaining.toInt().coerceAtLeast(1)
            }
            tunnel.connect(proxyAddress, timeoutMs.toInt().coerceAtLeast(1))
            useRemainingConnectBudget()
            // Match normal HTTPS-over-HTTP-proxy behavior. The proxy resolves
            // the origin hostname for CONNECT, while TLS still uses that same
            // hostname for SNI and certificate verification.
            val destination = if (host.contains(':')) "[$host]" else host
            val out = tunnel.getOutputStream()
            out.write("CONNECT $destination:$port HTTP/1.1\r\nHost: $destination:$port\r\nProxy-Connection: Keep-Alive\r\n\r\n".toByteArray(Charsets.US_ASCII))
            out.flush()
            val input = BufferedInputStream(tunnel.getInputStream())
            val statusLine = readAsciiLine(input, 8192, beforeRead = ::useRemainingConnectBudget)
            while (readAsciiLine(input, 8192, beforeRead = ::useRemainingConnectBudget).isNotEmpty()) Unit
            if (!statusLine.startsWith("HTTP/") || statusLine.split(' ').getOrNull(1)?.toIntOrNull() != 200) {
                tunnel.close()
                throw IOException("ProxyConnectRejected")
            }
            socket = factory.createSocket(tunnel, host, port, true) as SSLSocket
        } else if (proxy.type() == Proxy.Type.DIRECT) {
            val transport = Socket()
            transport.connect(InetSocketAddress(InetAddress.getByName(address), port), timeoutMs.toInt().coerceAtLeast(1))
            socket = factory.createSocket(transport, host, port, true) as SSLSocket
        } else {
            throw IOException("UnsupportedProxyType_${proxy.type()}")
        }
        return AndroidEndpointSession(socket)
    }

    private companion object {
        // getAllByName can outlive interruption. A synchronous handoff bounds
        // resolver workers so timed-out probes cannot accumulate queued work.
        val dnsExecutor = ThreadPoolExecutor(0, 2, 20, TimeUnit.SECONDS, SynchronousQueue()) { runnable ->
            Thread(runnable, "agentphone-endpoint-dns").apply { isDaemon = true }
        }
    }
}

private class AndroidEndpointSession(private val socket: SSLSocket) : TimedEndpointSession {
    override fun handshake(host: String, includeSni: Boolean, timeoutMs: Long): TlsHandshakeResult {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        socket.soTimeout = timeoutMs.toInt().coerceAtLeast(1)
        val parameters = socket.sslParameters
        parameters.endpointIdentificationAlgorithm = "HTTPS"
        if (includeSni) parameters.serverNames = listOf(SNIHostName(host))
        socket.sslParameters = parameters
        // SO_TIMEOUT limits each individual read. A peer that trickles TLS
        // records could otherwise stretch the whole handshake beyond its
        // stage/total budget, so close the same socket at the absolute deadline.
        val timeoutTask: ScheduledFuture<*> = handshakeTimeouts.schedule(
            { runCatching { socket.close() } }, timeoutMs, TimeUnit.MILLISECONDS,
        )
        try {
            socket.startHandshake()
            if (SystemClock.elapsedRealtime() > deadline) throw SocketTimeoutException("TLS handshake timeout")
            val session = socket.session
            val certificate = session.peerCertificates.firstOrNull()?.encoded
            val digest = certificate?.let { MessageDigest.getInstance("SHA-256").digest(it).joinToString("") { b -> "%02x".format(b) } }
            return TlsHandshakeResult(session.protocol, session.cipherSuite, digest)
        } catch (failure: Exception) {
            if (SystemClock.elapsedRealtime() >= deadline) {
                throw SocketTimeoutException("TLS handshake timeout").also { it.initCause(failure) }
            }
            throw failure
        } finally {
            timeoutTask.cancel(false)
        }
    }

    override fun get(url: String, timeoutMs: Long, onFirstByte: () -> Unit): EndpointHttpResponse {
        socket.soTimeout = timeoutMs.toInt().coerceAtLeast(1)
        val target = URL(url)
        val path = (target.file.takeIf { it.isNotEmpty() } ?: "/")
        val host = target.host.removePrefix("[").removeSuffix("]")
        val hostValue = if (host.contains(':')) "[$host]" else host
        val hostHeader = if (target.port >= 0 && target.port != 443) "$hostValue:${target.port}" else hostValue
        socket.getOutputStream().apply {
            write("GET $path HTTP/1.1\r\nHost: $hostHeader\r\nAccept: application/json\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
            flush()
        }
        val input = BufferedInputStream(socket.getInputStream())
        val httpDeadline = SystemClock.elapsedRealtime() + timeoutMs
        fun useRemainingHttpBudget() {
            val remaining = httpDeadline - SystemClock.elapsedRealtime()
            if (remaining <= 0) throw SocketTimeoutException("HTTPS read timeout")
            socket.soTimeout = remaining.toInt().coerceAtLeast(1)
        }
        useRemainingHttpBudget()
        val first = input.read()
        if (first < 0) throw IOException("HTTP response ended before first byte")
        onFirstByte()
        val statusLine = readAsciiLine(input, 8192, first, ::useRemainingHttpBudget)
        val status = statusLine.split(' ').getOrNull(1)?.toIntOrNull() ?: throw IOException("InvalidHttpStatus")
        val headers = linkedMapOf<String, String>()
        var headerBytes = 0
        while (true) {
            val line = readAsciiLine(input, 8192, beforeRead = ::useRemainingHttpBudget)
            headerBytes += line.length
            if (headerBytes > 64 * 1024) throw IOException("HTTP headers too large")
            if (line.isEmpty()) break
            val separator = line.indexOf(':')
            if (separator > 0) headers[line.substring(0, separator).trim().lowercase()] = line.substring(separator + 1).trim()
        }
        val body = readHttpBody(input, headers, 64 * 1024, ::useRemainingHttpBudget)
        return EndpointHttpResponse(status, String(body, Charsets.UTF_8))
    }

    override fun close() { socket.close() }

    private companion object {
        val handshakeTimeouts = Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "agentphone-endpoint-tls-timeout").apply { isDaemon = true }
        }
    }
}

private fun readAsciiLine(input: BufferedInputStream, max: Int, first: Int? = null, beforeRead: () -> Unit = {}): String {
    val bytes = ByteArrayOutputStream()
    var next = first ?: run { beforeRead(); input.read() }
    while (next >= 0 && next != '\n'.code) {
        if (bytes.size() >= max) throw IOException("HTTP line too long")
        if (next != '\r'.code) bytes.write(next)
        beforeRead()
        next = input.read()
    }
    if (next < 0 && bytes.size() == 0) throw IOException("Unexpected HTTP EOF")
    return bytes.toString(Charsets.US_ASCII.name())
}

private fun readHttpBody(input: BufferedInputStream, headers: Map<String, String>, maxBytes: Int, beforeRead: () -> Unit): ByteArray {
    val result = ByteArrayOutputStream()
    val length = headers["content-length"]?.toLongOrNull()
    if (headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true) {
        while (result.size() < maxBytes) {
            val count = readAsciiLine(input, 128, beforeRead = beforeRead).substringBefore(';').trim().toIntOrNull(16)
                ?: throw IOException("InvalidChunkLength")
            if (count == 0) break
            val room = maxBytes - result.size()
            var remaining = minOf(count, room)
            val buffer = ByteArray(4096)
            while (remaining > 0) {
                beforeRead()
                val read = input.read(buffer, 0, minOf(buffer.size, remaining))
                if (read < 0) throw IOException("TruncatedChunk")
                result.write(buffer, 0, read); remaining -= read
            }
            if (count > room) break
            readAsciiLine(input, 8, beforeRead = beforeRead)
        }
    } else {
        var remaining = (length ?: Long.MAX_VALUE).coerceAtMost(maxBytes.toLong()).toInt()
        val buffer = ByteArray(4096)
        while (remaining > 0) {
            beforeRead()
            val read = input.read(buffer, 0, minOf(buffer.size, remaining))
            if (read < 0) break
            result.write(buffer, 0, read); remaining -= read
        }
    }
    return result.toByteArray()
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
