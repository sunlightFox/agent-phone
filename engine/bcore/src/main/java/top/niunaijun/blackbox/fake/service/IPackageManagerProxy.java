package top.niunaijun.blackbox.fake.service;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.util.Log;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.lang.reflect.Parameter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import black.android.app.BRActivityThread;
import black.android.app.BRContextImpl;
import black.android.app.ContextImpl;
import black.android.content.pm.BRPackageManager;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.core.env.AppSystemEnv;
import top.niunaijun.blackbox.fake.FakeCore;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;
import top.niunaijun.blackbox.fake.service.base.PkgMethodProxy;
import top.niunaijun.blackbox.fake.service.base.ValueMethodProxy;
import top.niunaijun.blackbox.utils.MethodParameterUtils;
import top.niunaijun.blackbox.utils.Reflector;
import top.niunaijun.blackbox.utils.Slog;
import top.niunaijun.blackbox.utils.compat.BuildCompat;
import top.niunaijun.blackbox.utils.compat.ParceledListSliceCompat;


public class IPackageManagerProxy extends BinderInvocationStub {
    public static final String TAG = "PackageManagerStub";

    public IPackageManagerProxy() {
        super(BRActivityThread.get().sPackageManager().asBinder());
    }

    @Override
    protected Object getWho() {
        return BRActivityThread.get().sPackageManager();
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        BRActivityThread.get()._set_sPackageManager(proxyInvocation);
        replaceSystemService("package");
        Object systemContext = BRActivityThread.get(BlackBoxCore.mainThread()).getSystemContext();
        BRContextImpl.get(systemContext).getPackageManager();
        PackageManager packageManager = BRContextImpl.get(systemContext).mPackageManager();
        if (packageManager != null) {
            BRPackageManager.get().disableApplicationInfoCache();
            try {
                Reflector.on("android.app.ApplicationPackageManager")
                        .field("mPM")
                        .set(packageManager, proxyInvocation);
            } catch (Exception e) {
                e.printStackTrace();
            }
        }
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    // ---- Real-signal passthrough helpers (net lane) ----
    // Guest-visible package/permission answers must be real platform values:
    // system packages come from the real PackageManager (subject to the host
    // <queries> visibility), and a guest permission is granted only when the
    // guest declares it AND the host UID actually holds it. Nothing here
    // fabricates a package, installer, or grant.

    private static final long CACHE_TTL_MS = 60_000L;
    private static final long HOST_GRANT_TTL_MS = 5_000L;
    private static Set<String> sSystemPackages;
    private static long sSystemPackagesAt;
    private static final Map<String, Set<String>> sGuestDeclared = new HashMap<>();
    private static final Map<String, Boolean> sGuestInstalled = new HashMap<>();
    private static final Map<String, int[]> sHostGrant = new HashMap<>(); // perm -> [result, atMs>>10]

    /** Identifier-provider packages whose real info may pass through if installed. */
    private static final Set<String> IDENTIFIER_PROVIDER_PACKAGES = new HashSet<>(Arrays.asList(
            "com.google.android.gms", "com.android.vending", "com.android.creator",
            "com.mdid.msa", "com.samsung.android.deviceidservice",
            "com.coolpad.deviceidsupport", "com.heytap.openid",
            "com.huawei.hwid", "com.huawei.hwid.tv", "com.huawei.hms",
            "com.asus.msa.SupplementaryDID", "com.zui.deviceidservice",
            "com.qiku.id", "com.miui.securitycenter", "com.vivo.vms"));

    static Object invokeReal(Object who, Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(who, args);
        } catch (InvocationTargetException e) {
            throw e.getCause() != null ? e.getCause() : e;
        }
    }

    private static Object invokeRealByName(Object who, String name, Class<?>[] types, Object[] args)
            throws Throwable {
        Method method = who.getClass().getMethod(name, types);
        return invokeReal(who, method, args);
    }

    @SuppressWarnings("unchecked")
    private static <T> List<T> sliceToList(Object slice) {
        if (slice == null) return new ArrayList<>();
        if (slice instanceof List) return (List<T>) slice;
        try {
            Object list = slice.getClass().getMethod("getList").invoke(slice);
            return list instanceof List ? (List<T>) list : new ArrayList<>();
        } catch (Throwable t) {
            return new ArrayList<>();
        }
    }

