package dev.agentphone.catalog

/**
 * Generic pre-launch split / ABI / native-library / linker-namespace gate
 * (P0 slice 5). Chrome (base + config splits + a shared-library APK) is only
 * an acceptance sample: every check below is keyed on package structure
 * (split names/paths, ABIs, library dirs, namespace paths), never on a
 * package name, so any split/shared-library app gets the same verdict.
 *
 * The gate runs before a guest process is started (catalog install/import
 * today) and fails with an explicit [SplitAbiFailure.code] instead of
 * letting the guest die later inside the dynamic linker with an opaque
 * UnsatisfiedLinkError / native crash. It never fabricates a path, ABI or
 * namespace entry to make a broken set pass.
 */
data class LinkerNamespaceFacts(
    /** Namespace name as configured for the guest, null when unknown. */
    val name: String? = null,
    /** Directories the namespace searches for native libraries. */
    val searchPaths: List<String> = emptyList(),
    /** Directories the namespace permits loading from (superset of search). */
    val permittedPaths: List<String> = emptyList(),
    /** Bitness of the namespace ("64"/"32"), null when unknown. */
    val bitness: String? = null,
)

data class SplitAbiLaunchFacts(
    val baseApkPath: String?,
    val splitApkPaths: List<String> = emptyList(),
    /** Split names aligned with [splitApkPaths]; empty when names are unknown. */
    val splitNames: List<String> = emptyList(),
    /** Split names the package declares as required, when known. */
    val requiredSplitNames: Set<String> = emptySet(),
    /** ABIs with native libraries, union over base + splits (empty = no native code seen). */
    val nativeAbis: Set<String> = emptySet(),
    /** Device ABIs in preference order. */
    val deviceAbis: List<String> = emptyList(),
    /** ApplicationInfo.primaryCpuAbi of the recorded package, when known. */
    val primaryCpuAbi: String? = null,
    /** ApplicationInfo.nativeLibraryDir of the recorded package, when known. */
    val nativeLibraryDir: String? = null,
    /** uses-library shared library APK paths (e.g. a trichrome-style library split). */
    val sharedLibraryPaths: List<String> = emptyList(),
    val linkerNamespace: LinkerNamespaceFacts? = null,
    /** Generation recorded when this split set was installed/imported. */
    val recordedGeneration: Long? = null,
    /** Generation of the split set now presented for launch. */
    val currentGeneration: Long? = null,
    /** Split paths recorded at install time; null when there is no record. */
    val recordedSplitApkPaths: List<String>? = null,
    val recordedVersionCode: Long? = null,
    val currentVersionCode: Long? = null,
    /** Injected so the pure gate is unit-testable without a filesystem. */
    val pathExists: (String) -> Boolean = { java.io.File(it).isFile },
    val dirExists: (String) -> Boolean = { java.io.File(it).isDirectory },
)

data class SplitAbiFailure(val code: String, val message: String, val details: Map<String, String> = emptyMap())

sealed interface SplitAbiVerdict {
    /** [chosenAbi] is null for a package with no native libraries. */
    data class Valid(val chosenAbi: String?, val warnings: List<String> = emptyList()) : SplitAbiVerdict
    data class Rejected(val failure: SplitAbiFailure) : SplitAbiVerdict
}

object SplitAbiLaunchValidator {
    private val abi64 = setOf("arm64-v8a", "x86_64")
    private val abi32 = setOf("armeabi-v7a", "armeabi", "x86")

    /** Android lib-dir segment per ABI (…/lib/arm64, …/lib/arm, …). */
    private val libDirSegment = mapOf(
        "arm64-v8a" to "arm64", "armeabi-v7a" to "arm", "armeabi" to "arm",
        "x86_64" to "x86_64", "x86" to "x86",
    )

    fun validate(facts: SplitAbiLaunchFacts): SplitAbiVerdict {
        generationFailure(facts)?.let { return SplitAbiVerdict.Rejected(it) }
        splitFailure(facts)?.let { return SplitAbiVerdict.Rejected(it) }

        val warnings = mutableListOf<String>()
        val chosenAbi = when (val abi = chooseAbi(facts, warnings)) {
            is AbiChoice.Failed -> return SplitAbiVerdict.Rejected(abi.failure)
            is AbiChoice.Chosen -> abi.abi
        }
        if (chosenAbi != null) {
            nativeLibraryFailure(facts, chosenAbi)?.let { return SplitAbiVerdict.Rejected(it) }
            linkerFailure(facts, chosenAbi)?.let { return SplitAbiVerdict.Rejected(it) }
        }
        facts.sharedLibraryPaths.firstOrNull { !facts.pathExists(it) }?.let {
            return rejected("SHARED_LIBRARY_MISSING", "共享库 APK 不存在，启动前拒绝：$it", "path" to it)
        }
        return SplitAbiVerdict.Valid(chosenAbi, warnings)
    }

