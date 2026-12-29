package dev.agentphone.probe

import java.time.Instant
import kotlin.math.abs

enum class EvidenceLevel { L0_SYNTHETIC, L0_HOST, L1_EMULATOR, L2_PHYSICAL, L3_XIAOMI14, UNKNOWN }
enum class LaunchStatus { OK, TIMEOUT, NOT_INTERACTIVE, FAIL }

data class LaunchSample(
    val startedAtMs: Long?,
    val dispatchTimestampMs: Long?,
    val firstFrameTimestampMs: Long?,
    val interactiveTimestampMs: Long?,
    val status: LaunchStatus,
) {
    val dispatchMs: Long? get() = elapsed(dispatchTimestampMs)
    val firstFrameMs: Long? get() = elapsed(firstFrameTimestampMs)
    val interactiveMs: Long? get() = elapsed(interactiveTimestampMs)
    val durationMs: Long? get() = dispatchMs
    val csvStatus: String get() = when (status) {
        LaunchStatus.OK -> "ok"
        LaunchStatus.TIMEOUT -> "timeout"
        LaunchStatus.NOT_INTERACTIVE -> "not_interactive"
        LaunchStatus.FAIL -> "fail"
    }
    private fun elapsed(timestampMs: Long?): Long? = if (startedAtMs == null || timestampMs == null) null else timestampMs - startedAtMs
}

fun interface MonotonicClock { fun nowMs(): Long }
fun interface LaunchPort { fun dispatch(appId: String): Unit }

class LaunchTimer(private val clock: MonotonicClock, private val port: LaunchPort) {
    private var startedAt: Long? = null
    private var dispatchAt: Long? = null
    private var firstFrameAt: Long? = null
    private var interactiveAt: Long? = null

    fun start(appId: String): Long {
        check(startedAt == null) { "launch timer already started" }
        startedAt = clock.nowMs()
        port.dispatch(appId)
        dispatchAt = clock.nowMs()
        return dispatchAt!! - startedAt!!
    }

    fun firstFrame(atMs: Long = clock.nowMs()) { if (startedAt != null && firstFrameAt == null) firstFrameAt = atMs }
    fun interactive(atMs: Long = clock.nowMs()) { if (startedAt != null && interactiveAt == null) interactiveAt = atMs }

    fun finish(timedOut: Boolean = false, requireInteractive: Boolean = true): LaunchSample {
        val start = startedAt ?: error("launch timer was not started")
        val dispatch = dispatchAt?.minus(start)
        val frame = firstFrameAt?.minus(start)
        val interactive = interactiveAt?.minus(start)
        val status = when {
            timedOut -> LaunchStatus.TIMEOUT
            interactive == null && requireInteractive -> LaunchStatus.NOT_INTERACTIVE
            dispatch != null -> LaunchStatus.OK
            else -> LaunchStatus.FAIL
        }
        return LaunchSample(start, dispatchAt, firstFrameAt, interactiveAt, status)
    }
}

// External startActivity returns before either target signal can be observed.
internal fun dispatchOnlyFields(measured: LaunchSample?, failure: String? = null): Map<String, Any?> = mapOf(
    "status" to if (measured == null) "fail" else "not_interactive",
    "measurement_complete" to false,
    "failure_reason" to (failure ?: "first_frame_and_interactive_signals_unavailable"),
    "duration_ms" to null,
    "duration_semantics" to "dispatch_only_no_first_frame_interactive_signal",
    "dispatch_ms" to measured?.dispatchMs,
    "first_frame_ms" to null,
    "interactive_ms" to null,
    "launch_started_timestamp_ms" to measured?.startedAtMs,
    "dispatch_timestamp_ms" to measured?.dispatchTimestampMs,
    "first_frame_timestamp_ms" to null,
    "interactive_timestamp_ms" to null,
)