    private static boolean isSystemApp(ApplicationInfo info) {
        return info != null && (info.flags
                & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0;
    }

    /** Real system packages visible to the host, cached briefly. */
    private static synchronized Set<String> systemPackages(Object who) {
        long now = System.currentTimeMillis();
        if (sSystemPackages != null && now - sSystemPackagesAt < CACHE_TTL_MS) {
            return sSystemPackages;
        }
        Set<String> result = new HashSet<>();
        try {
            Object slice;
            try {
                slice = invokeRealByName(who, "getInstalledApplications",
                        new Class<?>[]{long.class, int.class},
                        new Object[]{(long) PackageManager.MATCH_SYSTEM_ONLY, 0});
            } catch (NoSuchMethodException e) {
                slice = invokeRealByName(who, "getInstalledApplications",
                        new Class<?>[]{int.class, int.class},
                        new Object[]{PackageManager.MATCH_SYSTEM_ONLY, 0});
            }
            for (ApplicationInfo info : IPackageManagerProxy.<ApplicationInfo>sliceToList(slice)) {
                if (info != null && info.packageName != null) result.add(info.packageName);
            }
        } catch (Throwable t) {
            Slog.w(TAG, "systemPackages real query failed: " + t);
            return sSystemPackages != null ? sSystemPackages : result;
        }
        sSystemPackages = result;
        sSystemPackagesAt = now;
        return result;
    }

    /** May the guest see real host-side info for this package? */
    private static boolean mayPassThrough(Object who, String packageName) {
        if (packageName == null || packageName.equals(BlackBoxCore.getHostPkg())) return false;
        return AppSystemEnv.isOpenPackage(packageName)
                || IDENTIFIER_PROVIDER_PACKAGES.contains(packageName)
                || systemPackages(who).contains(packageName);
    }

    private static boolean isGuestPackage(String packageName) {
        if (packageName == null) return false;
        if (packageName.equals(BActivityThread.getAppPackageName())) return true;
        synchronized (sGuestInstalled) {
            Boolean cached = sGuestInstalled.get(packageName);
            if (cached != null) return cached;
            boolean installed = BlackBoxCore.get().isInstalled(packageName, BlackBoxCore.getUserId());
            sGuestInstalled.put(packageName, installed);
            return installed;
        }
    }

    private static Set<String> guestDeclaredPermissions(String packageName) {
        synchronized (sGuestDeclared) {
            Set<String> cached = sGuestDeclared.get(packageName);
            if (cached != null) return cached;
            Set<String> declared = new HashSet<>();
            PackageInfo info = BlackBoxCore.getBPackageManager().getPackageInfo(
                    packageName, PackageManager.GET_PERMISSIONS, BlackBoxCore.getUserId());
            if (info == null) {
                // Do not cache a transient lookup failure as "declares
                // nothing"; that would deny every permission for the process.
                return declared;
            }
            if (info.requestedPermissions != null) {
                declared.addAll(Arrays.asList(info.requestedPermissions));
            }
            sGuestDeclared.put(packageName, declared);
            return declared;
        }
    }

    /** Real grant state of the host UID for one permission (briefly cached). */
    private static int hostCheckPermission(Object who, String permission) {
        long now = System.currentTimeMillis();
        synchronized (sHostGrant) {
            int[] cached = sHostGrant.get(permission);
            if (cached != null && now - ((long) cached[1] << 10) < HOST_GRANT_TTL_MS) {
                return cached[0];
            }
        }
        int result = PackageManager.PERMISSION_DENIED;
        try {
            Object value = invokeRealByName(who, "checkPermission",
                    new Class<?>[]{String.class, String.class},
                    new Object[]{permission, BlackBoxCore.getHostPkg()});
            if (value instanceof Integer) result = (Integer) value;
        } catch (Throwable t) {
            Slog.w(TAG, "host checkPermission failed perm=" + permission + ": " + t);
        }
        synchronized (sHostGrant) {
            sHostGrant.put(permission, new int[]{result, (int) (now >> 10)});
        }
        return result;
    }

    /**
     * Converged permission answer: guest-declared AND host-held. The old code
     * blanket-granted audio/storage/notification and otherwise asked the real
     * PMS about the guest package (unknown to the host, so even INTERNET read
     * as denied while the network worked). Both directions were inconsistent
     * with the APIs the guest can actually use under the host UID.
     */
    private static int convergedCheckPermission(Object who, String permission, String packageName)
            throws Throwable {
        if (!isGuestPackage(packageName)) {
            Object value = invokeRealByName(who, "checkPermission",
                    new Class<?>[]{String.class, String.class},
                    new Object[]{permission, packageName});
            return value instanceof Integer ? (Integer) value : PackageManager.PERMISSION_DENIED;
        }
        if (!guestDeclaredPermissions(packageName).contains(permission)) {
            return PackageManager.PERMISSION_DENIED;
        }
        return hostCheckPermission(who, permission);
    }

    @Override
    protected void onBindMethod() {
        super.onBindMethod();
        addMethodHook(new ValueMethodProxy("addOnPermissionsChangeListener", 0));
        addMethodHook(new ValueMethodProxy("removeOnPermissionsChangeListener", 0));
        addMethodHook(new CheckPermission());
        addMethodHook(new ShouldShowRequestPermissionRationale());
        addMethodHook(new RequestPermissions());
        addMethodHook(new DisableIconLoading());
        addMethodHook(new SetSplashScreenTheme());
        addMethodHook(new XiaomiSecurityBypass());
    }

    @ProxyMethod("resolveIntent")
    public static class ResolveIntent extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Intent intent = (Intent) args[0];
            String resolvedType = (String) args[1];
            int flags = MethodParameterUtils.toInt(args[2]);
            ResolveInfo resolveInfo = BlackBoxCore.getBPackageManager().resolveIntent(intent, resolvedType, flags, BlackBoxCore.getUserId());
            if (resolveInfo != null) {
                return resolveInfo;
            }
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("resolveService")
    public static class ResolveService extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Intent intent = (Intent) args[0];
            String resolvedType = (String) args[1];
            int flags = MethodParameterUtils.toInt(args[2]);
            ResolveInfo resolveInfo = BlackBoxCore.getBPackageManager().resolveService(intent, flags, resolvedType, BlackBoxCore.getUserId());
            if (resolveInfo != null) {
                return resolveInfo;
            }
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("setComponentEnabledSetting")
    public static class SetComponentEnabledSetting extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return 0;
        }
    }

    @ProxyMethod("getPackageInfo")
    public static class GetPackageInfo extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String packageName = (String) args[0];
            int flags = MethodParameterUtils.toInt(args[1]);
            if (packageName != null && packageName.equals(BlackBoxCore.getHostPkg())) {
                // Guest code can observe the host stub component (e.g. a
                // child-process service connection name) and query its
                // package; that identity is the guest app itself.
                String guest = BActivityThread.getAppPackageName();
                if (guest == null || guest.equals(packageName)) return null;
                packageName = guest;
            }
            PackageInfo packageInfo = BlackBoxCore.getBPackageManager().getPackageInfo(packageName, flags, BlackBoxCore.getUserId());
            if (packageInfo != null) {
                // requestedPermissionsFlags follow the converged grant state
                // (guest-declared and host-held), never a blanket grant.
                if (packageInfo.requestedPermissions != null && packageInfo.requestedPermissionsFlags != null) {
                    for (int i = 0; i < packageInfo.requestedPermissions.length; i++) {
                        String perm = packageInfo.requestedPermissions[i];
                        if (perm == null) continue;
                        if (hostCheckPermission(who, perm) == PackageManager.PERMISSION_GRANTED) {
                            packageInfo.requestedPermissionsFlags[i] |= PackageInfo.REQUESTED_PERMISSION_GRANTED;
                        } else {
                            packageInfo.requestedPermissionsFlags[i] &= ~PackageInfo.REQUESTED_PERMISSION_GRANTED;
                        }
                    }
                }
                return packageInfo;
            }
            // Real system / identifier-provider packages pass through as the
            // platform reports them (e.g. Play only if really installed).
            if (mayPassThrough(who, packageName)) {
                return invokeReal(who, method, args);
            }
            return null;
        }
    }

    @ProxyMethod("getPackageUid")
    public static class GetPackageUid extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            MethodParameterUtils.replaceFirstAppPkg(args);
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("getProviderInfo")
    public static class GetProviderInfo extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            ComponentName componentName = (ComponentName) args[0];
            int flags = MethodParameterUtils.toInt(args[1]);
            ProviderInfo providerInfo = BlackBoxCore.getBPackageManager().getProviderInfo(componentName, flags, BlackBoxCore.getUserId());
            if (providerInfo != null)
                return providerInfo;
            if (mayPassThrough(who, componentName.getPackageName())) {
                return invokeReal(who, method, args);
            }
            return null;
        }
    }

    @ProxyMethod("getReceiverInfo")
    public static class GetReceiverInfo extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            ComponentName componentName = (ComponentName) args[0];
            int flags = MethodParameterUtils.toInt(args[1]);
            ActivityInfo receiverInfo = BlackBoxCore.getBPackageManager().getReceiverInfo(componentName, flags, BlackBoxCore.getUserId());
            if (receiverInfo != null)
                return receiverInfo;
            if (mayPassThrough(who, componentName.getPackageName())) {
                return invokeReal(who, method, args);
            }
            return null;
        }
    }

    @ProxyMethod("getActivityInfo")
    public static class GetActivityInfo extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            ComponentName componentName = (ComponentName) args[0];
            int flags = MethodParameterUtils.toInt(args[1]);
            ActivityInfo activityInfo = BlackBoxCore.getBPackageManager().getActivityInfo(componentName, flags, BlackBoxCore.getUserId());
            if (activityInfo != null)
                return activityInfo;
            if (mayPassThrough(who, componentName.getPackageName())) {
                return invokeReal(who, method, args);
            }
            return null;
        }
    }

    @ProxyMethod("getServiceInfo")
    public static class GetServiceInfo extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            ComponentName componentName = (ComponentName) args[0];
            int flags = MethodParameterUtils.toInt(args[1]);
            ServiceInfo serviceInfo = BlackBoxCore.getBPackageManager().getServiceInfo(componentName, flags, BlackBoxCore.getUserId());
            if (serviceInfo != null)
                return serviceInfo;
            if (mayPassThrough(who, componentName.getPackageName())) {
                return invokeReal(who, method, args);
            }
            return null;
        }
    }

    @ProxyMethod("getInstalledApplications")
    public static class GetInstalledApplications extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            int flags = MethodParameterUtils.toInt(args[0]);
            List<ApplicationInfo> guest = BlackBoxCore.getBPackageManager()
                    .getInstalledApplications(flags, BlackBoxCore.getUserId());
            List<ApplicationInfo> merged = mergeSystemApplications(who, method, args, guest);
            Slog.d(TAG, "SignalDiag getInstalledApplications guest=" + guest.size()
                    + " total=" + merged.size());
            return ParceledListSliceCompat.create(merged);
        }
    }

    @ProxyMethod("getInstalledPackages")
    public static class GetInstalledPackages extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            int flags = MethodParameterUtils.toInt(args[0]);
            List<PackageInfo> guest = BlackBoxCore.getBPackageManager()
                    .getInstalledPackages(flags, BlackBoxCore.getUserId());
            List<PackageInfo> merged = mergeSystemPackages(who, method, args, guest);
            Slog.d(TAG, "SignalDiag getInstalledPackages guest=" + guest.size()
                    + " total=" + merged.size());
            return ParceledListSliceCompat.create(merged);
        }
    }

    /**
     * Guest packages plus the real system packages visible to the host.
     * Returning only the handful of guest packages (the old behaviour) makes
     * the environment look empty next to a native install; returning every
     * host-visible user app would leak the user's app list beyond what the
     * guest's own <queries> would show natively. System packages are the
     * converged middle ground. The host package itself is excluded.
     */
    private static List<ApplicationInfo> mergeSystemApplications(
            Object who, Method method, Object[] args, List<ApplicationInfo> guest) {
        Map<String, ApplicationInfo> byPackage = new HashMap<>();
        for (ApplicationInfo info : guest) {
            if (info != null && info.packageName != null) byPackage.put(info.packageName, info);
        }
        try {
            List<ApplicationInfo> real = sliceToList(invokeReal(who, method, args));
            for (ApplicationInfo info : real) {
                if (info == null || info.packageName == null) continue;
                if (info.packageName.equals(BlackBoxCore.getHostPkg())) continue;
                if (!isSystemApp(info) && !IDENTIFIER_PROVIDER_PACKAGES.contains(info.packageName)) continue;
                byPackage.putIfAbsent(info.packageName, info);
            }
        } catch (Throwable t) {
            Slog.w(TAG, "mergeSystemApplications real query failed: " + t);
        }
        return new ArrayList<>(byPackage.values());
    }

    private static List<PackageInfo> mergeSystemPackages(
            Object who, Method method, Object[] args, List<PackageInfo> guest) {
        Map<String, PackageInfo> byPackage = new HashMap<>();
        for (PackageInfo info : guest) {
            if (info != null && info.packageName != null) byPackage.put(info.packageName, info);
        }
        try {
            List<PackageInfo> real = sliceToList(invokeReal(who, method, args));
            for (PackageInfo info : real) {
                if (info == null || info.packageName == null) continue;
                if (info.packageName.equals(BlackBoxCore.getHostPkg())) continue;
                if (!isSystemApp(info.applicationInfo)
                        && !IDENTIFIER_PROVIDER_PACKAGES.contains(info.packageName)) continue;
                byPackage.putIfAbsent(info.packageName, info);
            }
        } catch (Throwable t) {
            Slog.w(TAG, "mergeSystemPackages real query failed: " + t);
        }
        return new ArrayList<>(byPackage.values());
    }

    @ProxyMethod("getApplicationInfo")
    public static class GetApplicationInfo extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String packageName = (String) args[0];

            int flags = MethodParameterUtils.toInt(args[1]);

            if (packageName != null && packageName.equals(BlackBoxCore.getHostPkg())) {
                String guest = BActivityThread.getAppPackageName();
                if (guest != null && !guest.equals(packageName)) packageName = guest;
            }
            ApplicationInfo applicationInfo = BlackBoxCore.getBPackageManager().getApplicationInfo(packageName, flags, BlackBoxCore.getUserId());
            if (applicationInfo != null) {
                return applicationInfo;
            }
            if (mayPassThrough(who, packageName)) {
                return invokeReal(who, method, args);
            }
            return null;
        }
    }

    @ProxyMethod("queryContentProviders")
    public static class QueryContentProviders extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            int flags = MethodParameterUtils.toInt(args[2]);
            List<ProviderInfo> providers = BlackBoxCore.getBPackageManager().
                    queryContentProviders(BlackBoxCore.getAppProcessName(), BlackBoxCore.getBUid(), flags, BlackBoxCore.getUserId());
            return ParceledListSliceCompat.create(providers);
        }
    }

    @ProxyMethod("queryIntentReceivers")
    public static class QueryBroadcastReceivers extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Intent intent = MethodParameterUtils.getFirstParam(args, Intent.class);
            String type = MethodParameterUtils.getFirstParam(args, String.class);
            Integer flags = MethodParameterUtils.getFirstParam(args, Integer.class);
            List<ResolveInfo> resolves = BlackBoxCore.getBPackageManager().queryBroadcastReceivers(intent, flags, type, BActivityThread.getUserId());
            Slog.d(TAG, "queryIntentReceivers: " + resolves);

            
            if (BuildCompat.isN()) {
                return ParceledListSliceCompat.create(resolves);
            }

            
            return resolves;
        }
    }

    @ProxyMethod("resolveContentProvider")
    public static class ResolveContentProvider extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String authority = (String) args[0];
            int flags = MethodParameterUtils.toInt(args[1]);
            ProviderInfo providerInfo = BlackBoxCore.getBPackageManager().resolveContentProvider(authority, flags, BActivityThread.getUserId());
            if (providerInfo == null) {
                return method.invoke(who, args);
            }
            return providerInfo;
        }
    }

    @ProxyMethod("canRequestPackageInstalls")
    public static class CanRequestPackageInstalls extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            MethodParameterUtils.replaceFirstAppPkg(args);
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("getPackagesForUid")
    public static class GetPackagesForUid extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            int uid = (Integer) args[0];
            if (uid == BlackBoxCore.getHostUid()) {
                args[0] = BActivityThread.getBUid();
                uid = (int) args[0];
            }
            String[] packagesForUid = BlackBoxCore.getBPackageManager().getPackagesForUid(uid);
            if ((packagesForUid == null || packagesForUid.length == 0)
                    && uid != BActivityThread.getBUid()) {
                // System / other real UIDs answer from the platform.
                try {
                    Object real = invokeReal(who, method, new Object[]{uid});
                    if (real instanceof String[]) return real;
                } catch (Throwable ignored) {
                }
            }
            return packagesForUid;
        }
    }

    @ProxyMethod("getInstallerPackageName")
    public static class GetInstallerPackageName extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String packageName = (String) args[0];
            if (packageName != null && packageName.equals(BlackBoxCore.getHostPkg())) {
                return null;
            }
            try {
                // Real installer if this package is installed on the host
                // (system app, or the guest's native copy); the platform
                // returns null for a guest-only package, which is the
                // truthful "installer unknown". Never claim a store.
                Object real = invokeReal(who, method, args);
                Slog.d(TAG, "SignalDiag getInstallerPackageName pkg=" + packageName
                        + " installer=" + real);
                return real;
            } catch (Throwable t) {
                return null;
            }
        }
    }

    @ProxyMethod("getInstallSourceInfo")
    public static class GetInstallSourceInfo extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String packageName = (String) args[0];
            if (packageName == null || packageName.equals(BlackBoxCore.getHostPkg())) {
                return null;
            }
            try {
                return invokeReal(who, method, args);
            } catch (PackageManager.NameNotFoundException e) {
                // Guest-only package: source unknown, reported as such
                // instead of a fabricated store identity.
                try {
                    Class<?> clazz = Class.forName("android.content.pm.InstallSourceInfo");
                    java.lang.reflect.Constructor<?> ctor = clazz.getDeclaredConstructor(
                            String.class, String.class, String.class, int.class);
                    ctor.setAccessible(true);
                    return ctor.newInstance(null, null, null, 0);
                } catch (Throwable ignored) {
                    throw e;
                }
            }
        }
    }

    @ProxyMethod("getComponentEnabledSetting")
    public static class getComponentEnabledSetting extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            ComponentName componentName = (ComponentName) args[0];
            String packageName = componentName.getPackageName();
            ApplicationInfo applicationInfo = BlackBoxCore.getBPackageManager().getApplicationInfo(packageName,0, BActivityThread.getUserId());





            if(applicationInfo != null){
                return PackageManager.COMPONENT_ENABLED_STATE_DEFAULT;
            }
            if (mayPassThrough(who, componentName.getPackageName())) {
                return invokeReal(who, method, args);
            }
            throw new IllegalArgumentException();
        }
    }





    @ProxyMethod("checkPermission")
    public static class CheckPermission extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String permission = (String) args[0];
            String packageName = args.length > 1 ? (String) args[1] : BActivityThread.getAppPackageName();
            int result = convergedCheckPermission(who, permission, packageName);
            Slog.d(TAG, "SignalDiag checkPermission perm=" + permission
                    + " pkg=" + packageName + " result=" + result);
            return result;
        }
    }

    @ProxyMethod("checkSelfPermission")
    public static class CheckSelfPermission extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String permission = (String) args[0];
            String packageName = args.length > 1 && args[1] instanceof String
                    ? (String) args[1] : BActivityThread.getAppPackageName();
            return convergedCheckPermission(who, permission, packageName);
        }
    }

    @ProxyMethod("shouldShowRequestPermissionRationale")
    public static class ShouldShowRequestPermissionRationale extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Object[] realArgs = args.clone();
            if (realArgs.length > 1 && realArgs[1] instanceof String
                    && isGuestPackage((String) realArgs[1])) {
                // Rationale state belongs to the host UID that would be asked.
                realArgs[1] = BlackBoxCore.getHostPkg();
            }
            return invokeReal(who, method, realArgs);
        }
    }

    @ProxyMethod("requestPermissions")
    public static class RequestPermissions extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return invokeReal(who, method, args);
        }
    }

    @ProxyMethod("getDrawable")
    public static class DisableIconLoading extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return null;
        }
    }

    @ProxyMethod("setSplashScreenTheme")
    public static class SetSplashScreenTheme extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            
            
            
            String packageName = args.length > 0 ? (String) args[0] : "unknown";
            Slog.d(TAG, "SetSplashScreenTheme: Bypassing UID check for package: " + packageName);
            
            
            boolean isXiaomi = BuildCompat.isMIUI() || 
                              Build.MANUFACTURER.toLowerCase().contains("xiaomi") ||
                              Build.BRAND.toLowerCase().contains("xiaomi") ||
                              Build.DISPLAY.toLowerCase().contains("hyperos");
                              
            if (isXiaomi) {
                Slog.d(TAG, "SetSplashScreenTheme: Detected Xiaomi/HyperOS, using enhanced bypass");
                
                return null;
            }
            
            
            try {
                return method.invoke(who, args);
            } catch (SecurityException e) {
                Slog.w(TAG, "SetSplashScreenTheme: SecurityException caught, bypassing: " + e.getMessage());
                return null;
            } catch (Exception e) {
                
                if (e.getCause() instanceof SecurityException) {
                    Slog.w(TAG, "SetSplashScreenTheme: SecurityException (wrapped) caught, bypassing: " + e.getCause().getMessage());
                    return null;
                }
                throw e; 
            }
        }
    }

    
    public static class XiaomiSecurityBypass extends MethodHook {
        private static final String[] XIAOMI_SECURITY_METHODS = {
            "setApplicationEnabledSetting",
            "setComponentEnabledSetting", 
            "setInstallLocation",
            "setInstallerPackageName",
            "setPackageStoppedState",
            "setSystemAppState",
            "setApplicationCategoryHint",
            "setApplicationHiddenSettingAsUser",
            "setBlockUninstallForUser",
            "setDefaultBrowserPackageNameAsUser",
            "setDistractingPackageRestrictionsAsUser",
            "setPackagesSuspendedAsUser",
            "setUpdateAvailable",
            "setRequiredForSystemUser",
            "setSystemAppHiddenUntilInstalled",
            "setHarmfulAppWarningEnabled",
            "setKeepUninstalledPackages",
            "verifyIntentFilter",
            "verifyPendingInstall",
            "extendVerificationTimeout",
            "setDefaultHomeActivity",
            "resetApplicationPreferences",
            "clearApplicationProfileData",
            "clearApplicationUserData",
            "deleteApplicationCacheFiles",
            "deleteApplicationCacheFilesAsUser",
            "freeStorageAndNotify",
            "freeStorage",
            "movePackage",
            "movePackageToSd",
            "movePrimaryStorage"
        };

        @Override
        public boolean isEnable() {
            
            return BuildCompat.isMIUI() || 
                   Build.MANUFACTURER.toLowerCase().contains("xiaomi") ||
                   Build.BRAND.toLowerCase().contains("xiaomi") ||
                   Build.DISPLAY.toLowerCase().contains("hyperos");
        }

        @Override
        public String getMethodName() {
            return null; 
        }

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String methodName = method.getName();
            
            
            for (String securityMethod : XIAOMI_SECURITY_METHODS) {
                if (securityMethod.equals(methodName)) {
                    Slog.d(TAG, "XiaomiSecurityBypass: Intercepting " + methodName + " on Xiaomi/HyperOS");
                    
                    
                    if (method.getReturnType() == void.class) {
                        return null;
                    }
                    
                    else if (method.getReturnType() == boolean.class) {
                        return true;
                    }
                    
                    else if (method.getReturnType() == int.class) {
                        return 0;
                    }
                    
                    else {
                        return null;
                    }
                }
            }
            
            
            try {
                return method.invoke(who, args);
            } catch (SecurityException e) {
                Slog.w(TAG, "XiaomiSecurityBypass: SecurityException in " + methodName + ", bypassing: " + e.getMessage());
                
                if (method.getReturnType() == boolean.class) {
                    return false;
                } else if (method.getReturnType() == int.class) {
                    return -1;
                } else {
                    return null;
                }
            } catch (Exception e) {
                if (e.getCause() instanceof SecurityException) {
                    Slog.w(TAG, "XiaomiSecurityBypass: SecurityException (wrapped) in " + methodName + ", bypassing: " + e.getCause().getMessage());
                    if (method.getReturnType() == boolean.class) {
                        return false;
                    } else if (method.getReturnType() == int.class) {
                        return -1;
                    } else {
                        return null;
                    }
                }
                throw e;
            }
        }
    }
}