    private fun generationFailure(f: SplitAbiLaunchFacts): SplitAbiFailure? {
        val recorded = f.recordedGeneration
        val current = f.currentGeneration
        if (recorded != null && current != null && current < recorded) {
            return failure(
                "SPLIT_GENERATION_STALE",
                "split 代次倒退（记录 gen=$recorded，当前 gen=$current），需重新装入后再启动",
                "recorded_generation" to recorded.toString(), "current_generation" to current.toString(),
            )
        }
        // Same version but a different split set than recorded, with no
        // generation bump to explain it: the recorded facts no longer
        // describe the files that would be launched.
        val recordedSplits = f.recordedSplitApkPaths
        if (recordedSplits != null && recordedSplits != f.splitApkPaths &&
            f.recordedVersionCode != null && f.recordedVersionCode == f.currentVersionCode &&
            (recorded == null || current == null || current == recorded)
        ) {
            return failure(
                "SPLIT_GENERATION_STALE",
                "同版本 split 集合已变化但代次未递增（记录 ${recordedSplits.size} 个，当前 ${f.splitApkPaths.size} 个），需重新装入后再启动",
                "recorded_splits" to recordedSplits.joinToString(),
                "current_splits" to f.splitApkPaths.joinToString(),
            )
        }
        return null
    }

    private fun splitFailure(f: SplitAbiLaunchFacts): SplitAbiFailure? {
        if (f.baseApkPath.isNullOrBlank()) {
            return failure("BASE_APK_MISSING", "缺少 base APK 路径，启动前拒绝")
        }
        if (!f.pathExists(f.baseApkPath)) {
            return failure("BASE_APK_MISSING", "base APK 不存在，启动前拒绝：${f.baseApkPath}", "path" to f.baseApkPath)
        }
        if (f.splitNames.isNotEmpty() && f.splitNames.size != f.splitApkPaths.size) {
            return failure(
                "SPLIT_NAME_PATH_MISMATCH",
                "split 名称数（${f.splitNames.size}）与 split 路径数（${f.splitApkPaths.size}）不一致，启动前拒绝",
            )
        }
        val duplicate = f.splitNames.groupingBy { it }.eachCount().entries.firstOrNull { it.value > 1 }?.key
            ?: f.splitApkPaths.groupingBy { it }.eachCount().entries.firstOrNull { it.value > 1 }?.key
        if (duplicate != null) {
            return failure("DUPLICATE_SPLIT", "split 重复，启动前拒绝：$duplicate", "split" to duplicate)
        }
        val missingRequired = f.requiredSplitNames - f.splitNames.toSet()
        if (missingRequired.isNotEmpty()) {
            return failure(
                "MISSING_REQUIRED_SPLIT",
                "缺少必需 split，启动前拒绝：${missingRequired.sorted().joinToString()}",
                "missing_splits" to missingRequired.sorted().joinToString(),
            )
        }
        f.splitApkPaths.firstOrNull { !f.pathExists(it) }?.let {
            return failure("SPLIT_APK_MISSING", "split APK 不存在，启动前拒绝：$it", "path" to it)
        }
        return null
    }

    private sealed interface AbiChoice {
        data class Chosen(val abi: String?) : AbiChoice
        data class Failed(val failure: SplitAbiFailure) : AbiChoice
    }

