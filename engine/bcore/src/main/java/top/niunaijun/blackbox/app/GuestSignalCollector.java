package top.niunaijun.blackbox.app;

import android.app.AppOpsManager;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.NetworkCapabilities;
import android.net.ProxyInfo;
import android.os.Build;
import android.os.Bundle;
import android.os.Process;
import android.provider.Settings;
import android.security.NetworkSecurityPolicy;
import android.telephony.TelephonyManager;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.URL;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

import top.niunaijun.blackbox.BlackBoxCore;

/**
 * Read-only guest-side signal collector. It deliberately lives in bcore so
 * the calls execute with the guest Context and hooked services, rather than
 * collecting host values and copying them into the guest. Identifiers are
 * hashed and endpoint requests use the platform resolver and TLS stack.
 */
public final class GuestSignalCollector {
    private static final String[] PERMISSIONS = {
            "android.permission.INTERNET", "android.permission.ACCESS_NETWORK_STATE",
            "android.permission.ACCESS_WIFI_STATE", "android.permission.ACCESS_FINE_LOCATION",
            "android.permission.ACCESS_COARSE_LOCATION", "android.permission.READ_PHONE_STATE",
            "android.permission.CAMERA", "android.permission.RECORD_AUDIO",
            "android.permission.POST_NOTIFICATIONS", "android.permission.READ_MEDIA_IMAGES"};
    private static final String[] APPOPS = {
            AppOpsManager.OPSTR_FINE_LOCATION, AppOpsManager.OPSTR_COARSE_LOCATION,
            AppOpsManager.OPSTR_CAMERA, AppOpsManager.OPSTR_RECORD_AUDIO,
            AppOpsManager.OPSTR_READ_PHONE_STATE};

    private GuestSignalCollector() {}

    public static Bundle collect(String endpointCsv) {
        Context context = BActivityThread.getApplication();
        Bundle out = new Bundle();
        ArrayList<String> unavailable = new ArrayList<>();
        if (context == null) {
            // Never substitute a host Context for a missing guest Context.
            // Doing that would turn an unavailable guest observation into a
            // false parity result.
            unavailable.add("guest_context_unavailable");
            out.putStringArrayList("api_unavailable", unavailable);
            return out;
        }
        out.putString("probe_id", "guest-" + Process.myPid() + "-" + System.nanoTime());
        out.putString("side", "container");
        out.putString("app_id", context.getPackageName());
        out.putString("timestamp_iso", Instant.now().toString());
        build(out);
        identity(context, out, unavailable);
        packages(context, out, unavailable);
        permissions(context, out, unavailable);
        telephony(context, out, unavailable);
        connectivity(context, out, unavailable);
        cleartext(context, out, unavailable);
        traces(context, out, unavailable);
        ArrayList<Bundle> probes = new ArrayList<>();
        if (endpointCsv != null) {
            for (String value : endpointCsv.split(",")) {
                String endpoint = value.trim();
                if (endpoint.length() == 0) continue;
                Bundle result = endpoint(endpoint);
                probes.add(result);
                if (result.getString("error") != null) {
                    unavailable.add("network_probe:" + result.getString("endpoint_id"));
                }
            }
        }
        if (probes.isEmpty()) unavailable.add("network_probe_results");
        out.putParcelableArrayList("network_probe_results", probes);
        out.putStringArrayList("api_unavailable", unique(unavailable));
        return out;
    }

    private static void build(Bundle out) {
        out.putString("build_model", Build.MODEL);
        out.putString("build_manufacturer", Build.MANUFACTURER);
        out.putString("build_brand", Build.BRAND);
        out.putString("build_device", Build.DEVICE);
        out.putString("build_product", Build.PRODUCT);
        out.putString("build_display", Build.DISPLAY);
        out.putString("build_fingerprint", Build.FINGERPRINT);
        out.putInt("sdk_int", Build.VERSION.SDK_INT);
        out.putString("release", Build.VERSION.RELEASE);
    }

    private static void identity(Context context, Bundle out, ArrayList<String> unavailable) {
        String value = null;
        try { value = Settings.Secure.getString(context.getContentResolver(), Settings.Secure.ANDROID_ID); }
        catch (Throwable ignored) {}
        out.putString("android_id_hash", value == null ? null : hash(value));
        out.putBoolean("android_id_format_ok", value != null && value.matches("[0-9a-fA-F]{16}"));
        if (value == null) unavailable.add("android_id_hash");
        String oaid = readOaid(context);
        out.putString("oaid_hash", oaid == null ? null : hash(oaid));
        if (oaid == null) unavailable.add("oaid_hash");
        unavailable.add("gaid_hash");
        unavailable.add("aaid_hash");
    }

