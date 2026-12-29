package dev.agentphone.probe

import java.io.InputStream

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

/** Result from the independent default SSLSocket handshake. */
internal data class TlsHandshakeResult(
    val protocol: String?,
    val cipher: String? = null,
)

internal const val TLS_SOURCE =
    "tls_version from independent default SSLSocket handshake; tls_cipher and cert_sha256 from HTTPS URLConnection"

/**
 * Merge an independent TLS probe without changing the HTTPS request outcome.
 *
 * This function deliberately keeps the two connection results separate. If
 * the independently negotiated cipher differs from the HTTPS URLConnection
 * cipher, it is retained as tls_probe_cipher instead of replacing tls_cipher.
 */
internal fun mergeTlsProbe(
    fields: MutableMap<String, Any?>,
    handshake: Result<TlsHandshakeResult>,
) {
    val result = handshake.getOrNull()
    fields["tls_source"] = TLS_SOURCE
    fields["tls_version"] = result?.protocol
    fields["tls_error"] = handshake.exceptionOrNull()?.javaClass?.simpleName ?: ""
    val probeCipher = result?.cipher
    val httpsCipher = fields["tls_cipher"]
    if (probeCipher != null && probeCipher != httpsCipher) {
        fields["tls_probe_cipher"] = probeCipher
    }
    fields["api_unavailable"] = fields.filterValues { it == null }.keys.toList()
}

internal fun collectEndpoint(
    network: Map<String, Any?>,
    resolveDns: () -> List<String>,
    httpsGet: (MutableMap<String, Any?>) -> Unit,
    tlsHandshake: (() -> TlsHandshakeResult)? = null,
): Map<String, Any?> {
    val fields = network.toMutableMap()
    // HttpsURLConnection exposes the cipher and certificates. The protocol is
    // filled by the independent default SSLSocket handshake below.
    mapOf(
        "tls_version" to null, "tls_cipher" to null, "cert_sha256" to null, "sni" to null,
        "http_status" to null, "server_observed_ip" to null, "server_time_iso" to null,
        "dns_error" to "", "error" to "", "tls_error" to "", "tls_source" to TLS_SOURCE,
    ).forEach { (key, value) -> fields.putIfAbsent(key, value) }
    fields["dns_answers"] = try {
        resolveDns()
    } catch (failure: Exception) {
        fields["dns_error"] = failure.javaClass.simpleName
        null
    }
    try {
        httpsGet(fields)
    } catch (failure: Exception) {
        fields["error"] = failure.javaClass.simpleName
    }
    if (tlsHandshake != null) {
        mergeTlsProbe(fields, runCatching { tlsHandshake() })
    }
    fields["api_unavailable"] = fields.filterValues { it == null }.keys.toList()
    return fields
}
