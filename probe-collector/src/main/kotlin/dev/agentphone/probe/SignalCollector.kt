package dev.agentphone.probe

import android.app.AppOpsManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.Settings
import android.security.NetworkSecurityPolicy
import android.telephony.TelephonyManager
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import java.time.Instant

/**
 * Read-only environment signal collection used by the native/guest diff.
 *
 * Values that identify a device are hashed before they leave the process.
 * Missing APIs are represented by null and [api_unavailable]. No value is
 * copied from the host into a guest snapshot and this class never changes a
 * network, permission, identifier, or package-manager setting.
 */
object SignalCollector {
    private val permissionSet = listOf(
        "android.permission.INTERNET", "android.permission.ACCESS_NETWORK_STATE",
        "android.permission.ACCESS_WIFI_STATE", "android.permission.ACCESS_FINE_LOCATION",
        "android.permission.ACCESS_COARSE_LOCATION", "android.permission.READ_PHONE_STATE",
        "android.permission.CAMERA", "android.permission.RECORD_AUDIO",
        "android.permission.POST_NOTIFICATIONS", "android.permission.READ_MEDIA_IMAGES",
    )
    private val appOpsSet = listOf(
        AppOpsManager.OPSTR_FINE_LOCATION, AppOpsManager.OPSTR_COARSE_LOCATION,
        AppOpsManager.OPSTR_CAMERA, AppOpsManager.OPSTR_RECORD_AUDIO,
        AppOpsManager.OPSTR_READ_PHONE_STATE,
    )

    fun collect(
        context: Context,
        side: String,
        pairId: String,
        endpointUrls: List<String> = emptyList(),
        hostPackage: String? = null,
    ): Map<String, Any?> {
        require(side == "native" || side == "container") { "side must be native or container" }
        require(pairId.isNotBlank()) { "pairId is required" }
        val unavailable = linkedSetOf<String>()
        val out = linkedMapOf<String, Any?>(
            "probe_id" to "$pairId-$side-${System.nanoTime()}", "pair_id" to pairId,
            "side" to side, "app_id" to context.packageName,
            "timestamp_iso" to Instant.now().toString(),
        )
        buildIdentity(out)
        identity(context, out, unavailable)
        packageVisibility(context, out, unavailable, hostPackage)
        permissions(context, out, unavailable)
        telephony(context, out, unavailable)
        connectivity(context, out, unavailable)
        cleartext(context, out, unavailable)
        containerTrace(context, out, unavailable)
        endpointUrls.filter { it.isNotBlank() }.forEach { url ->
            val result = endpoint(context, url)
            @Suppress("UNCHECKED_CAST")
            (out.getOrPut("network_probe_results") { mutableListOf<Map<String, Any?>>() }
                    as MutableList<Map<String, Any?>>).add(result)
            if (result["error"] != null && result["http_status"] == null) {
                unavailable += "network_probe:${result["endpoint_id"]}"
            }
        }
        if (endpointUrls.none { it.isNotBlank() }) unavailable += "network_probe_results"
        out["api_unavailable"] = unavailable.toList()
        return out
    }

    private fun buildIdentity(out: MutableMap<String, Any?>) {
        out["build_model"] = Build.MODEL
        out["build_manufacturer"] = Build.MANUFACTURER
        out["build_brand"] = Build.BRAND
        out["build_device"] = Build.DEVICE
        out["build_product"] = Build.PRODUCT
        out["build_display"] = Build.DISPLAY
        out["build_fingerprint"] = Build.FINGERPRINT
        out["sdk_int"] = Build.VERSION.SDK_INT
        out["release"] = Build.VERSION.RELEASE
    }

    private fun identity(context: Context, out: MutableMap<String, Any?>, unavailable: MutableSet<String>) {
        val androidId = runCatching {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
        }.getOrNull()
        out["android_id_hash"] = androidId?.let(::hash)
        out["android_id_format_ok"] = androidId?.matches(Regex("[0-9a-fA-F]{16}"))
        if (androidId == null) unavailable += "android_id_hash"
        val oaid = readOaid(context)
        out["oaid_hash"] = oaid?.let(::hash)
        if (oaid == null) unavailable += "oaid_hash"
        // This module has no GAID SDK. Reporting unavailable is intentional.
        unavailable += "gaid_hash"
        unavailable += "aaid_hash"
        out["aaid_format_ok"] = null
    }

