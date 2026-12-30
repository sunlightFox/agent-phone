package dev.agentphone.probe

/**
 * Evidence contract for one native-vs-guest signal pair (P0 slice 1).
 *
 * Pure classification over two [SignalCollector] snapshots: no Android APIs,
 * no package-name branching, no value is copied from one side to the other.
 * A field is exactly one of:
 *  - [SignalDiffClass.EXACT] both sides observed the same value;
 *  - [SignalDiffClass.MAPPED] values differ only by a declared, deterministic
 *    mapping (e.g. a data-dir prefix rewritten into the guest data space);
 *  - [SignalDiffClass.EXPECTED_RESIDUAL] a declared structural difference of
 *    running as a guest (package visibility, installer, container trace);
 *    counted and explained, never silently dropped;
 *  - [SignalDiffClass.UNEXPECTED] should have aligned but did not;
 *  - [SignalDiffClass.UNAVAILABLE] at least one side could not observe it
 *    (listed in `api_unavailable`, or absent); never counted as aligned.
 *
 * `aligned_rate = (exact + mapped) / (exact + mapped + unexpected)`, i.e.
 * over comparable fields that are expected to align. It is null when that
 * denominator is zero or the generation contract below is violated, so an
 * empty or stale pair can never report a fake 1.0.
 */
enum class SignalDiffClass(val wire: String) {
    EXACT("exact"),
    MAPPED("mapped"),
    EXPECTED_RESIDUAL("expected_residual"),
    UNEXPECTED("unexpected"),
    UNAVAILABLE("unavailable"),
}

/**
 * Generation contract fields carried by every snapshot and report.
 * [generation] identifies one paired capture round; both sides must carry
 * the same [pairId] and [generation], otherwise the pair is stale/mixed
 * evidence and must not be diffed as if it were one observation.
 * [sourceGeneration] is the package/install generation the side observed
 * (null when the collector cannot know it), [schemaVersion] versions this
 * contract itself.
 */
data class SignalGeneration(
    val pairId: String,
    val generation: Long,
    val sourceGeneration: Long? = null,
    val schemaVersion: Int = SignalDiff.SCHEMA_VERSION,
) {
    init {
        require(pairId.isNotBlank()) { "pairId is required" }
        require(generation > 0) { "generation must be positive" }
        require(schemaVersion > 0) { "schemaVersion must be positive" }
    }

    fun fields(prefix: String): Map<String, Any?> = mapOf(
        "${prefix}_pair_id" to pairId,
        "${prefix}_generation" to generation,
        "${prefix}_source_generation" to sourceGeneration,
        "${prefix}_schema_version" to schemaVersion,
    )
}

data class SignalSnapshot(
    val side: String,
    val generation: SignalGeneration,
    val fields: Map<String, Any?>,
    val unavailable: Set<String> = emptySet(),
) {
    init {
        require(side == "native" || side == "container") { "side must be native or container" }
    }

    companion object {
        /** Adapt one [SignalCollector.collect] map; meta keys stay out of the diff. */
        fun fromCollectorMap(
            map: Map<String, Any?>,
            generation: Long,
            sourceGeneration: Long? = null,
        ): SignalSnapshot {
            val pairId = map["pair_id"] as? String
                ?: throw IllegalArgumentException("collector map has no pair_id")
            val side = map["side"] as? String
                ?: throw IllegalArgumentException("collector map has no side")
            @Suppress("UNCHECKED_CAST")
            val unavailable = (map["api_unavailable"] as? List<*>)?.mapNotNull { it as? String }?.toSet()
                ?: emptySet()
            return SignalSnapshot(
                side = side,
                generation = SignalGeneration(pairId, generation, sourceGeneration),
                fields = map.filterKeys { it !in SignalDiff.META_FIELDS },
                unavailable = unavailable,
            )
        }
    }
}

/**
 * Declared classification policy. [mapped] holds an equivalence predicate per
 * field (native value, guest value) -> aligned-under-mapping; [expectedResidual]
 * maps a field to the structural reason it may differ. Anything not declared
 * here must match exactly. Policy is keyed by signal field name only, never
 * by package name.
 */
data class SignalDiffPolicy(
    val mapped: Map<String, (native: Any?, guest: Any?) -> Boolean> = emptyMap(),
    val expectedResidual: Map<String, String> = emptyMap(),
)

data class SignalDiffEntry(
    val field: String,
    val classification: SignalDiffClass,
    val nativeValue: Any?,
    val guestValue: Any?,
    val reason: String? = null,
) {
    fun toMap(): Map<String, Any?> = mapOf(
        "field" to field,
        "class" to classification.wire,
        "native" to nativeValue,
        "guest" to guestValue,
        "reason" to reason,
    )
}

data class SignalDiffReport(
    val native: SignalSnapshot,
    val guest: SignalSnapshot,
    val entries: List<SignalDiffEntry>,
    /** Non-null when the generation contract is violated; entries are then empty. */
    val contractFailure: String? = null,
) {
    val counts: Map<SignalDiffClass, Int> =
        SignalDiffClass.entries.associateWith { cls -> entries.count { it.classification == cls } }

    /** Comparable fields expected to align: exact + mapped + unexpected. */
    val comparable: Int = counts.getValue(SignalDiffClass.EXACT) +
        counts.getValue(SignalDiffClass.MAPPED) + counts.getValue(SignalDiffClass.UNEXPECTED)

    val alignedRate: Double? = when {
        contractFailure != null || comparable == 0 -> null
        else -> (counts.getValue(SignalDiffClass.EXACT) + counts.getValue(SignalDiffClass.MAPPED))
            .toDouble() / comparable
    }

    val unexpectedFields: List<String> =
        entries.filter { it.classification == SignalDiffClass.UNEXPECTED }.map { it.field }

    fun toMap(): Map<String, Any?> = linkedMapOf<String, Any?>(
        "schema_version" to SignalDiff.SCHEMA_VERSION,
        "pair_id" to native.generation.pairId,
        "generation" to native.generation.generation,
        "generation_aligned" to (contractFailure == null),
        "contract_failure" to contractFailure,
        "aligned_rate" to alignedRate,
        "aligned_rate_denominator" to comparable,
        "counts" to counts.mapKeys { it.key.wire },
        "unexpected_fields" to unexpectedFields,
        "entries" to entries.map { it.toMap() },
    ) + native.generation.fields("native") + guest.generation.fields("guest")
}