    private fun chooseAbi(f: SplitAbiLaunchFacts, warnings: MutableList<String>): AbiChoice {
        // ABI splits declare their ABI in the split name even when the .so
        // listing was not probed; merge both generic signals.
        val splitAbis = abisFromSplitNames(f.splitNames + f.splitApkPaths.map { it.substringAfterLast('/') })
        val nativeAbis = f.nativeAbis + splitAbis
        if (nativeAbis.isEmpty()) {
            if (f.primaryCpuAbi != null) {
                warnings += "primaryCpuAbi=${f.primaryCpuAbi} 但未探到原生库 ABI，按无原生库处理"
            }
            return AbiChoice.Chosen(null)
        }
        if (nativeAbis.all { it in abi32 }) {
            return AbiChoice.Failed(failure(
                "ONLY_32BIT", "包只有 32 位原生库（${nativeAbis.sorted().joinToString()}），64 位 guest 无法启动",
                "native_abis" to nativeAbis.sorted().joinToString(),
            ))
        }
        val device = f.deviceAbis.ifEmpty { listOf("arm64-v8a", "x86_64") }
        val chosen = device.firstOrNull { it in abi64 && it in nativeAbis }
            ?: return AbiChoice.Failed(failure(
                "ABI_MISMATCH",
                "包原生 ABI（${nativeAbis.sorted().joinToString()}）与设备（${device.joinToString()}）无共同 64 位 ABI，启动前拒绝",
                "native_abis" to nativeAbis.sorted().joinToString(),
                "device_abis" to device.joinToString(),
            ))
        // A config split exists for some ABI but not for the chosen one:
        // the .so set for the chosen ABI would be incomplete at load time.
        if (splitAbis.isNotEmpty() && chosen !in splitAbis && f.nativeAbis.isEmpty()) {
            return AbiChoice.Failed(failure(
                "ABI_SPLIT_MISSING",
                "有 ABI split（${splitAbis.sorted().joinToString()}）但缺所选 ABI $chosen 的 split，启动前拒绝",
                "split_abis" to splitAbis.sorted().joinToString(), "chosen_abi" to chosen,
            ))
        }
        if (f.primaryCpuAbi != null && f.primaryCpuAbi != chosen) {
            return AbiChoice.Failed(failure(
                "PRIMARY_ABI_MISMATCH",
                "primaryCpuAbi=${f.primaryCpuAbi} 与所选 ABI $chosen 不一致，linker 会按错误 ABI 加载，启动前拒绝",
                "primary_cpu_abi" to f.primaryCpuAbi, "chosen_abi" to chosen,
            ))
        }
        return AbiChoice.Chosen(chosen)
    }

    private fun nativeLibraryFailure(f: SplitAbiLaunchFacts, chosenAbi: String): SplitAbiFailure? {
        val dir = f.nativeLibraryDir
        // Host-referenced packages may legitimately report no extracted lib
        // dir (libs loaded from the APK); only reject a dir that is claimed
        // but wrong, never invent one.
        if (dir.isNullOrBlank()) return null
        if (!f.dirExists(dir)) {
            return failure(
                "NATIVE_LIBRARY_DIR_MISSING",
                "nativeLibraryDir 不存在，启动前拒绝：$dir",
                "native_library_dir" to dir, "chosen_abi" to chosenAbi,
            )
        }
        val segment = dir.trimEnd('/').substringAfterLast('/')
        val expected = libDirSegment[chosenAbi]
        if (expected != null && segment in libDirSegment.values && segment != expected) {
            return failure(
                "NATIVE_LIBRARY_DIR_ABI_MISMATCH",
                "nativeLibraryDir 的 ABI 段为 $segment，与所选 ABI $chosenAbi（应为 $expected）不一致，启动前拒绝：$dir",
                "native_library_dir" to dir, "chosen_abi" to chosenAbi,
            )
        }
        return null
    }

    private fun linkerFailure(f: SplitAbiLaunchFacts, chosenAbi: String): SplitAbiFailure? {
        val ns = f.linkerNamespace ?: return null
        val expectedBitness = if (chosenAbi in abi64) "64" else "32"
        if (ns.bitness != null && ns.bitness != expectedBitness) {
            return failure(
                "LINKER_NAMESPACE_BITNESS_MISMATCH",
                "linker namespace 位宽 ${ns.bitness} 与所选 ABI $chosenAbi（$expectedBitness 位）不一致，启动前拒绝",
                "namespace" to (ns.name ?: ""), "chosen_abi" to chosenAbi,
            )
        }
        val dir = f.nativeLibraryDir?.takeIf { it.isNotBlank() } ?: return null
        val reachable = (ns.searchPaths + ns.permittedPaths).any { root ->
            val r = root.trimEnd('/')
            dir == r || dir.startsWith("$r/")
        }
        if ((ns.searchPaths.isNotEmpty() || ns.permittedPaths.isNotEmpty()) && !reachable) {
            return failure(
                "LINKER_NAMESPACE_PATH_NOT_PERMITTED",
                "nativeLibraryDir 不在 linker namespace 搜索/许可路径内，dlopen 必失败，启动前拒绝：$dir",
                "native_library_dir" to dir, "namespace" to (ns.name ?: ""),
                "search_paths" to ns.searchPaths.joinToString(),
                "permitted_paths" to ns.permittedPaths.joinToString(),
            )
        }
        return null
    }

    private fun failure(code: String, message: String, vararg details: Pair<String, String>) =
        SplitAbiFailure(code, message, mapOf(*details))

    private fun rejected(code: String, message: String, vararg details: Pair<String, String>) =
        SplitAbiVerdict.Rejected(failure(code, message, *details))
}
