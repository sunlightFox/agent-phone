package dev.agentphone.probe.signal

import android.app.AppOpsManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Process
import android.provider.Settings
import android.telephony.TelephonyManager
import java.net.InetAddress
import java.net.URL
import java.security.MessageDigest
import java.time.Instant
import javax.net.ssl.HttpsURLConnection
import org.json.JSONArray
import org.json.JSONObject

/**
 * Environment-signal collector for the native/container parity probe.
 *
 * Run the SAME probe APK natively and as a container guest, with the same
 * declared permissions and <queries> as the host app, then feed both JSON
 * records to probes/signal/signal_probe.py. Identifiers are emitted only as
 * truncated SHA-256 hashes; raw values never leave the device in a record.
 *
 * Nothing here rewrites a signal: no custom DNS/DoH, proxy, user-agent, or
 * identifier substitution. An unavailable API yields null plus an
 * api_unavailable entry, never an invented value.
 */
object SignalCollector {

    private val PERMISSIONS = listOf(
        "android.permission.INTERNET",
        "android.permission.ACCESS_NETWORK_STATE",
        "android.permission.ACCESS_WIFI_STATE",
        "android.permission.ACCESS_FINE_LOCATION",
        "android.permission.ACCESS_COARSE_LOCATION",
        "android.permission.READ_PHONE_STATE",
        "android.permission.CAMERA",
        "android.permission.RECORD_AUDIO",
        "android.permission.POST_NOTIFICATIONS",
        "android.permission.READ_MEDIA_IMAGES",
    )

    private val APPOPS = listOf(
        AppOpsManager.OPSTR_FINE_LOCATION,
        AppOpsManager.OPSTR_COARSE_LOCATION,
        AppOpsManager.OPSTR_CAMERA,
        AppOpsManager.OPSTR_RECORD_AUDIO,
        AppOpsManager.OPSTR_READ_PHONE_STATE,
    )

    /**
     * @param side "native" or "container" (harness-supplied label)
     * @param endpointUrl controlled HTTPS echo endpoint returning
     *   {"server_observed_ip": "..."}; null skips egress (field unavailable)
     * @param hostPackage container package name, checked for guest visibility
     */
    fun collect(
        context: Context,
        side: String,
        pairId: String,
        endpointUrl: String?,
        hostPackage: String = "dev.agentphone",
    ): JSONObject {
        val unavailable = mutableListOf<String>()
        val out = JSONObject()
        out.put("probe_id", "$pairId-$side-${System.nanoTime()}")
        out.put("pair_id", pairId)
        out.put("side", side)
        out.put("app_id", context.packageName)
        out.put("timestamp_iso", Instant.now().toString())

        network(context, endpointUrl, out, unavailable)
        wifi(context, out, unavailable)
        telephony(context, out, unavailable)
        identity(context, out, unavailable)
        packages(context, hostPackage, out, unavailable)
        permissions(context, out)

        out.put("build_model", Build.MODEL)
        out.put("build_manufacturer", Build.MANUFACTURER)
        out.put("build_fingerprint", Build.FINGERPRINT)
        out.put("sdk_int", Build.VERSION.SDK_INT)
        out.put("api_unavailable", JSONArray(unavailable))
        return out
    }