/** Fields for a LaunchTimer sample with a real interactive callback. */
internal fun interactiveLaunchFields(measured: LaunchSample): Map<String, Any?> = mapOf(
    "status" to measured.csvStatus,
    "measurement_complete" to (measured.status == LaunchStatus.OK && measured.interactiveMs != null),
    "failure_reason" to if (measured.status == LaunchStatus.OK && measured.interactiveMs != null) null
        else "first_frame_or_interactive_signal_unavailable",
    "duration_ms" to measured.interactiveMs,
    "duration_semantics" to "interactive_callback",
    "dispatch_ms" to measured.dispatchMs,
    "first_frame_ms" to measured.firstFrameMs,
    "interactive_ms" to measured.interactiveMs,
    "launch_started_timestamp_ms" to measured.startedAtMs,
    "dispatch_timestamp_ms" to measured.dispatchTimestampMs,
    "first_frame_timestamp_ms" to measured.firstFrameTimestampMs,
    "interactive_timestamp_ms" to measured.interactiveTimestampMs,
)

data class FrameCounts(val framesTotal: Int, val framesLate: Int, val source: String)

internal data class FrameCapture(
    val counts: FrameCounts? = null,
    val elapsedSeconds: Double? = null,
    val failure: String? = null,
) {
    fun fields(source: String, expectedSeconds: Double): Map<String, Any?> {
        val choreographer = source == "choreographer"
        val reason = when {
            failure != null -> failure
            counts == null || counts.framesTotal == 0 -> "no_frame_callbacks"
            elapsedSeconds == null || elapsedSeconds <= 0 -> "frame_elapsed_unavailable"
            abs(elapsedSeconds - expectedSeconds) > expectedSeconds * 0.05 -> "scroll_duration_mismatch"
            else -> null
        }
        return mapOf(
            "launch_type" to "frame",
            "status" to if (reason == null) "ok" else "fail",
            "failure_reason" to reason,
            "frames_total" to counts?.framesTotal,
            "frames_late" to counts?.framesLate,
            "scroll_seconds" to elapsedSeconds,
            "expected_scroll_seconds" to expectedSeconds,
            "frame_scope" to if (choreographer) "collector_process" else "target_window",
            "frame_source" to if (choreographer) FrameCounter.VSYNC else FrameCounter.WINDOW,
            "frame_source_note" to if (choreographer) "late slots are max(0, round(callback gap / vsync interval) - 1)"
                else "late when Window FrameMetrics totalDuration exceeds one vsync interval",
        )
    }
}

object FrameCounter {
    internal const val VSYNC = "choreographer_vsync_gap"
    internal const val WINDOW = "window_frame_metrics_total_duration"

    // Choreographer gaps consume the nearest integer number of vsync slots,
    // tolerant of nanosecond timestamp jitter. Every slot after the delivered
    // callback is late. FrameMetrics instead counts one late frame when total
    // duration exceeds one refresh interval. Never mix sources.
    fun choreographer(timestampsNs: List<Long>, refreshHz: Double): FrameCounts {
        require(refreshHz > 0 && refreshHz.isFinite())
        require(timestampsNs.zipWithNext().all { (a, b) -> b > a })
        val periodNs = 1_000_000_000.0 / refreshHz
        val late = timestampsNs.zipWithNext().sumOf { (a, b) ->
            (kotlin.math.round((b - a) / periodNs).toInt() - 1).coerceAtLeast(0)
        }
        return FrameCounts(timestampsNs.size + late, late, VSYNC)
    }

    fun frameMetrics(totalDurationsNs: List<Long>, refreshHz: Double): FrameCounts {
        require(refreshHz > 0 && refreshHz.isFinite())
        require(totalDurationsNs.all { it >= 0 })
        val periodNs = 1_000_000_000.0 / refreshHz
        return FrameCounts(totalDurationsNs.size, totalDurationsNs.count { it > periodNs }, WINDOW)
    }
}

data class ExitCounts(val crashCount: Int?, val anrCount: Int?, val unavailable: String? = null)
object ExitReasonMapper {
    fun map(reasons: Iterable<Int>, crashReason: Int, anrReason: Int, apiLevel: Int, targetIsOwnPackage: Boolean): ExitCounts {
        if (apiLevel < 30) return ExitCounts(null, null, "getHistoricalProcessExitReasons_requires_api_30")
        if (!targetIsOwnPackage) return ExitCounts(null, null, "exit_reasons_only_available_for_own_package")
        val values = reasons.toList()
        return ExitCounts(values.count { it == crashReason }, values.count { it == anrReason })
    }
}

