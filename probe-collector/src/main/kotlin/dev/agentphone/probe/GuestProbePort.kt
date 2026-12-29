package dev.agentphone.probe

/** Engine-owned observations for a real guest process and guest surfaces. All times use elapsedRealtime milliseconds. */
interface GuestProbePort {
    fun processIdentity(): Map<String, Any?>
    fun launchCallbacks(): Map<String, Any?>
    /** Engine adapters use this timer and forward actual guest callbacks to firstFrame/interactive. */
    fun newLaunchTimer(clock: MonotonicClock, dispatch: LaunchPort): LaunchTimer = LaunchTimer(clock, dispatch)
    fun frameSnapshot(): Map<String, Any?>
    fun networkSnapshot(): Map<String, Any?>
    /** Read-only signal snapshot from inside the guest process. */
    fun signalSnapshot(endpointUrls: List<String>): Map<String, Any?> = mapOf(
        "api_unavailable" to listOf("guest_signal_snapshot_not_wired"),
        "network_probe_results" to emptyList<Map<String, Any?>>(),
    )
    /** Implement inside the guest process to time its own resolver/socket path.
     * The default keeps older engine adapters source-compatible and explicit. */
    fun networkProbe(endpointUrl: String): Map<String, Any?> = networkSnapshot() + mapOf(
        "dns_ms" to null, "tcp_connect_ms" to null, "tls_handshake_ms" to null,
        "https_ttfb_ms" to null, "https_total_ms" to null, "total_ms" to null,
        "http_status" to null, "server_observed_ip" to null,
        "server_observed_ip_reason" to "guest_endpoint_probe_not_implemented",
        "api_unavailable" to listOf("guest_endpoint_probe_not_implemented"),
    )
    fun exitReason(): Map<String, Any?>
}

/** Explicitly unavailable until the engine lane wires guest process and surface instrumentation. */
object UnavailableGuestProbePort : GuestProbePort {
    private fun unavailable() = mapOf("api_unavailable" to listOf("guest_kernel_not_wired"))
    override fun processIdentity() = unavailable() + mapOf("pid" to null, "process_name" to null)
    override fun launchCallbacks() = unavailable() + mapOf("dispatch_ms" to null, "first_frame_ms" to null, "interactive_ms" to null)
    override fun frameSnapshot() = unavailable() + mapOf("frames_total" to null, "frames_late" to null, "frame_scope" to null)
    override fun networkSnapshot() = unavailable()
    override fun signalSnapshot(endpointUrls: List<String>) = unavailable() + mapOf(
        "network_probe_results" to emptyList<Map<String, Any?>>(),
    )
    override fun networkProbe(endpointUrl: String) = unavailable() + mapOf(
        "dns_answers" to null, "dns_servers" to null, "network_type" to null, "transports" to null,
        "private_dns_mode" to null, "private_dns_hostname" to null, "proxy" to null,
        "dns_ms" to null, "tcp_connect_ms" to null,
        "tls_handshake_ms" to null, "https_ttfb_ms" to null, "https_total_ms" to null,
        "total_ms" to null, "http_status" to null, "tls_version" to null, "tls_cipher" to null,
        "cert_sha256" to null, "sni" to null, "server_observed_ip" to null, "server_time_iso" to null,
        "server_observed_ip_reason" to "guest_kernel_not_wired",
    )
    override fun exitReason() = unavailable() + mapOf("exit_reason" to null)
}

/** Pure ownership label used by collectors and unit tests. */
fun guestOwnershipFields(side: String?, portInjected: Boolean): Map<String, Any?> = when {
    side != "container" -> mapOf("guest_ownership" to "host_package")
    !portInjected -> mapOf("guest_ownership" to "unverified", "api_unavailable" to listOf("guest_kernel_not_wired"))
    else -> mapOf("guest_ownership" to "port_injected")
}