    private fun readOaid(context: Context): String? {
        runCatching { Settings.Secure.getString(context.contentResolver, "pps_oaid") }
            .getOrNull()?.takeIf { it.isNotBlank() }?.let { return it }
        runCatching {
            context.contentResolver.query(
                Uri.parse("content://com.vivo.vms.IdProvider/IdentifierId/OAID"),
                null, null, null, null,
            )?.use { cursor ->
                if (!cursor.moveToFirst()) null
                else cursor.getColumnIndex("value").takeIf { it >= 0 }?.let(cursor::getString)
            }
        }.getOrNull()?.takeIf { it.isNotBlank() }?.let { return it }
        return runCatching {
            val type = Class.forName("com.android.id.impl.IdProviderImpl")
            val instance = type.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
            type.getMethod("getOAID", Context::class.java).invoke(instance, context) as? String
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    private fun packageVisibility(
        context: Context,
        out: MutableMap<String, Any?>,
        unavailable: MutableSet<String>,
        hostPackage: String?,
    ) {
        val pm = context.packageManager
        val apps = runCatching { pm.getInstalledApplications(PackageManager.MATCH_ALL) }.getOrNull()
        if (apps == null) {
            unavailable += listOf("installed_package_count", "system_package_count", "host_package_visible")
        } else {
            out["installed_package_count"] = apps.size
            out["system_package_count"] = apps.count {
                it.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
            }
            out["host_package_visible"] = hostPackage?.let { host -> apps.any { it.packageName == host } }
            if (hostPackage == null) unavailable += "host_package_visible"
        }
        val own = runCatching { pm.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS) }.getOrNull()
        out["own_package_info"] = own?.let {
            mapOf("package_name" to it.packageName, "version_code" to it.longVersionCode,
                "requested_permission_count" to (it.requestedPermissions?.size ?: 0))
        }
        if (own == null) unavailable += "own_package_info"
        @Suppress("DEPRECATION")
        out["installer_package"] = runCatching { pm.getInstallerPackageName(context.packageName) }.getOrNull()
    }

    private fun permissions(context: Context, out: MutableMap<String, Any?>, unavailable: MutableSet<String>) {
        out["permission_states"] = permissionSet.associateWith {
            context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
        }
        val manager = context.getSystemService(AppOpsManager::class.java)
        if (manager == null) {
            out["appop_states"] = emptyMap<String, Any?>()
            unavailable += "appop_states"
        } else {
            out["appop_states"] = appOpsSet.associateWith { op ->
                runCatching { manager.checkOpNoThrow(op, Process.myUid(), context.packageName) }.getOrNull()
            }
        }
    }

    private fun telephony(context: Context, out: MutableMap<String, Any?>, unavailable: MutableSet<String>) {
        val tm = context.getSystemService(TelephonyManager::class.java)
        if (tm == null) {
            unavailable += listOf("network_operator", "sim_operator", "network_country_iso", "sim_country_iso", "phone_type", "imei_state", "imsi_state")
            return
        }
        out["network_operator"] = tm.networkOperator?.takeIf(String::isNotBlank)
        out["sim_operator"] = tm.simOperator?.takeIf(String::isNotBlank)
        out["network_country_iso"] = tm.networkCountryIso?.takeIf(String::isNotBlank)
        out["sim_country_iso"] = tm.simCountryIso?.takeIf(String::isNotBlank)
        out["phone_type"] = tm.phoneType
        out["imei_state"] = identifierState { tm.imei }
        out["imsi_state"] = identifierState { tm.subscriberId }
    }

    private fun identifierState(read: () -> String?): String = try {
        if (read().isNullOrBlank()) "null" else "present"
    } catch (_: SecurityException) { "security_exception" }
    catch (e: Exception) { "error_${e.javaClass.simpleName}" }

    private fun connectivity(context: Context, out: MutableMap<String, Any?>, unavailable: MutableSet<String>) {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val active = runCatching { cm?.activeNetwork }.getOrNull()
        val caps = active?.let { runCatching { cm?.getNetworkCapabilities(it) }.getOrNull() }
        val links = active?.let { runCatching { cm?.getLinkProperties(it) }.getOrNull() }
        if (caps == null || links == null) {
            unavailable += listOf("transports", "validated", "metered", "roaming", "vpn_active", "dns_servers", "proxy", "private_dns_mode", "private_dns_hostname_hash")
            return
        }
        val transportNames = listOf(
            NetworkCapabilities.TRANSPORT_WIFI to "WIFI", NetworkCapabilities.TRANSPORT_CELLULAR to "CELLULAR",
            NetworkCapabilities.TRANSPORT_ETHERNET to "ETHERNET", NetworkCapabilities.TRANSPORT_BLUETOOTH to "BLUETOOTH",
            NetworkCapabilities.TRANSPORT_VPN to "VPN", NetworkCapabilities.TRANSPORT_USB to "USB",
        ).filter { caps.hasTransport(it.first) }.map { it.second }
        out["transports"] = transportNames
        out["validated"] = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        out["metered"] = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        out["roaming"] = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING)
        out["vpn_active"] = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        out["capability_internet"] = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        out["capability_not_restricted"] = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)
        out["capability_not_suspended"] = if (Build.VERSION.SDK_INT >= 28) caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED) else null
        out["capability_not_vpn"] = if (Build.VERSION.SDK_INT >= 23) caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) else null
        out["dns_servers"] = links.dnsServers.mapNotNull { it.hostAddress }.sorted()
        val privateDns = links.isPrivateDnsActive
        out["private_dns_mode"] = if (!privateDns) "off" else if (links.privateDnsServerName.isNullOrBlank()) "opportunistic" else "hostname"
        out["private_dns_hostname_hash"] = if (!privateDns) "off" else links.privateDnsServerName?.let(::hash)
        val proxy = links.httpProxy
        out["proxy"] = if (proxy == null || (proxy.host.isNullOrBlank() && proxy.pacFileUrl == null)) "DIRECT"
            else mapOf("host" to proxy.host, "port" to proxy.port, "pac_url" to proxy.pacFileUrl?.toString(), "exclusion_list" to proxy.exclusionList.toList())
    }

    private fun cleartext(context: Context, out: MutableMap<String, Any?>, unavailable: MutableSet<String>) {
        if (Build.VERSION.SDK_INT < 23) {
            unavailable += "cleartext_permitted"
            return
        }
        out["cleartext_permitted"] = runCatching {
            NetworkSecurityPolicy.getInstance().isCleartextTrafficPermitted(context.packageName)
        }.getOrNull()
        out["cleartext_policy_source"] = "NetworkSecurityPolicy.isCleartextTrafficPermitted(packageName)"
        out["cleartext_permitted_default"] = runCatching {
            NetworkSecurityPolicy.getInstance().isCleartextTrafficPermitted()
        }.getOrNull()
        // Same per-UID netpolicy getters the guest collector reads, so the
        // host/guest diff compares like with like. Privileged getters are
        // expected to be denied for a normal app; record state, never a value.
        for ((field, method) in listOf(
            "uid_cleartext_network_policy" to "getUidCleartextNetworkPolicy",
            "uid_network_policy" to "getUidPolicy")) {
            try {
                val sm = Class.forName("android.os.ServiceManager")
                val binder = sm.getMethod("getService", String::class.java).invoke(null, "netpolicy")
                    as? android.os.IBinder ?: throw IllegalStateException("service_unavailable")
                val stub = Class.forName("android.net.INetworkPolicyManager\$Stub")
                val svc = stub.getMethod("asInterface", android.os.IBinder::class.java).invoke(null, binder)
                val v = svc.javaClass.getMethod(method, Int::class.javaPrimitiveType)
                    .invoke(svc, android.os.Process.myUid())
                out[field] = (v as? Number)?.toInt()
                out[field + "_state"] = "value"
            } catch (e: Exception) {
                val cause = generateSequence(e as Throwable) { it.cause }.last()
                out[field] = null
                out[field + "_state"] = if (cause is SecurityException) "security_exception" else "error_" + cause.javaClass.simpleName
                unavailable += field
            }
            out[field + "_source"] = "INetworkPolicyManager.$method(myUid)"
        }
    }

    private fun containerTrace(context: Context, out: MutableMap<String, Any?>, unavailable: MutableSet<String>) {
        val data = context.dataDir
        val files = context.filesDir
        val external = context.getExternalFilesDir(null)
        out["guest_process_name"] = runCatching { Application.getProcessNameCompat() }.getOrNull()
            ?: "pid:${Process.myPid()}"
        out["guest_data_dir_shape"] = mapOf(
            "data_dir" to data?.absolutePath, "files_dir" to files?.absolutePath,
            "external_files_dir" to external?.absolutePath,
            "data_exists" to (data?.exists() == true), "files_exists" to (files?.exists() == true),
        )
        val paths = listOfNotNull(data, files, external).map { it.absolutePath }
        out["container_trace"] = mapOf(
            "pid" to Process.myPid(), "process_name" to out["guest_process_name"],
            "paths" to paths, "blackbox_path_visible" to paths.any { it.contains("blackbox", ignoreCase = true) },
            "data_space_path_visible" to paths.any { it.contains("data-spaces", ignoreCase = true) },
        )
        if (paths.isEmpty()) unavailable += "container_trace"
    }

    private fun endpoint(context: Context, endpointUrl: String): Map<String, Any?> {
        val url = runCatching { URL(endpointUrl) }.getOrNull()
            ?: return mapOf("endpoint_id" to endpointUrl, "error" to "invalid_url", "http_status" to null)
        if (!url.protocol.equals("https", ignoreCase = true) || url.host.isBlank() || url.userInfo != null) {
            return mapOf("endpoint_id" to url.host, "error" to "endpoint_must_be_https", "http_status" to null)
        }
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val links = cm?.activeNetwork?.let { cm.getLinkProperties(it) }
        return runCatching {
            val proxy = selectEndpointProxy(url, links?.httpProxy?.host, links?.httpProxy?.port ?: 0, links?.httpProxy?.pacFileUrl?.toString())
            EndpointProbeRunner(EndpointClock { android.os.SystemClock.elapsedRealtime() }, AndroidEndpointConnector(proxy))
                .collect(url.toString(), url.host, url.port.takeIf { it >= 0 } ?: 443, false) +
                ("endpoint_id" to url.host)
        }.getOrElse { mapOf("endpoint_id" to url.host, "error" to it.javaClass.simpleName, "http_status" to null) }
    }

    private fun hash(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }.substring(0, 16)
}

private object Application {
    fun getProcessNameCompat(): String? = runCatching {
        android.app.Application.getProcessName()
    }.getOrNull()
}