object SignalDiff {
    const val SCHEMA_VERSION = 1

    /** Collector bookkeeping keys; not signals, never diffed. */
    val META_FIELDS = setOf("probe_id", "pair_id", "side", "timestamp_iso", "api_unavailable")

    /**
     * Default policy for [SignalCollector] field names. Structural guest
     * differences are expected residuals with a stated reason; identity and
     * network fields are deliberately absent so they must match exactly.
     */
    val DEFAULT_POLICY = SignalDiffPolicy(
        mapped = mapOf(
            // Same logical directory, guest data-space prefix differs.
            "guest_data_dir_shape" to { native, guest ->
                dirShapeKeys(native) == dirShapeKeys(guest)
            },
        ),
        expectedResidual = mapOf(
            "installed_package_count" to "guest package visibility is a subset of the host",
            "system_package_count" to "guest package visibility is a subset of the host",
            "host_package_visible" to "host package is not a guest-visible package",
            "installer_package" to "guest install source differs from host install source",
            "guest_process_name" to "guest runs in a stub process",
            "container_trace" to "guest paths live in the container data space",
            "own_package_info" to "guest package record is the virtualized record",
        ),
    )

    private fun dirShapeKeys(value: Any?): Set<String>? =
        (value as? Map<*, *>)?.keys?.map { it.toString() }?.toSet()

    fun diff(
        native: SignalSnapshot,
        guest: SignalSnapshot,
        policy: SignalDiffPolicy = DEFAULT_POLICY,
    ): SignalDiffReport {
        contractFailure(native, guest)?.let {
            return SignalDiffReport(native, guest, emptyList(), contractFailure = it)
        }
        val fields = (native.fields.keys + guest.fields.keys).toSortedSet()
        val entries = fields.map { field -> classify(field, native, guest, policy) }
        return SignalDiffReport(native, guest, entries)
    }

    private fun contractFailure(native: SignalSnapshot, guest: SignalSnapshot): String? = when {
        native.side != "native" || guest.side != "container" ->
            "side_mismatch: expected native/container, got ${native.side}/${guest.side}"
        native.generation.pairId != guest.generation.pairId ->
            "pair_id_mismatch: native=${native.generation.pairId} guest=${guest.generation.pairId}"
        native.generation.generation != guest.generation.generation ->
            "generation_mismatch: native=${native.generation.generation} guest=${guest.generation.generation}"
        native.generation.schemaVersion != guest.generation.schemaVersion ->
            "schema_version_mismatch: native=${native.generation.schemaVersion} guest=${guest.generation.schemaVersion}"
        native.generation.sourceGeneration != null && guest.generation.sourceGeneration != null &&
            native.generation.sourceGeneration != guest.generation.sourceGeneration ->
            "source_generation_mismatch: native=${native.generation.sourceGeneration} " +
                "guest=${guest.generation.sourceGeneration}"
        else -> null
    }

    private fun classify(
        field: String,
        native: SignalSnapshot,
        guest: SignalSnapshot,
        policy: SignalDiffPolicy,
    ): SignalDiffEntry {
        val nativeValue = native.fields[field]
        val guestValue = guest.fields[field]
        fun entry(cls: SignalDiffClass, reason: String? = null) =
            SignalDiffEntry(field, cls, nativeValue, guestValue, reason)
        if (field in native.unavailable || field in guest.unavailable ||
            field !in native.fields || field !in guest.fields
        ) {
            return entry(
                SignalDiffClass.UNAVAILABLE,
                when {
                    field in native.unavailable && field in guest.unavailable -> "unavailable on both sides"
                    field in native.unavailable -> "unavailable on native side"
                    field in guest.unavailable -> "unavailable on guest side"
                    field !in native.fields -> "absent on native side"
                    else -> "absent on guest side"
                },
            )
        }
        if (valuesEqual(nativeValue, guestValue)) return entry(SignalDiffClass.EXACT)
        policy.mapped[field]?.let { equivalent ->
            if (runCatching { equivalent(nativeValue, guestValue) }.getOrDefault(false)) {
                return entry(SignalDiffClass.MAPPED, "aligned under declared mapping")
            }
        }
        policy.expectedResidual[field]?.let { reason ->
            return entry(SignalDiffClass.EXPECTED_RESIDUAL, reason)
        }
        return entry(SignalDiffClass.UNEXPECTED, "values differ with no declared mapping or residual")
    }

    /** Structural equality with numeric widening (Int vs Long from collectors). */
    internal fun valuesEqual(a: Any?, b: Any?): Boolean = when {
        a is Number && b is Number -> a.toDouble() == b.toDouble()
        a is Map<*, *> && b is Map<*, *> ->
            a.keys.map { it.toString() }.toSet() == b.keys.map { it.toString() }.toSet() &&
                a.entries.all { (k, v) -> valuesEqual(v, b[k]) }
        a is Iterable<*> && b is Iterable<*> -> {
            val la = a.toList(); val lb = b.toList()
            la.size == lb.size && la.zip(lb).all { (x, y) -> valuesEqual(x, y) }
        }
        else -> a == b
    }
}
