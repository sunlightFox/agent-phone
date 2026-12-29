package dev.agentphone.probe

import dev.agentphone.bridge.SideEffect
import dev.agentphone.bridge.ToolCall
import dev.agentphone.bridge.ToolDispatcher
import dev.agentphone.bridge.ToolRegistry
import java.io.ByteArrayInputStream
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ProbeCoreTest {
    @Test fun launchTimerKeepsRealSignalsAndMapsMissingInteraction() {
        var time = 100L
        val timer = LaunchTimer(MonotonicClock { time }, LaunchPort { time += 12 })
        assertEquals(12L, timer.start("reader"))
        time = 180
        timer.firstFrame()
        val result = timer.finish()
        assertEquals(12L, result.dispatchMs)
        assertEquals(80L, result.firstFrameMs)
        assertEquals(100L, result.startedAtMs)
        assertEquals(112L, result.dispatchTimestampMs)
        assertEquals(180L, result.firstFrameTimestampMs)
        assertNull(result.interactiveMs)
        assertEquals(LaunchStatus.NOT_INTERACTIVE, result.status)
        // T1 is 250 - 100 = 150 ms, independent of the 12 ms dispatch.
        timer.interactive(250)
        val complete = timer.finish()
        assertEquals(150L, complete.interactiveMs)
        assertEquals("ok", complete.csvStatus)
    }

    @Test fun timeoutAndNativeDispatchOnlyRemainDistinct() {
        var time = 5L
        val timeout = LaunchTimer(MonotonicClock { time }, LaunchPort { time += 1 })
        timeout.start("reader")
        assertEquals(LaunchStatus.TIMEOUT, timeout.finish(timedOut = true).status)
        val native = LaunchTimer(MonotonicClock { time }, LaunchPort { time += 4 })
        native.start("reader")
        val row = dispatchOnlyFields(native.finish())
        assertEquals("not_interactive", row["status"])
        assertEquals(false, row["measurement_complete"])
        assertEquals("first_frame_and_interactive_signals_unavailable", row["failure_reason"])
        assertEquals("dispatch_only_no_first_frame_interactive_signal", row["duration_semantics"])
        assertEquals(4L, row["dispatch_ms"])
        for (key in listOf("duration_ms", "first_frame_ms", "interactive_ms")) {
            assertTrue(row.containsKey(key))
            assertNull(row[key])
        }
        val csv = ProbeSerialization.perfCsvHeader().split(',').zip(ProbeSerialization.perfCsvRow(row).split(',')).toMap()
        assertEquals("", csv["duration_ms"])
        assertEquals("4", csv["dispatch_ms"])
        assertEquals("not_interactive", csv["status"])
        assertEquals("fail", dispatchOnlyFields(null, "launch_intent_unavailable")["status"])

        val complete = LaunchSample(100L, 104L, 120L, 150L, LaunchStatus.OK)
        assertEquals(true, interactiveLaunchFields(complete)["measurement_complete"])
        assertEquals(50L, interactiveLaunchFields(complete)["duration_ms"])
    }

    @Test fun frameCountsHaveHandCheckableSeparateSources() {
        val choreographer = FrameCounter.choreographer(listOf(0L, 16_666_667L, 50_000_001L, 66_666_668L), 60.0)
        // Four delivered callbacks plus one missing slot across the 2-vsync gap.
        assertEquals(FrameCounts(5, 1, "choreographer_vsync_gap"), choreographer)
        // 1e9 / 60 = 16,666,666.67 ns. Only the last frame exceeds this.
        val metrics = FrameCounter.frameMetrics(listOf(10_000_000L, 16_666_666L, 16_666_667L), 60.0)
        assertEquals(FrameCounts(3, 1, "window_frame_metrics_total_duration"), metrics)
    }

    @Test fun framesUseMeasuredSecondsAndLabelScopeAndDrift() {
        // 20 ms at 60 Hz = 1.2 slots, rounded to one, so zero missed.
        val counts = FrameCounter.choreographer(listOf(0L, 20_000_000L), 60.0)
        val row = FrameCapture(counts, 59.99).fields("choreographer", 60.0)
        assertEquals("collector_process", row["frame_scope"])
        assertEquals(59.99, row["scroll_seconds"])
        assertEquals(0, row["frames_late"])
        assertTrue(row["frame_source_note"].toString().contains("round("))
        assertEquals("ok", row["status"])
        val window = FrameCounter.frameMetrics(listOf(12_000_000L), 60.0)
        // 3 / 60 is exactly 5%. 4 / 60 exceeds the tolerance.
        assertEquals("ok", FrameCapture(window, 63.0).fields("frame_metrics", 60.0)["status"])
        val mismatch = FrameCapture(window, 56.0).fields("frame_metrics", 60.0)
        assertEquals("target_window", mismatch["frame_scope"])
        assertEquals(56.0, mismatch["scroll_seconds"])
        assertEquals("fail", mismatch["status"])
        assertEquals("scroll_duration_mismatch", mismatch["failure_reason"])
    }

    @Test fun frameTimeoutAndIdleWindowRemainFailedSamples() {
        val timeout = FrameCapture(elapsedSeconds = 70.0, failure = "frame_capture_timeout")
            .fields("choreographer", 60.0)
        assertEquals("fail", timeout["status"])
        assertEquals("frame_capture_timeout", timeout["failure_reason"])
        assertNull(timeout["frames_total"])
        assertEquals(70.0, timeout["scroll_seconds"])
        val empty = FrameCapture(FrameCounter.frameMetrics(emptyList(), 60.0), 60.0)
            .fields("frame_metrics", 60.0)
        assertEquals("fail", empty["status"])
        assertEquals("no_frame_callbacks", empty["failure_reason"])
        assertEquals(0, empty["frames_total"])
    }

    @Test fun endpointBodyStopsAt64KiBEvenWithShortReads() {
        val stream = object : ByteArrayInputStream(ByteArray(65_537) { 65 }) {
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                super.read(buffer, offset, minOf(length, 127))
        }
        // 65,537 bytes - 64 * 1,024 = one unread byte.
        assertEquals(65_536, readEndpointBody(stream).length)
        assertEquals(1, stream.available())
        assertEquals("{}", readEndpointBody(ByteArrayInputStream("{}".toByteArray())))
    }

    @Test fun dnsFailureDoesNotOverwriteHttpsOutcomeOrSupplyTlsVersion() {
        val ok = collectEndpoint(
            emptyMap(),
            { throw UnknownHostException() },
            httpsGet = { fields ->
                fields["http_status"] = 200
                fields["tls_cipher"] = "synthetic"
            },
        )
        assertEquals("UnknownHostException", ok["dns_error"])
        assertEquals("", ok["error"])
        assertEquals(200, ok["http_status"])
        assertNull(ok["dns_answers"])
        assertNull(ok["tls_version"])
        val missing = ok["api_unavailable"] as List<*>
        assertTrue(missing.contains("dns_answers"))
        assertTrue(missing.contains("tls_version"))
        assertFalse(missing.contains("tls_cipher"))
        val failed = collectEndpoint(
            emptyMap(),
            { listOf("192.0.2.1") },
            httpsGet = { throw SocketTimeoutException() },
        )
        assertEquals("", failed["dns_error"])
        assertEquals("SocketTimeoutException", failed["error"])
    }

    @Test fun tlsProbeMergeRecordsVersionAndKeepsErrorsSeparate() {
        val success = mutableMapOf<String, Any?>(
            "tls_cipher" to "HTTPS_CIPHER", "dns_error" to "", "error" to "",
        )
        mergeTlsProbe(success, Result.success(TlsHandshakeResult("TLSv1.3", "PROBE_CIPHER")))
        assertEquals("TLSv1.3", success["tls_version"])
        assertEquals("PROBE_CIPHER", success["tls_probe_cipher"])
        assertEquals("", success["tls_error"])
        assertFalse((success["api_unavailable"] as List<*>).contains("tls_version"))
        assertEquals("", success["dns_error"])
        assertEquals("", success["error"])

        val tlsFailure = mutableMapOf<String, Any?>(
            "tls_cipher" to "HTTPS_CIPHER", "dns_error" to "UnknownHostException", "error" to "",
        )
        mergeTlsProbe(tlsFailure, Result.failure(java.net.SocketTimeoutException()))
        assertNull(tlsFailure["tls_version"])
        assertEquals("SocketTimeoutException", tlsFailure["tls_error"])
        assertEquals("UnknownHostException", tlsFailure["dns_error"])
        assertEquals("", tlsFailure["error"])
        assertTrue((tlsFailure["api_unavailable"] as List<*>).contains("tls_version"))
    }

    @Test fun registeredToolRequiresOperationIdAndKeepsEnvelopeUnclaimed() {
        val registry = ToolRegistry()
        var calls = 0
        ProbeTools.register(registry, ProbeCollector { request ->
            calls++
            sampleEnvelope(mapOf("app_id" to request.appId), request.evidenceLevel)
        })
        assertEquals(SideEffect.SESSION_CONTROL, registry.list().single().sideEffect)
        val dispatcher = ToolDispatcher(registry)
        val call = ToolCall("probe_collect", mapOf(
            "kind" to "cold_launch", "appId" to "reader", "pairId" to "p1",
            "side" to "native", "evidenceLevel" to "L3_XIAOMI14",
        ))
        val rejected = dispatcher.call(call)
        assertTrue(rejected.isError)
        assertEquals("INVALID_PARAMS", rejected.content["code"])
        assertTrue(rejected.content["message"].toString().contains("operationId"))
        assertEquals(0, calls)
        val authorized = call.copy(operationId = "probe-1")
        val accepted = dispatcher.call(authorized)
        assertFalse(accepted.isError)
        assertEquals(mapOf("app_id" to "reader"), accepted.content["sample"])
        assertEquals("L3_XIAOMI14", accepted.content["evidence_level"])
        assertEquals("NOT_CLAIMED", accepted.content["claim"])
        assertEquals(accepted, dispatcher.call(authorized))
        assertEquals(1, calls)
    }

    @Test fun exitReasonMappingNeverInventsUnavailableZeros() {
        assertEquals(ExitCounts(1, 1), ExitReasonMapper.map(listOf(4, 6, 1), 4, 6, 35, true))
        assertNull(ExitReasonMapper.map(emptyList(), 4, 6, 28, true).crashCount)
        assertNull(ExitReasonMapper.map(emptyList(), 4, 6, 35, false).anrCount)
    }

    @Test fun jsonAndCsvEscapeAllRequiredCharacters() {
        assertEquals("{\"value\":\"quote \\\" slash \\\\ newline\\n tab\\t control\\u0001\"}", ProbeSerialization.json(mapOf("value" to "quote \" slash \\ newline\n tab\t control\u0001")))
        assertEquals("\"comma, quote \"\" slash \\ line\nnext\"", ProbeSerialization.csvCell("comma, quote \" slash \\ line\nnext"))
    }

    @Test fun actorSerializationAndUnavailableGuestPortStayExplicit() {
        val row = mapOf("actor" to "manual")
        val csv = ProbeSerialization.perfCsvHeader().split(',').zip(ProbeSerialization.perfCsvRow(row).split(',')).toMap()
        assertEquals("manual", csv["actor"])
        assertEquals("{\"actor\":\"manual\"}", ProbeSerialization.json(row))
        assertEquals(null, UnavailableGuestProbePort.processIdentity()["pid"])
        assertEquals(null, UnavailableGuestProbePort.launchCallbacks()["first_frame_ms"])
        assertEquals(null, UnavailableGuestProbePort.frameSnapshot()["frames_total"])
        assertEquals(listOf("guest_kernel_not_wired"), UnavailableGuestProbePort.networkSnapshot()["api_unavailable"])
        assertEquals(null, UnavailableGuestProbePort.exitReason()["exit_reason"])
        val container = guestOwnershipFields("container", false)
        assertEquals("unverified", container["guest_ownership"])
        assertEquals(listOf("guest_kernel_not_wired"), container["api_unavailable"])
    }

    @Test fun toolRequestDefaultsEvidenceAndRejectsInvalidArguments() {
        var captured: ProbeRequest? = null
        val collector = ProbeCollector { request -> captured = request; mapOf("sample" to "ok") }
        val result = ProbeTools.collect(collector, mapOf("kind" to "cold_launch", "appId" to "reader", "pairId" to "p1", "side" to "native"))
        assertEquals("ok", result["sample"])
        assertEquals(EvidenceLevel.UNKNOWN, captured?.evidenceLevel)
        assertEquals("unknown", captured?.actor)
        try {
            ProbeTools.collect(collector, mapOf("kind" to "invented", "appId" to "reader", "pairId" to "p1", "side" to "native"))
            fail("invalid kind must be rejected")
        } catch (_: IllegalArgumentException) { }
        try {
            ProbeTools.collect(collector, mapOf("kind" to "cold_launch", "appId" to "reader", "pairId" to "p1", "side" to "native", "extra" to true))
            fail("unknown parameters must be rejected")
        } catch (_: IllegalArgumentException) { }
        try {
            ProbeTools.collect(collector, mapOf("kind" to "network", "appId" to "reader", "pairId" to "p1", "side" to "native", "endpointUrl" to "http://probe.example"))
            fail("non-HTTPS endpoint must be rejected")
        } catch (_: IllegalArgumentException) { }
    }
}