    private fun network(
        context: Context,
        endpointUrl: String?,
        out: JSONObject,
        unavailable: MutableList<String>,
    ) {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val active = cm?.activeNetwork
        val caps = active?.let { cm.getNetworkCapabilities(it) }
        val lp = active?.let { cm.getLinkProperties(it) }
        if (caps == null || lp == null) {
            unavailable += listOf(
                "transports", "validated", "metered", "roaming", "vpn_active",
                "dns_servers", "private_dns_mode", "private_dns_hostname_hash", "proxy",
            )
        } else {
            val transports = listOf(
                NetworkCapabilities.TRANSPORT_WIFI to "WIFI",
                NetworkCapabilities.TRANSPORT_CELLULAR to "CELLULAR",
                NetworkCapabilities.TRANSPORT_ETHERNET to "ETHERNET",
                NetworkCapabilities.TRANSPORT_VPN to "VPN",
            ).filter { caps.hasTransport(it.first) }.map { it.second }
            out.put("transports", JSONArray(transports))
            out.put("validated", caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))
            out.put("metered", !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
            out.put("roaming", !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING))
            out.put("vpn_active", caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN))
            out.put("dns_servers", JSONArray(lp.dnsServers.mapNotNull { it.hostAddress }.sorted()))
            val privateDns = lp.isPrivateDnsActive
            out.put(
                "private_dns_mode",
                if (!privateDns) "off"
                else if (lp.privateDnsServerName.isNullOrBlank()) "opportunistic" else "hostname",
            )
            out.put(
                "private_dns_hostname_hash",
                if (!privateDns) "off" else lp.privateDnsServerName?.let { hash(it) },
            )
            val proxy = lp.httpProxy
            out.put(
                "proxy",
                if (proxy == null || (proxy.host.isNullOrBlank() && proxy.pacFileUrl == null)) "DIRECT"
                else "${proxy.host}:${proxy.port}",
            )
        }
        if (endpointUrl == null) {
            unavailable += listOf("server_observed_ip", "dns_answers")
            return
        }
        val host = URL(endpointUrl).host
        runCatching {
            InetAddress.getAllByName(host).mapNotNull { it.hostAddress }.distinct().sorted()
        }.onSuccess { out.put("dns_answers", JSONArray(it)) }
            .onFailure { unavailable += "dns_answers" }
        runCatching {
            val conn = URL(endpointUrl).openConnection() as HttpsURLConnection
            conn.connectTimeout = 15_000
            conn.readTimeout = 15_000
            val body = conn.inputStream.use { it.readBytes().decodeToString() }
            conn.disconnect()
            JSONObject(body).optString("server_observed_ip").takeIf { it.isNotBlank() }
        }.onSuccess { ip ->
            if (ip == null) unavailable += "server_observed_ip"
            else out.put("server_observed_ip", ip)
        }.onFailure { unavailable += "server_observed_ip" }
    }

    @Suppress("DEPRECATION")
    private fun wifi(context: Context, out: JSONObject, unavailable: MutableList<String>) {
        val wm = context.applicationContext.getSystemService(WifiManager::class.java)
        val info = runCatching { wm?.connectionInfo }.getOrNull()
        if (info == null) {
            unavailable += listOf("wifi_ssid_hash", "wifi_bssid_hash", "wifi_mac_state", "wifi_ip_present")
            return
        }
        val ssid = info.ssid
        out.put(
            "wifi_ssid_hash",
            when {
                ssid == null -> null
                ssid.contains("unknown") -> "redacted"
                else -> hash(ssid)
            },
        )
        val bssid = info.bssid
        out.put(
            "wifi_bssid_hash",
            when {
                bssid == null -> null
                bssid == "02:00:00:00:00:00" -> "redacted"
                else -> hash(bssid)
            },
        )
        out.put(
            "wifi_mac_state",
            if (info.macAddress == "02:00:00:00:00:00") "redacted" else "present",
        )
        out.put("wifi_ip_present", info.ipAddress != 0)
    }

    private fun telephony(context: Context, out: JSONObject, unavailable: MutableList<String>) {
        val tm = context.getSystemService(TelephonyManager::class.java)
        if (tm == null) {
            unavailable += listOf(
                "network_operator", "sim_operator", "network_country_iso",
                "sim_country_iso", "phone_type", "imei_state", "imsi_state",
            )
            return
        }
        out.put("network_operator", tm.networkOperator?.takeIf { it.isNotBlank() })
        out.put("sim_operator", tm.simOperator?.takeIf { it.isNotBlank() })
        out.put("network_country_iso", tm.networkCountryIso?.takeIf { it.isNotBlank() })
        out.put("sim_country_iso", tm.simCountryIso?.takeIf { it.isNotBlank() })
        out.put("phone_type", tm.phoneType)
        // State only, never the value: a normal app must not obtain these.
        out.put("imei_state", identifierState { tm.imei })
        out.put("imsi_state", identifierState { tm.subscriberId })
    }

    private fun identifierState(read: () -> String?): String = try {
        if (read().isNullOrBlank()) "null" else "present"
    } catch (e: SecurityException) {
        "security_exception"
    } catch (e: Exception) {
        "error_${e.javaClass.simpleName}"
    }

    private fun identity(context: Context, out: JSONObject, unavailable: MutableList<String>) {
        val androidId = runCatching {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
        }.getOrNull()
        out.put("android_id_hash", androidId?.let { hash(it) })
        out.put(
            "android_id_format_ok",
            androidId != null && androidId.matches(Regex("[0-9a-fA-F]{16}")),
        )
        val oaid = readOaid(context)
        out.put("oaid_hash", oaid?.let { hash(it) })
        if (oaid == null) unavailable += "oaid_hash"
        // GAID/AAID require the respective SDKs in the probe APK; absent SDK
        // is reported unavailable, never substituted.
        unavailable += listOf("gaid_hash", "aaid_hash")
        out.put("aaid_format_ok", JSONObject.NULL)
    }

    /**
     * Best-effort OAID through the same public supplier surfaces apps use:
     * Huawei secure setting, Vivo identifier provider, Xiaomi IdProviderImpl.
     * Other OEMs need their MSA supplier SDK in the probe APK; when none of
     * these answer, OAID is unavailable rather than approximated.
     */
    private fun readOaid(context: Context): String? {
        runCatching {
            Settings.Secure.getString(context.contentResolver, "pps_oaid")
        }.getOrNull()?.takeIf { it.isNotBlank() }?.let { return it }

        runCatching {
            context.contentResolver.query(
                Uri.parse("content://com.vivo.vms.IdProvider/IdentifierId/OAID"),
                null, null, null, null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex("value")
                    if (idx >= 0) cursor.getString(idx) else null
                } else null
            }
        }.getOrNull()?.takeIf { it.isNotBlank() }?.let { return it }

        runCatching {
            val clazz = Class.forName("com.android.id.impl.IdProviderImpl")
            val instance = clazz.getDeclaredConstructor().apply { isAccessible = true }
                .newInstance()
            val method = clazz.getMethod("getOAID", Context::class.java)
            method.invoke(instance, context) as? String
        }.getOrNull()?.takeIf { it.isNotBlank() }?.let { return it }

        return null
    }

    private fun packages(
        context: Context,
        hostPackage: String,
        out: JSONObject,
        unavailable: MutableList<String>,
    ) {
        val pm = context.packageManager
        val installed = runCatching {
            pm.getInstalledApplications(PackageManager.MATCH_ALL)
        }.getOrNull()
        if (installed == null) {
            unavailable += listOf(
                "installed_package_count", "system_package_count",
                "host_package_visible", "vending_present",
            )
        } else {
            out.put("installed_package_count", installed.size)
            out.put(
                "system_package_count",
                installed.count {
                    it.flags and (ApplicationInfo.FLAG_SYSTEM or
                        ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
                },
            )
            out.put("host_package_visible", installed.any { it.packageName == hostPackage })
            out.put("vending_present", installed.any { it.packageName == "com.android.vending" })
        }
        @Suppress("DEPRECATION")
        val installer = runCatching { pm.getInstallerPackageName(context.packageName) }.getOrNull()
        out.put("installer_package", installer ?: JSONObject.NULL)
    }

    private fun permissions(context: Context, out: JSONObject) {
        val states = JSONObject()
        for (perm in PERMISSIONS) {
            states.put(
                perm,
                context.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED,
            )
        }
        out.put("permission_states", states)

        val appOps = context.getSystemService(AppOpsManager::class.java)
        val opStates = JSONObject()
        if (appOps != null) {
            for (op in APPOPS) {
                val mode = runCatching {
                    appOps.checkOpNoThrow(op, Process.myUid(), context.packageName)
                }.getOrNull()
                opStates.put(op, mode ?: JSONObject.NULL)
            }
        }
        out.put("appop_states", opStates)
    }

    private fun hash(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.substring(0, 16)
    }
}
