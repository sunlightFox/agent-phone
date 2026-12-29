package dev.agentphone.probe

/** Engine-owned observations for a real guest process and guest surfaces. All times use elapsedRealtime milliseconds. */
interface GuestProbePort {
    fun processIdentity(): Map<String, Any?>
    fun launchCallbacks(): Map<String, Any?>
    /** Engine adapters use this timer and forward actual guest callbacks to firstFrame/interactive. */
    fun newLaunchTimer(clock: MonotonicClock, dispatch: LaunchPort): LaunchTimer = LaunchTimer(clock, dispatch)
    fun frameSnapshot(): Map<String, Any?>
    fun networkSnapshot(): Map<String, Any?>
    fun exitReason(): Map<String, Any?>
}

/** Explicitly unavailable until the engine lane wires guest process and surface instrumentation. */
object UnavailableGuestProbePort : GuestProbePort {
    private fun unavailable() = mapOf("api_unavailable" to listOf("guest_kernel_not_wired"))
    override fun processIdentity() = unavailable() + mapOf("pid" to null, "process_name" to null)
    override fun launchCallbacks() = unavailable() + mapOf("dispatch_ms" to null, "first_frame_ms" to null, "interactive_ms" to null)
    override fun frameSnapshot() = unavailable() + mapOf("frames_total" to null, "frames_late" to null, "frame_scope" to null)
    override fun networkSnapshot() = unavailable()
    override fun exitReason() = unavailable() + mapOf("exit_reason" to null)
}

/** Pure ownership label used by collectors and unit tests. */
fun guestOwnershipFields(side: String?, portInjected: Boolean): Map<String, Any?> = when {
    side != "container" -> mapOf("guest_ownership" to "host_package")
    !portInjected -> mapOf("guest_ownership" to "unverified", "api_unavailable" to listOf("guest_kernel_not_wired"))
    else -> mapOf("guest_ownership" to "port_injected")
}
