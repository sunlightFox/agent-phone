package dev.agentphone.probe

import java.io.InputStream
import java.net.SocketTimeoutException

fun interface EndpointClock { fun nowMs(): Long }

data class EndpointTimeouts(
    val dnsMs: Long = 1_500,
    val tcpMs: Long = 2_000,
    val tlsMs: Long = 2_000,
    val httpsMs: Long = 2_500,
    val totalMs: Long = 7_500,
) {
    init { require(listOf(dnsMs, tcpMs, tlsMs, httpsMs, totalMs).all { it > 0 }) }
}

data class EndpointHttpResponse(val status: Int, val body: String)

/** One transport object is carried through TCP, TLS, and HTTP so no second
 * resolver lookup or handshake is needed for a timing sample. */
interface TimedEndpointSession : AutoCloseable {
    fun handshake(host: String, includeSni: Boolean, timeoutMs: Long): TlsHandshakeResult
    fun get(url: String, timeoutMs: Long, onFirstByte: () -> Unit): EndpointHttpResponse
}

interface TimedEndpointConnector {
    fun resolve(host: String, timeoutMs: Long): List<String>
    fun connect(address: String, host: String, port: Int, timeoutMs: Long): TimedEndpointSession
}

/** Pure timing orchestration. The Android adapter supplies the socket and
 * monotonic clock, while JVM tests exercise ordering, errors, and budgets. */
