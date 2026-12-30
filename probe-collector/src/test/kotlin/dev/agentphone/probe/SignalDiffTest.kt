package dev.agentphone.probe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SignalDiffTest {
    private fun snapshot(
        side: String,
        fields: Map<String, Any?>,
        unavailable: Set<String> = emptySet(),
        pairId: String = "pair-1",
        generation: Long = 3,
        sourceGeneration: Long? = 7,
    ) = SignalSnapshot(side, SignalGeneration(pairId, generation, sourceGeneration), fields, unavailable)

    @Test fun classifiesAllFiveClassesAndAlignedRate() {
        val native = snapshot("native", mapOf(
            "build_model" to "23127PN0CC",
            "guest_data_dir_shape" to mapOf("data_dir" to "/data/data/app", "files_dir" to "/data/data/app/files"),
            "installed_package_count" to 320,
            "validated" to true,
            "oaid_hash" to "abc",
        ))
        val guest = snapshot("container", mapOf(
            "build_model" to "23127PN0CC",
            "guest_data_dir_shape" to mapOf("data_dir" to "/data/data/host/data-spaces/app", "files_dir" to "/data/data/host/data-spaces/app/files"),
            "installed_package_count" to 12,
            "validated" to false,
            "oaid_hash" to null,
        ), unavailable = setOf("oaid_hash"))
        val report = SignalDiff.diff(native, guest)
        val byField = report.entries.associate { it.field to it.classification }
        assertEquals(SignalDiffClass.EXACT, byField["build_model"])
        assertEquals(SignalDiffClass.MAPPED, byField["guest_data_dir_shape"])
        assertEquals(SignalDiffClass.EXPECTED_RESIDUAL, byField["installed_package_count"])
        assertEquals(SignalDiffClass.UNEXPECTED, byField["validated"])
        assertEquals(SignalDiffClass.UNAVAILABLE, byField["oaid_hash"])
        // aligned = exact+mapped = 2; comparable = exact+mapped+unexpected = 3.
        // Residual and unavailable never inflate or deflate the rate.
        assertEquals(3, report.comparable)
        assertEquals(2.0 / 3.0, report.alignedRate!!, 1e-9)
        assertEquals(listOf("validated"), report.unexpectedFields)
        val map = report.toMap()
        assertEquals(1, map["schema_version"])
        assertEquals("pair-1", map["pair_id"])
        assertEquals(3L, map["generation"])
        assertEquals(true, map["generation_aligned"])
        assertEquals(7L, map["native_source_generation"])
        @Suppress("UNCHECKED_CAST")
        assertEquals(1, (map["counts"] as Map<String, Int>)["unexpected"])
    }

    @Test fun generationMismatchInvalidatesEvidenceInsteadOfDiffing() {
        val native = snapshot("native", mapOf("validated" to true), generation = 3)
        val guest = snapshot("container", mapOf("validated" to true), generation = 4)
        val report = SignalDiff.diff(native, guest)
        assertTrue(report.contractFailure!!.startsWith("generation_mismatch"))
        assertTrue(report.entries.isEmpty())
        assertNull(report.alignedRate)
        assertEquals(false, report.toMap()["generation_aligned"])
    }

    @Test fun pairAndSourceGenerationMismatchAreContractFailures() {
        val native = snapshot("native", emptyMap())
        assertTrue(SignalDiff.diff(native, snapshot("container", emptyMap(), pairId = "other"))
            .contractFailure!!.startsWith("pair_id_mismatch"))
        assertTrue(SignalDiff.diff(native, snapshot("container", emptyMap(), sourceGeneration = 8))
            .contractFailure!!.startsWith("source_generation_mismatch"))
        // Unknown source generation on one side is not a mismatch.
        assertNull(SignalDiff.diff(native, snapshot("container", emptyMap(), sourceGeneration = null))
            .contractFailure)
    }

    @Test fun alignedRateIsNullWhenNothingComparable() {
        val native = snapshot("native", mapOf("oaid_hash" to null), unavailable = setOf("oaid_hash"))
        val guest = snapshot("container", mapOf("oaid_hash" to null), unavailable = setOf("oaid_hash"))
        val report = SignalDiff.diff(native, guest)
        assertEquals(0, report.comparable)
        assertNull(report.alignedRate)
    }

    @Test fun absentFieldIsUnavailableAndNumericWideningIsExact() {
        val native = snapshot("native", mapOf("sdk_int" to 35, "dns_servers" to listOf("1.1.1.1")))
        val guest = snapshot("container", mapOf("sdk_int" to 35L))
        val byField = SignalDiff.diff(native, guest).entries.associate { it.field to it.classification }
        assertEquals(SignalDiffClass.EXACT, byField["sdk_int"])
        assertEquals(SignalDiffClass.UNAVAILABLE, byField["dns_servers"])
    }

    @Test fun collectorMapAdapterDropsMetaAndCarriesUnavailable() {
        val map = mapOf<String, Any?>(
            "probe_id" to "p1", "pair_id" to "pair-9", "side" to "container",
            "timestamp_iso" to "2026-12-31T00:00:00Z", "validated" to true,
            "api_unavailable" to listOf("gaid_hash"),
        )
        val snap = SignalSnapshot.fromCollectorMap(map, generation = 5, sourceGeneration = 2)
        assertEquals(setOf("validated"), snap.fields.keys)
        assertEquals(setOf("gaid_hash"), snap.unavailable)
        assertEquals(5L, snap.generation.generation)
        assertEquals(2L, snap.generation.sourceGeneration)
    }
}