data class ProbeRequest(
    val kind: String,
    val appId: String,
    val packageName: String? = null,
    val pairId: String? = null,
    val side: String? = null,
    val actor: String = "unknown",
    val endpointUrl: String? = null,
    val evidenceLevel: EvidenceLevel = EvidenceLevel.UNKNOWN,
    val launchType: String = "cold_all",
    val timeoutMs: Long = 30_000,
    val durationSeconds: Int = 60,
    val orderIndex: Int? = null,
    val scrollSeconds: Double? = null,
    val frameSource: String = "choreographer",
    val windowMinutes: Int = 30,
    val runMinutes: Double? = null,
    /** Comma-separated or harness-supplied URLs for a signal round. */
    val signalEndpointUrls: List<String> = emptyList(),
)

fun interface ProbeCollector { fun collect(request: ProbeRequest): Map<String, Any?> }

object ProbeSerialization {
    fun json(value: Any?): String = when (value) {
        null -> "null"
        is String -> quote(value)
        is Boolean, is Number -> value.toString()
        is Map<*, *> -> value.entries.joinToString(prefix = "{", postfix = "}") { quote(it.key.toString()) + ":" + json(it.value) }
        is Iterable<*> -> value.joinToString(prefix = "[", postfix = "]") { json(it) }
        else -> quote(value.toString())
    }

    fun csvCell(value: Any?): String {
        val text = value?.toString() ?: ""
        return if (text.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"${text.replace("\"", "\"\"")}\"" else text
    }

    private fun quote(value: String): String = buildString {
        append('"')
        value.forEach { c -> when (c) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\b' -> append("\\b")
            '\u000c' -> append("\\f")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (c.code < 0x20) append("\\u%04x".format(c.code)) else append(c)
        } }
        append('"')
    }

    private val perfFields = listOf(
        "pair_id", "app_id", "side", "actor", "launch_type", "status", "duration_ms", "first_frame_ms",
        "frames_total", "frames_late", "scroll_seconds", "run_minutes", "crash_count", "anr_count",
        "order_index", "temp_c", "refresh_hz", "timestamp_iso", "failure_reason", "dispatch_ms",
        "duration_semantics", "measurement_complete", "interactive_ms", "frame_scope", "frame_source", "frame_source_note",
        "expected_scroll_seconds",
    )
    private val networkFields = listOf(
        "probe_id", "pair_id", "app_id", "side", "actor", "endpoint_id", "dns_query_name",
        "dns_answers", "dns_ms", "dns_error", "tcp_connect_ms", "tcp_error",
        "tls_handshake_ms", "tls_error", "https_ttfb_ms", "https_total_ms", "total_ms",
        "http_status", "error", "server_observed_ip", "server_observed_ip_reason",
        "network_type", "transports", "dns_servers", "private_dns_mode", "private_dns_hostname",
        "proxy", "network_id", "validated", "metered", "roaming", "vpn_active", "tls_version",
        "tls_cipher", "tls_probe_cipher", "cert_sha256", "sni", "sni_note", "tls_source",
        "server_time_iso", "api_unavailable",
    )
    fun perfCsvHeader() = perfFields.joinToString(",")
    fun perfCsvRow(values: Map<String, Any?>): String = perfFields.joinToString(",") { csvCell(values[it]) }
    fun networkCsvHeader() = networkFields.joinToString(",")
    fun networkCsvRow(values: Map<String, Any?>): String = networkFields.joinToString(",") { csvCell(values[it]) }
}

fun sampleEnvelope(sample: Map<String, Any?>, evidenceLevel: EvidenceLevel): Map<String, Any?> = mapOf(
    "sample" to sample,
    "sample_json" to ProbeSerialization.json(sample),
    "evidence_level" to evidenceLevel.name,
    "claim" to "NOT_CLAIMED",
)

fun nowIso(): String = Instant.now().toString()