class EndpointProbeRunner(
    private val clock: EndpointClock,
    private val connector: TimedEndpointConnector,
    private val timeouts: EndpointTimeouts = EndpointTimeouts(),
) {
    fun collect(url: String, host: String, port: Int, ipLiteral: Boolean): Map<String, Any?> {
        val started = clock.nowMs()
        val deadline = started + timeouts.totalMs
        fun budget(stage: Long): Long {
            val remaining = deadline - clock.nowMs()
            if (remaining <= 0) throw SocketTimeoutException("probe_total_timeout")
            return minOf(stage, remaining).coerceAtLeast(1)
        }
        fun elapsed(from: Long) = (clock.nowMs() - from).coerceAtLeast(0)
        val out = linkedMapOf<String, Any?>(
            "dns_answers" to null, "dns_ms" to null, "dns_error" to "",
            "tcp_connect_ms" to null, "tcp_error" to "",
            "tls_handshake_ms" to null, "tls_error" to "",
            "https_ttfb_ms" to null, "https_total_ms" to null, "total_ms" to null,
            "http_status" to null, "error" to "", "tls_version" to null,
            "tls_cipher" to null, "cert_sha256" to null,
            "server_observed_ip" to null, "server_observed_ip_reason" to "endpoint_echo_missing",
            "server_time_iso" to null,
        )
        var session: TimedEndpointSession? = null
        try {
            val dnsStart = clock.nowMs()
            val addresses = try {
                val stageBudget = budget(timeouts.dnsMs)
                connector.resolve(host, stageBudget).also {
                    if (elapsed(dnsStart) > stageBudget) throw SocketTimeoutException("DNS timeout")
                }.distinct()
                    .also { require(it.isNotEmpty()) { "empty_dns_answer" } }
            } catch (failure: Exception) {
                out["dns_ms"] = null
                out["dns_error"] = failure.javaClass.simpleName
                out["tcp_error"] = "not_run_after_dns_failure"
                out["tls_error"] = "not_run_after_dns_failure"
                out["error"] = failure.javaClass.simpleName
                out["server_observed_ip_reason"] = "not_reached_after_dns_failure"
                return out + ("total_ms" to elapsed(started))
            }
            out["dns_ms"] = elapsed(dnsStart)
            out["dns_answers"] = addresses

            val tcpStart = clock.nowMs()
            val activeSession = try {
                val stageBudget = budget(timeouts.tcpMs)
                connector.connect(addresses.first(), host, port, stageBudget).also {
                    if (elapsed(tcpStart) > stageBudget) {
                        runCatching { it.close() }
                        throw SocketTimeoutException("TCP connect timeout")
                    }
                }
                    .also { out["tcp_connect_ms"] = elapsed(tcpStart) }
            } catch (failure: Exception) {
                out["tcp_connect_ms"] = null
                out["tcp_error"] = failure.javaClass.simpleName
                out["tls_error"] = "not_run_after_tcp_failure"
                out["error"] = failure.javaClass.simpleName
                out["server_observed_ip_reason"] = "not_reached_after_tcp_failure"
                return out + ("total_ms" to elapsed(started))
            }
            session = activeSession

            val tlsStart = clock.nowMs()
            try {
                val stageBudget = budget(timeouts.tlsMs)
                val tls = activeSession.handshake(host, !ipLiteral, stageBudget)
                if (elapsed(tlsStart) > stageBudget) throw SocketTimeoutException("TLS handshake timeout")
                out["tls_handshake_ms"] = elapsed(tlsStart)
                out["tls_version"] = tls.protocol
                out["tls_cipher"] = tls.cipher
                out["cert_sha256"] = tls.certSha256
                if (tls.protocol == null) throw IllegalStateException("TLS protocol unavailable")
            } catch (failure: Exception) {
                out["tls_handshake_ms"] = null
                out["tls_error"] = failure.javaClass.simpleName
                out["error"] = failure.javaClass.simpleName
                out["server_observed_ip_reason"] = "not_reached_after_tls_failure"
                return out + ("total_ms" to elapsed(started))
            }

            val httpsStart = clock.nowMs()
            var firstByteAt: Long? = null
            try {
                val stageBudget = budget(timeouts.httpsMs)
                val response = activeSession.get(url, stageBudget) {
                    if (firstByteAt == null) firstByteAt = clock.nowMs()
                }
                if (elapsed(httpsStart) > stageBudget) throw SocketTimeoutException("HTTPS timeout")
                out["https_ttfb_ms"] = firstByteAt?.let { (it - httpsStart).coerceAtLeast(0) }
                out["https_total_ms"] = elapsed(httpsStart)
                out["http_status"] = response.status
                readEcho(response.body, out)
            } catch (failure: Exception) {
                out["https_ttfb_ms"] = firstByteAt?.let { (it - httpsStart).coerceAtLeast(0) }
                out["https_total_ms"] = null
                out["error"] = failure.javaClass.simpleName
                out["server_observed_ip_reason"] = "endpoint_response_unavailable"
            }
            return out + ("total_ms" to elapsed(started))
        } finally {
            runCatching { session?.close() }
        }
    }

    private fun readEcho(body: String, out: MutableMap<String, Any?>) {
        if (body.isBlank()) return
        runCatching {
            val json = org.json.JSONObject(body)
            out["server_observed_ip"] = (json.opt("server_observed_ip") as? String)?.takeIf { it.isNotBlank() }
            out["server_observed_ip_reason"] = if (out["server_observed_ip"] == null) "endpoint_echo_missing" else null
            out["server_time_iso"] = (json.opt("server_time_iso") as? String)?.takeIf { it.isNotBlank() }
        }.onFailure { out["server_observed_ip_reason"] = "endpoint_json_unavailable" }
    }
}

internal fun readEndpointBody(stream: InputStream): String {
    // Bound bytes before decoding, including for chunked and error responses.
    val buffer = ByteArray(64 * 1024)
    var size = 0
    while (size < buffer.size) {
        val count = stream.read(buffer, size, buffer.size - size)
        if (count <= 0) break
        size += count
    }
    return String(buffer, 0, size, Charsets.UTF_8)
}

/** TLS facts collected from the same SSLSocket used for the HTTPS request. */
data class TlsHandshakeResult(
    val protocol: String?,
    val cipher: String? = null,
    val certSha256: String? = null,
)

internal const val TLS_SOURCE =
    "dns, TCP connect, TLS handshake, and HTTPS request use one timed SSLSocket session"
