package dev.agentphone.app

import android.content.Context
import android.os.Process
import dev.agentphone.contracts.AppId
import dev.agentphone.engine.api.DataSpaceLayout
import dev.agentphone.probe.ProbeSerialization
import dev.agentphone.probe.SignalCollector
import java.io.File
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * One-click, read-only native/guest diagnostic for environment inconsistency.
 * It writes a JSONL pair, a structured diff, a Markdown summary, bounded
 * guest logcat, and a metadata-only private-directory inventory.
 */
internal class NetworkRiskDiagnostics(
    private val context: Context,
    private val recordProvider: (AppId) -> dev.agentphone.catalog.CatalogRecord?,
    private val guestSnapshot: (AppId, List<String>) -> Map<String, Any?>?,
) {
    fun collect(appIdText: String, endpointText: String?, pairIdText: String?): Map<String, Any?> {
        val appId = AppId(appIdText)
        val record = recordProvider(appId)
        // No built-in per-app origin list: reachability is only probed for
        // caller-supplied public origins; without them it stays unmeasured.
        val endpoints = endpointText.orEmpty().split(',')
            .map(String::trim).filter(String::isNotEmpty).distinct()
        val pairId = pairIdText?.trim()?.takeIf(String::isNotEmpty) ?: "risk-${UUID.randomUUID()}"
        val native = SignalCollector.collect(context, "native", pairId, endpoints, context.packageName)
        val guest = guestSnapshot(appId, endpoints) ?: unavailableGuest(pairId, record?.packageName)
        val report = diff(native, guest, endpoints)
        val root = File(context.filesDir, "diagnostics/network-risk/$pairId")
        require(root.mkdirs() || root.isDirectory) { "diagnostic output directory unavailable" }
        val jsonl = File(root, "signal-observations.jsonl")
        jsonl.writeText(
            ProbeSerialization.json(native) + "\n" + ProbeSerialization.json(guest) + "\n",
            Charsets.UTF_8,
        )
        val diffJson = File(root, "signal-diff.json")
        diffJson.writeText(ProbeSerialization.json(report) + "\n", Charsets.UTF_8)
        val markdown = File(root, "signal-diff.md")
        markdown.writeText(renderMarkdown(report, pairId, endpoints), Charsets.UTF_8)
        val guestPid = (guest["container_trace"] as? Map<*, *>)?.get("pid") as? Number
            ?: (guest["pid"] as? Number)
        val logcat = exportLogcat(root, guestPid?.toInt())
        val directories = exportPrivateDirectories(root, appId, record)
        return mapOf(
            "claim" to "NOT_CLAIMED", "pair_id" to pairId, "app_id" to appIdText,
            "verdict" to report["verdict"], "output_dir" to root.absolutePath,
            "signal_jsonl" to jsonl.absolutePath, "signal_diff_json" to diffJson.absolutePath,
            "signal_diff_markdown" to markdown.absolutePath, "guest_logcat" to logcat,
            "private_directories" to directories, "network_interpretation" to report["network_interpretation"],
        )
    }

    private fun unavailableGuest(pairId: String, packageName: String?): Map<String, Any?> = mapOf(
        "probe_id" to "$pairId-container-unavailable", "pair_id" to pairId, "side" to "container",
        "app_id" to (packageName ?: "unknown"), "timestamp_iso" to Instant.now().toString(),
        "api_unavailable" to listOf("guest_process_unavailable"),
    )

    private fun diff(native: Map<String, Any?>, guest: Map<String, Any?>, endpoints: List<String>): Map<String, Any?> {
        val rows = SIGNAL_FIELDS.map { field ->
            val n = native[field]
            val g = guest[field]
            val unavailable = n == null || g == null || field in unavailable(native) || field in unavailable(guest)
            val scoped = field == "android_id_hash" || field == "aaid_hash"
            val equal = normalize(n) == normalize(g)
            mapOf(
                "signal" to field, "host_value" to n, "guest_value" to g,
                "status" to when { unavailable -> "不可得"; equal -> "一致"; scoped -> "不一致"; else -> "不一致" },
                "verdict" to when { unavailable -> "UNAVAILABLE"; equal -> "MATCH"; else -> "MISMATCH" },
                "basis" to when {
                    unavailable -> "null or api_unavailable on one side"
                    scoped && !equal -> "Android per-app/per-user scope, values are expected to differ"
                    equal -> "read-only values are equal after list normalization"
                    else -> "read-only values differ"
                },
            )
        }.toMutableList()
        rows += presenceRows(native, guest)
        rows += listOf("container_trace", "guest_process_name", "guest_data_dir_shape").map { field ->
            mapOf("signal" to field, "host_value" to native[field], "guest_value" to guest[field],
                "status" to if (guest[field] == null) "不可得" else "记录", "verdict" to if (guest[field] == null) "UNAVAILABLE" else "RECORDED",
                "basis" to "diagnostic-only container evidence, no parity claim")
        }
        val network = networkDiff(native, guest, endpoints)
        val failed = rows.any { it["verdict"] == "MISMATCH" }
        val unavailableRows = rows.any { it["verdict"] == "UNAVAILABLE" }
        return mapOf(
            "schema" to "agent-phone.signal-diff.v1", "verdict" to when { failed -> "FAIL"; unavailableRows -> "INSUFFICIENT"; else -> "PASS" },
            "claim" to "NOT_CLAIMED", "fields" to rows, "network" to network,
            "network_interpretation" to "NETWORK_REACHABLE means DNS/TCP/TLS/HTTPS reached the origin. Third-party risk-control outcome is not measured.",
        )
    }

    private fun presenceRows(native: Map<String, Any?>, guest: Map<String, Any?>): List<Map<String, Any?>> {
        fun row(signal: String, host: Any?, guestValue: Any?, status: String, verdict: String, basis: String) =
            mapOf("signal" to signal, "host_value" to host, "guest_value" to guestValue,
                "status" to status, "verdict" to verdict, "basis" to basis)
        val result = mutableListOf<Map<String, Any?>>()
        val hostVisible = native["host_package_visible"]
        val guestVisible = guest["host_package_visible"]
        result += row("host_package_visible", hostVisible, guestVisible,
            if (guestVisible == false) "一致" else "不可得", if (guestVisible == false) "MATCH" else "UNAVAILABLE",
            "guest must not expose the host package; native host visibility is expected")
        val nativeSystem = (native["system_package_count"] as? Number)?.toInt()
        val guestSystem = (guest["system_package_count"] as? Number)?.toInt()
        val systemOk = nativeSystem != null && guestSystem != null && guestSystem >= maxOf(1, (nativeSystem * 0.9).toInt())
        result += row("system_package_count", nativeSystem, guestSystem,
            if (systemOk) "一致" else "不一致", if (systemOk) "MATCH" else "MISMATCH",
            "guest system package count must remain at least 90% of native")
        val installed = (guest["installed_package_count"] as? Number)?.toInt()
        result += row("installed_package_count", native["installed_package_count"], installed,
            if (installed != null && installed >= 20) "一致" else "不一致", if (installed != null && installed >= 20) "MATCH" else "MISMATCH",
            "guest package list must not be near-empty")
        val nativeInstaller = native["installer_package"]
        val guestInstaller = guest["installer_package"]
        val installerVerdict = when {
            nativeInstaller == guestInstaller -> "MATCH"
            guestInstaller == null -> "WARN"
            else -> "MISMATCH"
        }
        result += row("installer_package", nativeInstaller, guestInstaller,
            if (installerVerdict == "MATCH") "一致" else if (installerVerdict == "WARN") "记录" else "不一致",
            installerVerdict, "guest-only installs may truthfully have an unknown installer")
        result += row("own_package_info", native["own_package_info"], guest["own_package_info"],
            if (native["own_package_info"] != null && guest["own_package_info"] != null) "记录" else "不可得",
            if (native["own_package_info"] != null && guest["own_package_info"] != null) "RECORDED" else "UNAVAILABLE",
            "each side reports its actual package metadata without substitution")
        return result
    }

    private fun networkDiff(native: Map<String, Any?>, guest: Map<String, Any?>, endpoints: List<String>): Map<String, Any?> {
        val n = native["network_probe_results"] as? List<*> ?: emptyList<Any?>()
        val g = guest["network_probe_results"] as? List<*> ?: emptyList<Any?>()
        val rows = endpoints.map { endpoint ->
            val host = runCatching { java.net.URL(endpoint).host }.getOrDefault(endpoint)
            val nr = n.mapNotNull { it as? Map<*, *> }.firstOrNull { it["endpoint_id"] == host }
            val gr = g.mapNotNull { it as? Map<*, *> }.firstOrNull { it["endpoint_id"] == host }
            fun reachable(row: Map<*, *>?): Boolean = row != null && row["error"] == null &&
                ((row["http_status"] as? Number)?.toInt() ?: 0) in 200..399
            val nReach = reachable(nr); val gReach = reachable(gr)
            mapOf("endpoint" to endpoint, "host" to host, "native" to nr, "guest" to gr,
                "network_verdict" to when { nReach && gReach -> "NETWORK_REACHABLE"; else -> "NETWORK_UNAVAILABLE" },
                "server_risk_verdict" to "NOT_MEASURED")
        }
        return mapOf("endpoints" to rows, "basis" to "guest process performed the request with its resolver/socket/TLS context")
    }

    private fun unavailable(value: Map<String, Any?>): Set<String> =
        (value["api_unavailable"] as? List<*>)?.mapNotNull { it as? String }?.toSet().orEmpty()

    private fun normalize(value: Any?): Any? = when (value) {
        is List<*> -> value.map { it.toString() }.sorted()
        is Map<*, *> -> value.entries.associate { it.key.toString() to normalize(it.value) }.toSortedMap()
        else -> value
    }

    private fun exportLogcat(root: File, guestPid: Int?): String {
        val target = File(root, "guest-logcat.txt")
        if (guestPid == null || guestPid <= 0) {
            target.writeText("unavailable: guest pid was not reported\n", Charsets.UTF_8)
            return target.absolutePath
        }
        val tags = listOf("SignalDiag", "PackageManagerStub", "IAppOpsManagerProxy", "IWifiManagerProxy", "ITelephonyManagerProxy", "AgentPhoneBcore")
        val text = runCatching {
            val process = ProcessBuilder("logcat", "-d", "--pid=$guestPid", "-v", "threadtime")
                .redirectErrorStream(true).start()
            val bytes = process.inputStream.use { it.readNBytes(LOGCAT_LIMIT + 1) }
            process.waitFor(2, TimeUnit.SECONDS)
            bytes.toString(Charsets.UTF_8).lineSequence()
                .filter { line -> tags.any { tag -> line.contains(tag) } || line.contains("guest", ignoreCase = true) }
                .joinToString("\n").take(LOGCAT_LIMIT)
        }.getOrElse { "unavailable: ${it.javaClass.simpleName}\n" }
        target.writeText(text + "\nfilter=pid=$guestPid tags=${tags.joinToString(",")}\n", Charsets.UTF_8)
        return target.absolutePath
    }

    private fun exportPrivateDirectories(root: File, appId: AppId, record: dev.agentphone.catalog.CatalogRecord?): Map<String, Any?> {
        val candidates = linkedMapOf<String, File>()
        val binding = record?.binding
        if (binding != null) {
            val path = DataSpaceLayout.paths(context.filesDir.toPath(), appId, binding.dataSpaceId)
            candidates["data-spaces"] = path.root.resolve(path.instanceRelativePath).toFile()
        }
        // Bcore's virtual data root is derived from cacheDir.parent/blackbox.
        val blackbox = File(context.cacheDir.parentFile, "blackbox/data/user/0/${record?.packageName ?: "unknown"}")
        candidates["blackbox-guest-data"] = blackbox
        val inventory = candidates.map { (label, directory) ->
            val entries = inventory(directory, root, label)
            label to entries
        }.toMap()
        File(root, "private-directory-inventory.json").writeText(ProbeSerialization.json(inventory) + "\n", Charsets.UTF_8)
        return inventory
    }

    private fun inventory(directory: File, root: File, label: String): Map<String, Any?> {
        val entries = mutableListOf<Map<String, Any?>>()
        if (!directory.exists()) return mapOf("path" to directory.absolutePath, "exists" to false, "empty" to null, "entries" to entries,
            "proof" to "path_missing_or_mapping_wrong")
        fun walk(file: File, depth: Int) {
            if (entries.size >= MAX_ENTRIES || depth > MAX_DEPTH) return
            if (file != directory) {
                val relative = file.relativeTo(directory).path
                val sensitive = SENSITIVE.containsMatchIn(relative)
                val item = linkedMapOf<String, Any?>("path" to relative, "directory" to file.isDirectory, "size" to file.length(), "sensitive" to sensitive)
                if (!sensitive && file.isFile && file.length() <= CONTENT_LIMIT) {
                    val copy = File(root, "private/$label/$relative")
                    copy.parentFile?.mkdirs()
                    runCatching { file.inputStream().use { input -> copy.outputStream().use { output -> input.copyTo(output, CONTENT_LIMIT.toInt()) } } }
                    item["exported_path"] = copy.relativeTo(root).path
                }
                entries += item
            }
            if (file.isDirectory) file.listFiles().orEmpty().sortedBy { it.name }.forEach { walk(it, depth + 1) }
        }
        walk(directory, 0)
        return mapOf("path" to directory.absolutePath, "exists" to true, "empty" to entries.isEmpty(), "entries" to entries,
            "proof" to if (entries.isEmpty()) "directory_exists_and_is_empty" else "directory_readable")
    }

    private fun renderMarkdown(report: Map<String, Any?>, pairId: String, endpoints: List<String>): String = buildString {
        appendLine("# Network-risk signal diff")
        appendLine("pair_id=$pairId")
        appendLine("verdict=${report["verdict"]} claim=NOT_CLAIMED")
        appendLine("endpoints=${endpoints.joinToString(", ")}")
        appendLine()
        appendLine("| Signal | Host | Guest | Status | Basis |")
        appendLine("|---|---|---|---|---|")
        for (row in report["fields"] as List<*>) {
            val item = row as Map<*, *>
            appendLine("| ${item["signal"]} | ${item["host_value"] ?: "null"} | ${item["guest_value"] ?: "null"} | ${item["status"]} | ${item["basis"]} |")
        }
        appendLine()
        appendLine("Network reachability is separate from third-party risk-control. `server_risk_verdict=NOT_MEASURED` is intentional.")
    }

    private companion object {
        val SIGNAL_FIELDS = listOf(
            "build_model", "build_manufacturer", "build_brand", "build_device", "build_product", "build_display", "build_fingerprint", "sdk_int",
            "android_id_hash", "oaid_hash",
            "permission_states", "appop_states", "network_operator", "sim_operator", "network_country_iso", "sim_country_iso", "phone_type", "imei_state", "imsi_state",
            "transports", "validated", "metered", "roaming", "vpn_active", "capability_internet", "capability_not_restricted", "capability_not_suspended", "capability_not_vpn",
            "dns_servers", "private_dns_mode", "private_dns_hostname_hash", "proxy", "cleartext_permitted", "cleartext_policy_source",
            "cleartext_permitted_default", "uid_cleartext_network_policy", "uid_network_policy",
        )
        val SENSITIVE = Regex("(?i)(account|token|password|passwd|cookie|secret|credential|auth|session|key)")
        const val MAX_DEPTH = 5
        const val MAX_ENTRIES = 1000
        const val CONTENT_LIMIT = 64 * 1024L
        const val LOGCAT_LIMIT = 256 * 1024
    }
}