    private static String readOaid(Context context) {
        try {
            String value = Settings.Secure.getString(context.getContentResolver(), "pps_oaid");
            if (value != null && !value.isEmpty()) return value;
        } catch (Throwable ignored) {}
        try {
            android.database.Cursor cursor = context.getContentResolver().query(
                    android.net.Uri.parse("content://com.vivo.vms.IdProvider/IdentifierId/OAID"),
                    null, null, null, null);
            if (cursor != null) try {
                if (cursor.moveToFirst()) {
                    int index = cursor.getColumnIndex("value");
                    if (index >= 0) {
                        String value = cursor.getString(index);
                        if (value != null && !value.isEmpty()) return value;
                    }
                }
            } finally { cursor.close(); }
        } catch (Throwable ignored) {}
        try {
            Class<?> type = Class.forName("com.android.id.impl.IdProviderImpl");
            Object instance = type.getDeclaredConstructor().newInstance();
            Object value = type.getMethod("getOAID", Context.class).invoke(instance, context);
            return value instanceof String && !((String) value).isEmpty() ? (String) value : null;
        } catch (Throwable ignored) { return null; }
    }

    private static void packages(Context context, Bundle out, ArrayList<String> unavailable) {
        PackageManager pm = context.getPackageManager();
        List<ApplicationInfo> apps = null;
        try { apps = pm.getInstalledApplications(PackageManager.MATCH_ALL); }
        catch (Throwable ignored) {}
        if (apps == null) {
            unavailable.add("installed_package_count");
            unavailable.add("system_package_count");
            unavailable.add("host_package_visible");
        } else {
            int systems = 0;
            for (ApplicationInfo info : apps) {
                if ((info.flags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0) systems++;
            }
            out.putInt("installed_package_count", apps.size());
            out.putInt("system_package_count", systems);
            boolean hostVisible = false;
            for (ApplicationInfo info : apps) if (BlackBoxCore.getHostPkg().equals(info.packageName)) hostVisible = true;
            out.putBoolean("host_package_visible", hostVisible);
        }
        try {
            PackageInfo own = pm.getPackageInfo(context.getPackageName(), PackageManager.GET_PERMISSIONS);
            Bundle info = new Bundle();
            info.putString("package_name", own.packageName);
            if (Build.VERSION.SDK_INT >= 28) info.putLong("version_code", own.getLongVersionCode());
            else info.putLong("version_code", own.versionCode);
            info.putInt("requested_permission_count", own.requestedPermissions == null ? 0 : own.requestedPermissions.length);
            out.putBundle("own_package_info", info);
        } catch (Throwable error) { unavailable.add("own_package_info"); }
        try { out.putString("installer_package", pm.getInstallerPackageName(context.getPackageName())); }
        catch (Throwable ignored) { out.putString("installer_package", null); }
    }

    private static void permissions(Context context, Bundle out, ArrayList<String> unavailable) {
        Bundle states = new Bundle();
        for (String permission : PERMISSIONS) states.putBoolean(permission,
                context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED);
        out.putBundle("permission_states", states);
        AppOpsManager manager = (AppOpsManager) context.getSystemService(Context.APP_OPS_SERVICE);
        Bundle ops = new Bundle();
        if (manager == null) unavailable.add("appop_states");
        else for (String op : APPOPS) {
            try { ops.putInt(op, manager.checkOpNoThrow(op, Process.myUid(), context.getPackageName())); }
            catch (Throwable ignored) { ops.putString(op, "unavailable"); }
        }
        out.putBundle("appop_states", ops);
    }

    private static void telephony(Context context, Bundle out, ArrayList<String> unavailable) {
        TelephonyManager tm = (TelephonyManager) context.getSystemService(Context.TELEPHONY_SERVICE);
        if (tm == null) {
            unavailable.addAll(Arrays.asList("network_operator", "sim_operator", "network_country_iso",
                    "sim_country_iso", "phone_type", "imei_state", "imsi_state"));
            return;
        }
        out.putString("network_operator", emptyToNull(tm.getNetworkOperator()));
        out.putString("sim_operator", emptyToNull(tm.getSimOperator()));
        out.putString("network_country_iso", emptyToNull(tm.getNetworkCountryIso()));
        out.putString("sim_country_iso", emptyToNull(tm.getSimCountryIso()));
        out.putInt("phone_type", tm.getPhoneType());
        out.putString("imei_state", identifierState(() -> tm.getImei()));
        out.putString("imsi_state", identifierState(() -> tm.getSubscriberId()));
    }

    private interface ReadString { String read(); }
    private static String identifierState(ReadString read) {
        try { return emptyToNull(read.read()) == null ? "null" : "present"; }
        catch (SecurityException error) { return "security_exception"; }
        catch (Throwable error) { return "error_" + error.getClass().getSimpleName(); }
    }

    private static void connectivity(Context context, Bundle out, ArrayList<String> unavailable) {
        ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        android.net.Network network = null;
        try { network = cm == null ? null : cm.getActiveNetwork(); } catch (Throwable ignored) {}
        NetworkCapabilities caps = null;
        LinkProperties links = null;
        try { if (cm != null && network != null) caps = cm.getNetworkCapabilities(network); } catch (Throwable ignored) {}
        try { if (cm != null && network != null) links = cm.getLinkProperties(network); } catch (Throwable ignored) {}
        if (caps == null || links == null) {
            unavailable.addAll(Arrays.asList("transports", "validated", "metered", "roaming", "vpn_active",
                    "dns_servers", "proxy", "private_dns_mode", "private_dns_hostname_hash"));
            return;
        }
        ArrayList<String> transports = new ArrayList<>();
        addTransport(caps, NetworkCapabilities.TRANSPORT_WIFI, "WIFI", transports);
        addTransport(caps, NetworkCapabilities.TRANSPORT_CELLULAR, "CELLULAR", transports);
        addTransport(caps, NetworkCapabilities.TRANSPORT_ETHERNET, "ETHERNET", transports);
        addTransport(caps, NetworkCapabilities.TRANSPORT_BLUETOOTH, "BLUETOOTH", transports);
        addTransport(caps, NetworkCapabilities.TRANSPORT_VPN, "VPN", transports);
        if (Build.VERSION.SDK_INT >= 31) addTransport(caps, NetworkCapabilities.TRANSPORT_USB, "USB", transports);
        out.putStringArrayList("transports", transports);
        out.putBoolean("validated", caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED));
        out.putBoolean("metered", !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED));
        out.putBoolean("roaming", !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING));
        out.putBoolean("vpn_active", caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN));
        out.putBoolean("capability_internet", caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET));
        out.putBoolean("capability_not_restricted", caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED));
        out.putBoolean("capability_not_suspended", Build.VERSION.SDK_INT < 28 || caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED));
        out.putBoolean("capability_not_vpn", Build.VERSION.SDK_INT < 23 || caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN));
        ArrayList<String> dns = new ArrayList<>();
        for (InetAddress address : links.getDnsServers()) if (address.getHostAddress() != null) dns.add(address.getHostAddress());
        Collections.sort(dns); out.putStringArrayList("dns_servers", dns);
        boolean privateDns = links.isPrivateDnsActive();
        out.putString("private_dns_mode", !privateDns ? "off" : emptyToNull(links.getPrivateDnsServerName()) == null ? "opportunistic" : "hostname");
        out.putString("private_dns_hostname_hash", !privateDns ? "off" : links.getPrivateDnsServerName() == null ? null : hash(links.getPrivateDnsServerName()));
        ProxyInfo proxy = links.getHttpProxy();
        if (proxy == null || (proxy.getHost() == null && proxy.getPacFileUrl() == null)) out.putString("proxy", "DIRECT");
        else {
            Bundle p = new Bundle(); p.putString("host", proxy.getHost()); p.putInt("port", proxy.getPort());
            p.putString("pac_url", proxy.getPacFileUrl() == null ? null : proxy.getPacFileUrl().toString());
            out.putBundle("proxy", p);
        }
    }

    private static void addTransport(NetworkCapabilities caps, int id, String name, ArrayList<String> out) {
        if (caps.hasTransport(id)) out.add(name);
    }

    /**
     * Cleartext/network-policy fields, named so the identical fields read
     * on the host can be diffed one-to-one. Every value is read in the
     * guest process through the guest-visible service path (the same
     * Binder proxy Cronet hits); no host value is copied in. A denied or
     * missing getter is recorded as a {@code *_state} token plus an
     * {@code api_unavailable} entry instead of a fabricated default.
     */
    private static void cleartext(Context context, Bundle out, ArrayList<String> unavailable) {
        try {
            out.putBoolean("cleartext_permitted", NetworkSecurityPolicy.getInstance()
                    .isCleartextTrafficPermitted(context.getPackageName()));
            out.putString("cleartext_policy_source", "NetworkSecurityPolicy.isCleartextTrafficPermitted(packageName)");
        } catch (Throwable error) { unavailable.add("cleartext_permitted"); }
        try {
            out.putBoolean("cleartext_permitted_default", NetworkSecurityPolicy.getInstance()
                    .isCleartextTrafficPermitted());
        } catch (Throwable error) { unavailable.add("cleartext_permitted_default"); }
        // The per-UID cleartext policy getter Cronet reads at network init,
        // plus the sibling netpolicy UID policy, both for the guest's own
        // (host) uid exactly as guest code would query them.
        readIntPolicyGetter(out, unavailable, "uid_cleartext_network_policy",
                "network_management", "getUidCleartextNetworkPolicy");
        readIntPolicyGetter(out, unavailable, "uid_network_policy",
                "netpolicy", "getUidPolicy");
    }

    private static void readIntPolicyGetter(Bundle out, ArrayList<String> unavailable,
                                            String field, String serviceName,
                                            String methodName) {
        out.putString(field + "_source", serviceName + "." + methodName + "(myUid)");
        try {
            android.os.IBinder binder = black.android.os.BRServiceManager.get().getService(serviceName);
            if (binder == null) {
                out.putString(field + "_state", "service_unavailable");
                unavailable.add(field);
                return;
            }
            // asInterface on the guest-visible binder returns the guest
            // proxy when one is installed, so this reads exactly what
            // guest network code (e.g. Cronet) would observe.
            Object service = "network_management".equals(serviceName)
                    ? black.android.os.BRINetworkManagementServiceStub.get().asInterface(binder)
                    : black.android.net.BRINetworkPolicyManagerStub.get().asInterface(binder);
            if (service == null) {
                out.putString(field + "_state", "service_unavailable");
                unavailable.add(field);
                return;
            }
            Object value = service.getClass()
                    .getMethod(methodName, int.class)
                    .invoke(service, Process.myUid());
            if (value instanceof Number) {
                out.putInt(field, ((Number) value).intValue());
                out.putString(field + "_state", "value");
            } else {
                out.putString(field + "_state", "unexpected_type");
                unavailable.add(field);
            }
        } catch (Throwable error) {
            Throwable cause = error instanceof java.lang.reflect.InvocationTargetException
                    && ((java.lang.reflect.InvocationTargetException) error).getCause() != null
                    ? ((java.lang.reflect.InvocationTargetException) error).getCause() : error;
            out.putString(field + "_state", cause instanceof SecurityException
                    ? "security_exception"
                    : "error_" + cause.getClass().getSimpleName());
            unavailable.add(field);
        }
    }

    private static void traces(Context context, Bundle out, ArrayList<String> unavailable) {
        String data = context.getDataDir() == null ? null : context.getDataDir().getAbsolutePath();
        String files = context.getFilesDir() == null ? null : context.getFilesDir().getAbsolutePath();
        String external = context.getExternalFilesDir(null) == null ? null : context.getExternalFilesDir(null).getAbsolutePath();
        String processName = null;
        try { processName = android.app.Application.getProcessName(); } catch (Throwable ignored) {}
        if (processName == null || processName.isEmpty()) processName = "pid:" + Process.myPid();
        out.putString("guest_process_name", processName);
        Bundle shape = new Bundle(); shape.putString("data_dir", data); shape.putString("files_dir", files);
        shape.putString("external_files_dir", external); shape.putBoolean("data_exists", data != null && new java.io.File(data).exists());
        shape.putBoolean("files_exists", files != null && new java.io.File(files).exists()); out.putBundle("guest_data_dir_shape", shape);
        ArrayList<String> paths = new ArrayList<>(); if (data != null) paths.add(data); if (files != null) paths.add(files); if (external != null) paths.add(external);
        Bundle trace = new Bundle(); trace.putInt("pid", Process.myPid()); trace.putString("process_name", out.getString("guest_process_name")); trace.putStringArrayList("paths", paths);
        trace.putBoolean("blackbox_path_visible", contains(paths, "blackbox")); trace.putBoolean("data_space_path_visible", contains(paths, "data-spaces"));
        out.putBundle("container_trace", trace); if (paths.isEmpty()) unavailable.add("container_trace");
    }

    private static boolean contains(List<String> values, String needle) { for (String value : values) if (value.toLowerCase().contains(needle)) return true; return false; }

    private static Bundle endpoint(String endpoint) {
        Bundle out = new Bundle();
        try {
            URL url = new URL(endpoint);
            out.putString("endpoint_id", url.getHost());
            if (!"https".equalsIgnoreCase(url.getProtocol()) || url.getHost().isEmpty() || url.getUserInfo() != null) throw new IllegalArgumentException("endpoint_must_be_https");
            long started = android.os.SystemClock.elapsedRealtime();
            InetAddress[] addresses = InetAddress.getAllByName(url.getHost());
            ArrayList<String> answers = new ArrayList<>(); for (InetAddress address : addresses) answers.add(address.getHostAddress());
            out.putStringArrayList("dns_answers", answers); out.putLong("dns_ms", android.os.SystemClock.elapsedRealtime() - started);
            int port = url.getPort() > 0 ? url.getPort() : 443;
            Socket raw = new Socket(); long tcp = android.os.SystemClock.elapsedRealtime();
            raw.connect(new InetSocketAddress(addresses[0], port), 2000);
            raw.setSoTimeout(3000);
            out.putLong("tcp_connect_ms", android.os.SystemClock.elapsedRealtime() - tcp);
            SSLSocket socket = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault()).createSocket(raw, url.getHost(), port, true);
            SSLParameters parameters = socket.getSSLParameters(); parameters.setEndpointIdentificationAlgorithm("HTTPS"); parameters.setServerNames(Collections.singletonList(new SNIHostName(url.getHost()))); socket.setSSLParameters(parameters);
            long tls = android.os.SystemClock.elapsedRealtime(); socket.startHandshake(); out.putLong("tls_handshake_ms", android.os.SystemClock.elapsedRealtime() - tls);
            SSLSession session = socket.getSession(); out.putString("tls_version", session.getProtocol()); out.putString("tls_cipher", session.getCipherSuite());
            try { out.putString("cert_sha256", hashBytes(session.getPeerCertificates()[0].getEncoded())); } catch (Throwable ignored) {}
            long https = android.os.SystemClock.elapsedRealtime(); String path = url.getFile().isEmpty() ? "/" : url.getFile();
            OutputStream output = socket.getOutputStream(); output.write(("GET " + path + " HTTP/1.1\r\nHost: " + url.getHost() + "\r\nConnection: close\r\nAccept: */*\r\n\r\n").getBytes("US-ASCII")); output.flush();
            BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), "ISO-8859-1")); String status = reader.readLine();
            out.putLong("https_ttfb_ms", android.os.SystemClock.elapsedRealtime() - https); out.putLong("https_total_ms", android.os.SystemClock.elapsedRealtime() - https);
            if (status != null) { String[] parts = status.split(" "); if (parts.length > 1) out.putInt("http_status", Integer.parseInt(parts[1])); }
            out.putString("server_observed_ip_reason", "endpoint_echo_not_available_from_origin"); out.putString("error", null);
            out.putLong("total_ms", android.os.SystemClock.elapsedRealtime() - started); socket.close();
        } catch (Throwable error) { out.putString("error", error.getClass().getSimpleName()); out.putString("server_observed_ip_reason", "not_reached_or_endpoint_echo_unavailable"); }
        return out;
    }

    private static String emptyToNull(String value) { return value == null || value.isEmpty() ? null : value; }
    private static String hash(String value) { try { return hashBytes(value.getBytes("UTF-8")).substring(0, 16); } catch (Throwable ignored) { return null; } }
    private static String hashBytes(byte[] bytes) throws Exception { byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes); StringBuilder out = new StringBuilder(); for (byte value : digest) out.append(String.format("%02x", value)); return out.toString(); }
    private static ArrayList<String> unique(ArrayList<String> values) { return new ArrayList<>(new java.util.LinkedHashSet<>(values)); }
}
