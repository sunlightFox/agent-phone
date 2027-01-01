package top.niunaijun.blackbox.fake.service;

import android.Manifest;
import android.app.ActivityManager;
import android.app.IServiceConnection;
import android.content.ComponentName;
import android.content.Context;
import android.content.IIntentReceiver;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.content.pm.ResolveInfo;
import android.os.IBinder;
import android.os.IInterface;
import android.util.Log;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Objects;

import black.android.app.BRActivityManagerNative;
import black.android.app.BRActivityManagerOreo;
import black.android.app.BRLoadedApkReceiverDispatcher;
import black.android.app.BRLoadedApkReceiverDispatcherInnerReceiver;
import black.android.app.BRLoadedApkServiceDispatcher;
import black.android.app.BRLoadedApkServiceDispatcherInnerConnection;
import black.android.content.BRContentProviderNative;
import black.android.content.pm.BRUserInfo;
import black.android.util.BRSingleton;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.core.env.AppSystemEnv;
import top.niunaijun.blackbox.entity.AppConfig;
import top.niunaijun.blackbox.entity.am.RunningAppProcessInfo;
import top.niunaijun.blackbox.entity.am.RunningServiceInfo;
import top.niunaijun.blackbox.fake.delegate.ContentProviderDelegate;
import top.niunaijun.blackbox.fake.delegate.InnerReceiverDelegate;
import top.niunaijun.blackbox.fake.delegate.ExternalServiceConnectionDelegate;
import top.niunaijun.blackbox.fake.delegate.ServiceConnectionDelegate;
import top.niunaijun.blackbox.fake.frameworks.BActivityManager;
import top.niunaijun.blackbox.fake.frameworks.BPackageManager;
import top.niunaijun.blackbox.fake.hook.ClassInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;
import top.niunaijun.blackbox.fake.hook.ScanClass;
import top.niunaijun.blackbox.fake.service.base.PkgMethodProxy;
import top.niunaijun.blackbox.fake.service.context.providers.ContentProviderStub;
import top.niunaijun.blackbox.proxy.ProxyManifest;
import top.niunaijun.blackbox.proxy.record.ProxyBroadcastRecord;
import top.niunaijun.blackbox.proxy.record.ProxyPendingRecord;
import top.niunaijun.blackbox.utils.MethodParameterUtils;
import top.niunaijun.blackbox.utils.Reflector;
import top.niunaijun.blackbox.utils.compat.ActivityManagerCompat;
import top.niunaijun.blackbox.utils.compat.BuildCompat;
import top.niunaijun.blackbox.utils.compat.ParceledListSliceCompat;
import top.niunaijun.blackbox.utils.compat.TaskDescriptionCompat;
import top.niunaijun.blackbox.utils.Slog;

import static android.content.Context.RECEIVER_EXPORTED;
import static android.content.Context.RECEIVER_NOT_EXPORTED;
import static android.content.pm.PackageManager.GET_META_DATA;
import static android.content.pm.PackageManager.PERMISSION_GRANTED;


@ScanClass(ActivityManagerCommonProxy.class)
public class IActivityManagerProxy extends ClassInvocationStub {
    public static final String TAG = "ActivityManagerStub";

    @Override
    protected Object getWho() {
        Object iActivityManager = null;
        if (BuildCompat.isOreo()) {
            iActivityManager = BRActivityManagerOreo.get().IActivityManagerSingleton();
        } else if (BuildCompat.isL()) {
            iActivityManager = BRActivityManagerNative.get().gDefault();
        }
        return BRSingleton.get(iActivityManager).get();
    }

    @Override
    protected void inject(Object base, Object proxy) {
        Object iActivityManager = null;
        if (BuildCompat.isOreo()) {
            iActivityManager = BRActivityManagerOreo.get().IActivityManagerSingleton();
        } else if (BuildCompat.isL()) {
            iActivityManager = BRActivityManagerNative.get().gDefault();
        }
        BRSingleton.get(iActivityManager)._set_mInstance(proxy);
    }

    @Override
    public boolean isBadEnv() {
        return getProxyInvocation() != getWho();
    }

    @Override
    protected void onBindMethod() {
        super.onBindMethod();
        addMethodHook(new PkgMethodProxy("getAppStartMode"));
        addMethodHook(new PkgMethodProxy("setAppLockedVerifying"));
        addMethodHook(new PkgMethodProxy("reportJunkFromApp"));
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        try {
            return super.invoke(proxy, method, args);
        } catch (Throwable e) {
            Throwable cause = unwrap(e);
            if (cause instanceof SecurityException) {
                // Identity mismatches (guest component/uid presented under
                // the host uid) must not reach the guest: native guests
                // treat an unexpected SecurityException as fatal. Answer
                // with the platform's ordinary failure value for the
                // method's return type (bind* -> 0 "not bound", etc.).
                Slog.w(TAG, "ActivityManager invoke: absorbing SecurityException in "
                        + method.getName(), (SecurityException) cause);
                return safeDefault(method.getReturnType());
            }
            throw cause;
        }
    }

    static Throwable unwrap(Throwable e) {
        while (e instanceof java.lang.reflect.InvocationTargetException
                && e.getCause() != null) {
            e = e.getCause();
        }
        return e;
    }

    static Object safeDefault(Class<?> returnType) {
        if (returnType == boolean.class) return false;
        if (returnType == int.class) return 0;
        if (returnType == long.class) return 0L;
        if (returnType == float.class) return 0f;
        if (returnType == double.class) return 0d;
        if (returnType == short.class) return (short) 0;
        if (returnType == byte.class) return (byte) 0;
        if (returnType == char.class) return (char) 0;
        return null;
    }

    @ProxyMethod("getContentProvider")
    public static class GetContentProvider extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            int authIndex = getAuthIndex();
            Object auth = args[authIndex];
            Object content = null;

            if (auth instanceof String) {
                if (ProxyManifest.isProxy((String) auth)) {
                    return method.invoke(who, args);
                }

                if (BuildCompat.isQ()) {
                    args[1] = BlackBoxCore.getHostPkg();
                }

                if (auth.equals("settings")
                        || auth.equals("media")
                        || auth.equals("telephony")
                        || ((String) auth).contains("com.google.android.gms")
                        || ((String) auth).contains("com.android.vending")
                        || ((String) auth).contains("com.google.android.gsf")
                        || auth.equals("com.google.android.gms.chimera")
                        || auth.equals("com.huawei.android.launcher.settings")
                        || auth.equals("com.hihonor.android.launcher.settings")) {
                    content = method.invoke(who, args);
                    ContentProviderDelegate.update(content, (String) auth);
                    return content;
                } else {
                    

                    ProviderInfo providerInfo = BlackBoxCore.getBPackageManager()
                            .resolveContentProvider(
                                    (String) auth, GET_META_DATA, BActivityThread.getUserId());
                    if (providerInfo == null) {
                        
                        return null;
                    }

                    
                    IBinder providerBinder = null;
                    if (BActivityThread.getAppPid() != -1) {
                        AppConfig appConfig = BlackBoxCore.getBActivityManager()
                                .initProcess(
                                        providerInfo.packageName,
                                        providerInfo.processName,
                                        BActivityThread.getUserId());
                        if (appConfig.bpid != BActivityThread.getAppPid()) {
                            providerBinder = BlackBoxCore.getBActivityManager()
                                    .acquireContentProviderClient(providerInfo);
                        }
                        args[authIndex] = ProxyManifest.getProxyAuthorities(appConfig.bpid);
                        args[getUserIndex()] = BlackBoxCore.getHostUserId();
                    }
                    if (providerBinder == null)
                        return null;

                    content = method.invoke(who, args);
                    Reflector.with(content).field("info").set(providerInfo);
                    Reflector.with(content)
                            .field("provider")
                            .set(
                                    new ContentProviderStub()
                                            .wrapper(
                                                    BRContentProviderNative.get().asInterface(providerBinder),
                                                    providerInfo.packageName));
                }

                return content;
            }
            return method.invoke(who, args);
        }

        protected int getAuthIndex() {
            
            if (BuildCompat.isQ()) {
                return 2;
            } else {
                return 1;
            }
        }

        protected int getUserIndex() {
            return getAuthIndex() + 1;
        }
    }

    @ProxyMethod("startService")
    public static class StartService extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Intent intent = (Intent) args[1];
            String resolvedType = (String) args[2];
            ResolveInfo resolveInfo = BlackBoxCore.getBPackageManager().resolveService(intent, 0, resolvedType, BActivityThread.getUserId());
            if (resolveInfo == null) {
                String targetPkg = intent == null ? null
                        : intent.getComponent() != null
                                ? intent.getComponent().getPackageName()
                                : intent.getPackage();
                if (BindServicePolicy.isGuestOwned(targetPkg,
                        BActivityThread.getAppPackageName(), false)) {
                    // Original call would present the guest's non-exported
                    // component under the host uid -> SecurityException.
                    top.niunaijun.blackbox.EngineDiag.log("compat",
                            "stage=start_service_absorbed target=" + targetPkg);
                    return null;
                }
                return method.invoke(who, args);
            }

            int requireForegroundIndex = getRequireForeground();
            boolean requireForeground = false;
            if (requireForegroundIndex != -1) {
                requireForeground = (boolean) args[requireForegroundIndex];
            }
            return BlackBoxCore.getBActivityManager().startService(intent, resolvedType, requireForeground, BActivityThread.getUserId());
        }

        public int getRequireForeground() {
            if (BuildCompat.isOreo()) {
                return 3;
            }
            return -1;
        }
    }

    @ProxyMethod("stopService")
    public static class StopService extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            try {
                Intent intent = (Intent) args[1];
                String resolvedType = (String) args[2];
                
                                        
                        if (intent != null && intent.getComponent() != null) {
                            String servicePackage = intent.getComponent().getPackageName();
                            String currentPackage = BActivityThread.getAppPackageName();

                            
                            if (!servicePackage.equals(currentPackage)) {
                                Slog.w(TAG, "StopService: Attempting to stop service from different package: " +
                                        servicePackage + " (current: " + currentPackage + "), returning false");
                                return false;
                            }
                        }
                
                return BlackBoxCore.getBActivityManager().stopService(intent, resolvedType, BActivityThread.getUserId());
            } catch (SecurityException e) {
                Slog.w(TAG, "StopService: SecurityException caught, returning false", e);
                return false;
            } catch (Exception e) {
                Slog.e(TAG, "StopService: Error stopping service", e);
                return false;
            }
        }
    }

    @ProxyMethod("stopServiceToken")
    public static class StopServiceToken extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            try {
                ComponentName componentName = (ComponentName) args[0];
                IBinder token = (IBinder) args[1];
                
                                        
                        if (componentName != null) {
                            String servicePackage = componentName.getPackageName();
                            String currentPackage = BActivityThread.getAppPackageName();

                            
                            if (!servicePackage.equals(currentPackage)) {
                                Slog.w(TAG, "StopServiceToken: Attempting to stop service from different package: " +
                                        servicePackage + " (current: " + currentPackage + "), returning true");
                                return true;
                            }
                        }
                
                BlackBoxCore.getBActivityManager().stopServiceToken(componentName, token, BActivityThread.getUserId());
                return true;
            } catch (SecurityException e) {
                Slog.w(TAG, "StopServiceToken: SecurityException caught, returning true", e);
                return true;
            } catch (Exception e) {
                Slog.e(TAG, "StopServiceToken: Error stopping service token", e);
                return true;
            }
        }
    }

    @ProxyMethod("setActivityLocusContext")
    public static class SetActivityLocusContext extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            try {
                                        
                        if (args != null && args.length >= 2) {
                            String targetPackage = (String) args[1];
                            String currentPackage = BActivityThread.getAppPackageName();

                            
                            if (targetPackage != null && !targetPackage.equals(currentPackage)) {
                                Slog.w(TAG, "SetActivityLocusContext: Attempting to set locus context for different package: " +
                                        targetPackage + " (current: " + currentPackage + "), returning success");
                                return null; 
                            }
                        }
                
                
                return method.invoke(who, args);
            } catch (SecurityException e) {
                Slog.w(TAG, "SetActivityLocusContext: SecurityException caught, returning success", e);
                return null; 
            } catch (Exception e) {
                Slog.e(TAG, "SetActivityLocusContext: Error setting locus context", e);
                return null; 
            }
        }
    }

    private static final java.util.Map<String, Boolean> sSystemPackageCache =
            new java.util.HashMap<>();

    /** Real platform placement of a package, via the (proxied) package
     *  manager: guest-installed packages answer from the virtual PM,
     *  system packages pass through with their real flags. Cached. */
    private static boolean isRealSystemPackage(String pkg) {
        if (pkg == null) return false;
        synchronized (sSystemPackageCache) {
            Boolean cached = sSystemPackageCache.get(pkg);
            if (cached != null) return cached;
        }
        boolean system = false;
        try {
            ApplicationInfo info = BlackBoxCore.getContext().getPackageManager()
                    .getApplicationInfo(pkg, 0);
            system = info != null && (info.flags
                    & (ApplicationInfo.FLAG_SYSTEM
                    | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0;
        } catch (Throwable ignored) {
            // Unknown placement: keep the previous passthrough behaviour.
        }
        synchronized (sSystemPackageCache) {
            sSystemPackageCache.put(pkg, system);
        }
        return system;
    }

    public static Object BindServiceCommon(Object who, Method method, Object[] args,int callingPackageIndex) throws Throwable {
        return BindServiceCommon(who, method, args, callingPackageIndex, -1);
    }

    public static Object BindServiceCommon(Object who, Method method, Object[] args,int callingPackageIndex,int instanceNameIndex) throws Throwable {
        Intent intent = args != null && args.length > 2 ? (Intent) args[2] : null;
        if (intent == null) {
            return BindServicePolicy.ABSORBED_RESULT;
        }
        String resolvedType = (String) args[3];
        IServiceConnection connection = (IServiceConnection) args[4];
        String targetPkg = intent.getComponent() != null
                ? intent.getComponent().getPackageName() : intent.getPackage();
        String guestPkg = BActivityThread.getAppPackageName();
        boolean systemInvoked = false;
        boolean resolvedInGuest = false;
        try {
            int userId = intent.getIntExtra("_B_|_UserId", -1);
            userId = userId == -1 ? BActivityThread.getUserId() : userId;
            ResolveInfo resolveInfo = BlackBoxCore.getBPackageManager()
                    .resolveService(intent, 0, resolvedType, userId);
            resolvedInGuest = resolveInfo != null;
            boolean openPackage = AppSystemEnv.isOpenPackage(intent.getComponent());
            Intent proxyIntent = null;
            if (resolvedInGuest || openPackage) {
                proxyIntent = BlackBoxCore.getBActivityManager().bindService(intent,
                        connection == null ? null : connection.asBinder(),
                        resolvedType,
                        userId);
            }
            String proxyPkg = proxyIntent != null && proxyIntent.getComponent() != null
                    ? proxyIntent.getComponent().getPackageName() : null;
            boolean explicitComponent = intent.getComponent() != null;
            boolean targetSystemPackage = explicitComponent && !resolvedInGuest
                    && !openPackage && isRealSystemPackage(targetPkg);
            BindServicePolicy.Decision decision = BindServicePolicy.decide(
                    targetPkg, guestPkg, BlackBoxCore.getHostPkg(),
                    resolvedInGuest, openPackage, proxyPkg,
                    explicitComponent, targetSystemPackage);
            if (decision == BindServicePolicy.Decision.ABSORB
                    && targetSystemPackage) {
                top.niunaijun.blackbox.EngineDiag.log("compat",
                        "stage=bind_absorbed_system_broker target=" + targetPkg
                                + " component=" + intent.getComponent());
            }
            switch (decision) {
                case ABSORB:
                    // Guest-owned (incl. isolated/sandboxed child-process
                    // services) but no host stub could be produced, e.g.
                    // server frozen after HOME or resolve throttled. The
                    // original component must never reach the system under
                    // the host uid: that SecurityException is FATAL to
                    // native guests. Answer "not bound" locally.
                    top.niunaijun.blackbox.EngineDiag.log("compat",
                            "stage=bind_absorbed_no_stub target=" + targetPkg
                                    + " component=" + intent.getComponent()
                                    + " resolvedInGuest=" + resolvedInGuest
                                    + " process=" + BActivityThread.getAppProcessName());
                    if (targetSystemPackage && connection != null
                            && intent.getComponent() != null) {
                        // A platform broker that is not installed in the
                        // guest space can never connect. Answering plain
                        // "not bound" leaves broker clients that already
                        // saw the package present waiting on a connection
                        // callback that never arrives (first-run flows
                        // hang). Deliver the platform's standard
                        // null-binding callback instead so the client
                        // takes its service-unavailable degradation path,
                        // and report bound so the dispatcher stays alive
                        // to receive it.
                        try {
                            // Real IServiceConnection.connected gained a
                            // "dead" flag on newer platform versions; call
                            // whichever shape the runtime exposes.
                            try {
                                connection.getClass().getMethod("connected",
                                                ComponentName.class, IBinder.class, boolean.class)
                                        .invoke(connection, intent.getComponent(), null, false);
                            } catch (NoSuchMethodException e) {
                                connection.connected(intent.getComponent(), null);
                            }
                            top.niunaijun.blackbox.EngineDiag.log("compat",
                                    "stage=bind_absorbed_null_binding target=" + targetPkg
                                            + " component=" + intent.getComponent());
                            return 1;
                        } catch (Throwable t) {
                            Slog.w(TAG, "null-binding callback failed target="
                                    + targetPkg + ": " + t);
                        }
                    }
                    return BindServicePolicy.ABSORBED_RESULT;
                case PROXY_STUB:
                    if (connection != null) {
                        if (intent.getComponent() == null && resolveInfo != null) {
                            intent.setComponent(new ComponentName(
                                    resolveInfo.serviceInfo.packageName,
                                    resolveInfo.serviceInfo.name));
                        }
                        IServiceConnection proxy =
                                ServiceConnectionDelegate.createProxy(connection, intent);
                        args[4] = proxy;
                        WeakReference<?> weakReference = BRLoadedApkServiceDispatcherInnerConnection
                                .get(connection).mDispatcher();
                        if (weakReference != null) {
                            BRLoadedApkServiceDispatcher.get(weakReference.get())
                                    ._set_mConnection(proxy);
                        }
                    }
                    int flagsIndex = getFlagsIndex(args);
                    if (flagsIndex >= 0) {
                        int flags = MethodParameterUtils.toInt(args[flagsIndex]);
                        flags &= ~Context.BIND_EXTERNAL_SERVICE;
                        args[flagsIndex] = flags;
                    }
                    if (callingPackageIndex >= 0 && callingPackageIndex < args.length) {
                        args[callingPackageIndex] = BlackBoxCore.getHostPkg();
                    }
                    args[2] = proxyIntent;
                    if (instanceNameIndex >= 0 && instanceNameIndex < args.length) {
                        if (proxyIntent.getBooleanExtra("_B_|_isolated_", false)) {
                            // True isolated stub: keep an instance name so the
                            // system forks a dedicated isolated process, made
                            // unique per guest slot by the server extra.
                            String guestInstance = args[instanceNameIndex] == null
                                    ? null : String.valueOf(args[instanceNameIndex]);
                            args[instanceNameIndex] = BindServicePolicy.isolatedInstanceName(
                                    proxyIntent.getStringExtra("_B_|_isolated_instance_"),
                                    guestInstance);
                            top.niunaijun.blackbox.EngineDiag.log("compat",
                                    "stage=bind_isolated_instance instance="
                                            + args[instanceNameIndex]
                                            + " component=" + intent.getComponent());
                        } else if (args[instanceNameIndex] != null) {
                            // Plain stub is not isolated; the system rejects an
                            // instance name for it.
                            top.niunaijun.blackbox.EngineDiag.log("compat",
                                    "stage=bind_instance_name_dropped instanceName="
                                            + args[instanceNameIndex] + " process="
                                            + BActivityThread.getAppProcessName());
                            args[instanceNameIndex] = null;
                        }
                    }
                    systemInvoked = true;
                    return method.invoke(who, args);
                default: // PASSTHROUGH_ORIGINAL: host/open/external/implicit
                    // Present the host package as caller: this process
                    // runs under the host uid, and uid/package validators
                    // reject the guest package as unknown, leaving
                    // callers awaiting the connection hung.
                    if (callingPackageIndex >= 0
                            && callingPackageIndex < args.length
                            && args[callingPackageIndex] instanceof String) {
                        args[callingPackageIndex] =
                                BindServicePolicy.presentCallingPackage(
                                        (String) args[callingPackageIndex],
                                        guestPkg,
                                        BlackBoxCore.getHostPkg());
                    }
                    rewriteGuestPackageExtras(intent, guestPkg,
                            BlackBoxCore.getHostPkg());
                    // Bind-intent absorption is not enough for broker
                    // services: the client package is also carried in
                    // the first request parcelable, built by the guest
                    // client library after bind. Wrap the connection
                    // so the delivered service binder absorbs identity
                    // at transaction level (ExternalBinderIdentity).
                    if (connection != null && guestPkg != null
                            && !guestPkg.equals(BlackBoxCore.getHostPkg())) {
                        IServiceConnection externalProxy =
                                ExternalServiceConnectionDelegate.createProxy(
                                        connection, guestPkg,
                                        BlackBoxCore.getHostPkg());
                        if (externalProxy != connection) {
                            args[4] = externalProxy;
                            try {
                                WeakReference<?> weakReference =
                                        BRLoadedApkServiceDispatcherInnerConnection
                                                .get(connection).mDispatcher();
                                if (weakReference != null) {
                                    BRLoadedApkServiceDispatcher
                                            .get(weakReference.get())
                                            ._set_mConnection(externalProxy);
                                }
                            } catch (Throwable ignored) {
                                // Unbind mapping below still resolves the
                                // wrapper from the original connection.
                            }
                            top.niunaijun.blackbox.EngineDiag.log("compat",
                                    "stage=external_bind_wrapped target="
                                            + targetPkg);
                        }
                    }
                    systemInvoked = true;
                    return method.invoke(who, args);
            }
        } catch (Throwable e) {
            Throwable cause = unwrap(e);
            if (cause instanceof SecurityException) {
                Slog.w(TAG, "BindServiceCommon: absorbing SecurityException target="
                        + targetPkg, (SecurityException) cause);
                top.niunaijun.blackbox.EngineDiag.log("compat",
                        "stage=bind_absorbed_security target=" + targetPkg
                                + " component=" + intent.getComponent());
                return BindServicePolicy.ABSORBED_RESULT;
            }
            if (!systemInvoked
                    && !BindServicePolicy.isGuestOwned(targetPkg, guestPkg, resolvedInGuest)) {
                // Proxy machinery failed before any system call for a
                // genuinely external target: one original attempt is safe.
                // Guest-owned targets never fall back to the original call.
                Slog.e(TAG, "BindServiceCommon: proxy failed, passthrough target="
                        + targetPkg, cause);
                try {
                    return method.invoke(who, args);
                } catch (Throwable retryError) {
                    if (unwrap(retryError) instanceof SecurityException) {
                        return BindServicePolicy.ABSORBED_RESULT;
                    }
                    throw unwrap(retryError);
                }
            }
            if (BindServicePolicy.isGuestOwned(targetPkg, guestPkg, resolvedInGuest)) {
                Slog.e(TAG, "BindServiceCommon: absorbing failure for guest-owned target="
                        + targetPkg, cause);
                return BindServicePolicy.ABSORBED_RESULT;
            }
            throw cause;
        }
    }

    /**
     * External service brokers often read the client package from intent
     * extras as well as the calling-package argument; rewrite string
     * extras that exactly name the guest package to the host package so
     * both present the identity that matches the calling uid.
     */
    private static void rewriteGuestPackageExtras(Intent intent,
                                                  String guestPkg,
                                                  String hostPkg) {
        if (intent == null || guestPkg == null || hostPkg == null
                || guestPkg.equals(hostPkg)) {
            return;
        }
        try {
            android.os.Bundle extras = intent.getExtras();
            if (extras == null) return;
            for (String key : extras.keySet()) {
                Object value = extras.get(key);
                if (guestPkg.equals(value)) {
                    intent.putExtra(key, hostPkg);
                } else if (value != null) {
                    // Brokers commonly carry the client package inside a
                    // request parcelable extra rather than a plain string;
                    // rewrite exact guest-package string fields in place.
                    rewriteGuestPackageFields(value, guestPkg, hostPkg, 0,
                            java.util.Collections.newSetFromMap(
                                    new java.util.IdentityHashMap<>()));
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * Deep, generic identity absorption for bind intent extras: any
     * non-static String field whose value is exactly the guest package is
     * replaced with the host package, recursing into nested bundles,
     * arrays, collections and plain extra objects. Only exact matches are
     * touched, so unrelated payload data is preserved.
     */
    static void rewriteGuestPackageFields(Object value, String guestPkg,
                                          String hostPkg, int depth,
                                          java.util.Set<Object> seen) {
        if (value == null || depth > 4 || !seen.add(value)) return;
        try {
            if (value instanceof android.os.Bundle) {
                android.os.Bundle bundle = (android.os.Bundle) value;
                for (String key : bundle.keySet()) {
                    Object child = bundle.get(key);
                    if (guestPkg.equals(child)) {
                        bundle.putString(key, hostPkg);
                    } else {
                        rewriteGuestPackageFields(child, guestPkg, hostPkg,
                                depth + 1, seen);
                    }
                }
                return;
            }
            if (value instanceof Object[]) {
                Object[] array = (Object[]) value;
                for (int i = 0; i < array.length; i++) {
                    if (guestPkg.equals(array[i])) array[i] = hostPkg;
                    else rewriteGuestPackageFields(array[i], guestPkg, hostPkg,
                            depth + 1, seen);
                }
                return;
            }
            if (value instanceof java.util.Collection) {
                for (Object child : (java.util.Collection<?>) value) {
                    rewriteGuestPackageFields(child, guestPkg, hostPkg,
                            depth + 1, seen);
                }
                return;
            }
            Class<?> type = value.getClass();
            if (type.isPrimitive() || type.getName().startsWith("java.")
                    || type.getName().startsWith("android.os.")) {
                return;
            }
            for (Class<?> c = type; c != null && c != Object.class;
                 c = c.getSuperclass()) {
                for (java.lang.reflect.Field field : c.getDeclaredFields()) {
                    int mods = field.getModifiers();
                    if (java.lang.reflect.Modifier.isStatic(mods)
                            || java.lang.reflect.Modifier.isFinal(mods)) {
                        continue;
                    }
                    try {
                        field.setAccessible(true);
                        Object child = field.get(value);
                        if (field.getType() == String.class
                                && guestPkg.equals(child)) {
                            field.set(value, hostPkg);
                        } else if (child != null
                                && !field.getType().isPrimitive()) {
                            rewriteGuestPackageFields(child, guestPkg, hostPkg,
                                    depth + 1, seen);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static int getFlagsIndex(Object[] args) {
        
        for (int i = 5; i < args.length; i++) {
            Object arg = args[i];
            if (arg instanceof Integer || arg instanceof Long) {
                return i;
            }
        }
        return -1;
    }
    @ProxyMethod("bindService")
    public static class BindService extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return BindServiceCommon(who,method,args,6);
        }

        @Override
        protected boolean isEnable() {
            return BlackBoxCore.get().isBlackProcess() || BlackBoxCore.get().isServerProcess();
        }
    }

    
    @ProxyMethod("bindServiceInstance")
    public static class bindServiceInstance extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            // Instance name is kept when the server produced an isolated
            // stub, dropped for a plain stub (see BindServiceCommon).
            return BindServiceCommon(who,method,args,7,6);
        }

        @Override
        protected boolean isEnable() {
            return BlackBoxCore.get().isBlackProcess() || BlackBoxCore.get().isServerProcess();
        }
    }

    
    @ProxyMethod("bindIsolatedService")
    public static class BindIsolatedService extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return BindServiceCommon(who,method,args,7,6);
        }

        @Override
        protected boolean isEnable() {
            return BlackBoxCore.get().isBlackProcess() || BlackBoxCore.get().isServerProcess();
        }
    }

    @ProxyMethod("unbindService")
    public static class UnbindService extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            IServiceConnection iServiceConnection = (IServiceConnection) args[0];
            if (iServiceConnection == null) {
                return method.invoke(who, args);
            }
            BlackBoxCore.getBActivityManager().unbindService(iServiceConnection.asBinder(), BActivityThread.getUserId());
            ServiceConnectionDelegate delegate = ServiceConnectionDelegate.getDelegate(iServiceConnection.asBinder());
            if (delegate != null) {
                delegate.resetConnectedState();
                args[0] = delegate;
            } else {
                // External binds were registered with the system under
                // the identity-absorbing connection wrapper.
                ExternalServiceConnectionDelegate externalDelegate =
                        ExternalServiceConnectionDelegate.getDelegate(
                                iServiceConnection.asBinder());
                if (externalDelegate != null) {
                    args[0] = externalDelegate;
                }
            }
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("getRunningAppProcesses")
    public static class GetRunningAppProcesses extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            RunningAppProcessInfo runningAppProcesses = BActivityManager.get().getRunningAppProcesses(BActivityThread.getAppPackageName(), BActivityThread.getUserId());
            if (runningAppProcesses == null) {
                return new ArrayList<>();
            }
            return runningAppProcesses.mAppProcessInfoList;
        }
    }

    @ProxyMethod("getServices")
    public static class GetServices extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            RunningServiceInfo runningServices = BActivityManager.get().getRunningServices(BActivityThread.getAppPackageName(), BActivityThread.getUserId());
            if (runningServices == null) {
                return new ArrayList<>();
            }
            return runningServices.mRunningServiceInfoList;
        }
    }

    @ProxyMethod("getIntentSender")
    public static class GetIntentSender extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            int type = (int) args[0];
            Intent[] intents = (Intent[]) args[getIntentsIndex(args)];
            MethodParameterUtils.replaceFirstAppPkg(args);

            for (int i = 0; i < intents.length; i++) {
                Intent intent = intents[i];
                switch (type) {
                    case ActivityManagerCompat.INTENT_SENDER_ACTIVITY:
                        Intent shadow = new Intent();
                        shadow.setComponent(new ComponentName(BlackBoxCore.getHostPkg(), ProxyManifest.getProxyPendingActivity(BActivityThread.getAppPid())));
                        ProxyPendingRecord.saveStub(shadow, intent, BActivityThread.getUserId());
                        intents[i] = shadow;
                        break;
                }
            }
            IInterface invoke = (IInterface) method.invoke(who, args);
            if (invoke != null) {
                String[] packagesForUid = BPackageManager.get().getPackagesForUid(BActivityThread.getCallingBUid());
                if (packagesForUid.length < 1) {
                    packagesForUid = new String[]{BlackBoxCore.getHostPkg()};
                }
                BlackBoxCore.getBActivityManager().getIntentSender(invoke.asBinder(), packagesForUid[0], BActivityThread.getCallingBUid());
            }
            return invoke;
        }

        private int getIntentsIndex(Object[] args) {
            for (int i = 0; i < args.length; i++) {
                if (args[i] instanceof Intent[]) {
                    return i;
                }
            }
            if (BuildCompat.isR()) {
                return 6;
            } else {
                return 5;
            }
        }
    }

    @ProxyMethod("getPackageForIntentSender")
    public static class getPackageForIntentSender extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            IInterface invoke = (IInterface) args[0];
            return BlackBoxCore.getBActivityManager().getPackageForIntentSender(invoke.asBinder());
        }
    }

    @ProxyMethod("getUidForIntentSender")
    public static class getUidForIntentSender extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            IInterface invoke = (IInterface) args[0];
            return BlackBoxCore.getBActivityManager().getUidForIntentSender(invoke.asBinder());
        }
    }

    @ProxyMethod("getIntentSenderWithSourceToken")
    public static class GetIntentSenderWithSourceToken extends GetIntentSender {
    }

    @ProxyMethod("getIntentSenderWithFeature")
    public static class GetIntentSenderWithFeature extends GetIntentSender {
    }

    @ProxyMethod("broadcastIntentWithFeature")
    public static class BroadcastIntentWithFeature extends BroadcastIntent {
    }

    @ProxyMethod("broadcastIntent")
    public static class BroadcastIntent extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            int intentIndex = getIntentIndex(args);
            Intent intent = (Intent) args[intentIndex];
            String resolvedType = (String) args[intentIndex + 1];
            Intent proxyIntent = BlackBoxCore.getBActivityManager().sendBroadcast(intent, resolvedType, BActivityThread.getUserId());
            if (proxyIntent != null) {
                proxyIntent.setExtrasClassLoader(BActivityThread.getApplication().getClassLoader());
                ProxyBroadcastRecord.saveStub(proxyIntent, intent, BActivityThread.getUserId());
                args[intentIndex] = proxyIntent;
            }
            
            for (int i = 0; i < args.length; i++) {
                Object o = args[i];
                if (o instanceof String[]) {
                    args[i] = null;
                }
            }
            return method.invoke(who, args);
        }

        int getIntentIndex(Object[] args) {
            for (int i = 0; i < args.length; i++) {
                Object arg = args[i];
                if (arg instanceof Intent) {
                    return i;
                }
            }
            return 1;
        }
    }

    @ProxyMethod("unregisterReceiver")
    public static class unregisterReceiver extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("finishReceiver")
    public static class finishReceiver extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("publishService")
    public static class PublishService extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("peekService")
    public static class PeekService extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            MethodParameterUtils.replaceLastAppPkg(args);
            Intent intent = (Intent) args[0];
            String resolvedType = (String) args[1];
            IBinder peek = BlackBoxCore.getBActivityManager().peekService(intent, resolvedType, BActivityThread.getUserId());
            return peek;
        }
    }

    
    @ProxyMethod("sendIntentSender")
    public static class SendIntentSender extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            // PendingIntent.send() from a guest must actually dispatch:
            // the intent inside was already shadow-rewritten at
            // getIntentSender time (activity senders route through
            // ProxyPendingActivity back into the guest space), so
            // forwarding to the real AMS is the closed loop. Swallowing
            // the send silently breaks every guest flow that completes
            // via a pending intent (first-run relaunch, notification
            // actions, alarm/activity callbacks) while reporting
            // success to the caller.
            Object result = method.invoke(who, args);
            top.niunaijun.blackbox.EngineDiag.log("compat",
                    "stage=send_intent_sender result=" + result
                            + " process=" + BActivityThread.getAppProcessName());
            return result;
        }
    }

    
    @ProxyMethod("registerReceiverWithFeature")
    public static class RegisterReceiverWithFeature extends MethodHook{
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            MethodParameterUtils.replaceFirstAppPkg(args);
            int receiverIndex = getReceiverIndex();
            if (args[receiverIndex] != null) {
                IIntentReceiver intentReceiver = (IIntentReceiver) args[receiverIndex];
                IIntentReceiver proxy = InnerReceiverDelegate.createProxy(intentReceiver);

                WeakReference<?> weakReference = BRLoadedApkReceiverDispatcherInnerReceiver.get(intentReceiver).mDispatcher();
                if (weakReference != null) {
                    BRLoadedApkReceiverDispatcher.get(weakReference.get())._set_mIIntentReceiver(proxy);
                }

                args[receiverIndex] = proxy;
            }
            
            if (args[getPermissionIndex()] != null) {
                args[getPermissionIndex()] = null;
            }

            if (BuildCompat.isU()) {
                int flagsIndex = args.length - 1;
                int flags = (int)args[flagsIndex];
                if((flags & RECEIVER_NOT_EXPORTED) == 0 && (flags & RECEIVER_EXPORTED) == 0){
                    flags |= RECEIVER_NOT_EXPORTED;
                }
                args[flagsIndex] = flags;
            }

            return method.invoke(who, args);
        }

        public int getReceiverIndex() {
            if (BuildCompat.isS()) {
                return 4;
            }
            return 3;
        }

        public int getPermissionIndex() {
            if (BuildCompat.isS()) {
                return 6;
            }
            return 5;
        }
    }

    
    @ProxyMethod("registerReceiver")
    public static class RegisterReceiver extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            MethodParameterUtils.replaceFirstAppPkg(args);
            int receiverIndex = 2;
            if (args[receiverIndex] != null) {
                IIntentReceiver intentReceiver = (IIntentReceiver) args[receiverIndex];
                IIntentReceiver proxy = InnerReceiverDelegate.createProxy(intentReceiver);

                WeakReference<?> weakReference = BRLoadedApkReceiverDispatcherInnerReceiver.get(intentReceiver).mDispatcher();
                if (weakReference != null) {
                    BRLoadedApkReceiverDispatcher.get(weakReference.get())._set_mIIntentReceiver(proxy);
                }

                args[receiverIndex] = proxy;
            }
            int permissionIndex = 4;
            
            if (args[permissionIndex] != null) {
                args[permissionIndex] = null;
            }
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("grantUriPermission")
    public static class GrantUriPermission extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            MethodParameterUtils.replaceLastUid(args);
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("setServiceForeground")
    public static class setServiceForeground extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            
            
            for (int i = args.length - 1; i >= 0; i--) {
                if (args[i] instanceof Integer) {
                    args[i] = 0; 
                    break;
                }
            }
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("getHistoricalProcessExitReasons")
    public static class getHistoricalProcessExitReasons extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return ParceledListSliceCompat.create(new ArrayList<>());
        }
    }

    @ProxyMethod("getCurrentUser")
    public static class getCurrentUser extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Object blackBox = BRUserInfo.get()._new(BActivityThread.getUserId(), "BlackBox", BRUserInfo.get().FLAG_PRIMARY());
            return blackBox;
        }
    }

    @ProxyMethod("checkPermission")
    public static class checkPermission extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            MethodParameterUtils.replaceLastUid(args);
            String permission = (String) args[0];
            if (permission.equals(Manifest.permission.ACCOUNT_MANAGER)
                    || permission.equals(Manifest.permission.SEND_SMS)) {
                return PackageManager.PERMISSION_GRANTED;
            }
            
            
            if (isAudioPermission(permission)) {
                Slog.d(TAG, "ActivityManager checkPermission: Granting audio permission: " + permission);
                return PackageManager.PERMISSION_GRANTED;
            }

            
            if (isStorageOrMediaPermission(permission)) {
                Slog.d(TAG, "ActivityManager checkPermission: Granting storage/media permission: " + permission);
                return PackageManager.PERMISSION_GRANTED;
            }
            
            return method.invoke(who, args);
        }
    }

    
    private static boolean isAudioPermission(String permission) {
        if (permission == null) return false;
        return permission.equals(Manifest.permission.RECORD_AUDIO)
                || permission.equals(Manifest.permission.CAPTURE_AUDIO_OUTPUT)
                || permission.equals(Manifest.permission.MODIFY_AUDIO_SETTINGS)
                || permission.equals("android.permission.FOREGROUND_SERVICE_MICROPHONE")
                || permission.equals("android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION")
                || permission.equals("android.permission.FOREGROUND_SERVICE_CAMERA")
                || permission.equals("android.permission.FOREGROUND_SERVICE_LOCATION")
                || permission.equals("android.permission.FOREGROUND_SERVICE_HEALTH")
                || permission.equals("android.permission.FOREGROUND_SERVICE_DATA_SYNC")
                || permission.equals("android.permission.FOREGROUND_SERVICE_SPECIAL_USE")
                || permission.equals("android.permission.FOREGROUND_SERVICE_SYSTEM_EXEMPTED")
                || permission.equals("android.permission.FOREGROUND_SERVICE_PHONE_CALL")
                || permission.equals("android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE");
    }

    @ProxyMethod("checkUriPermission")
    public static class checkUriPermission extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return PERMISSION_GRANTED;
        }
    }

    
    private static boolean isStorageOrMediaPermission(String permission) {
        if (permission == null) return false;
        if (permission.equals(Manifest.permission.READ_EXTERNAL_STORAGE)
                || permission.equals(Manifest.permission.WRITE_EXTERNAL_STORAGE)) {
            return true;
        }
        if (permission.equals(Manifest.permission.READ_MEDIA_AUDIO)
                || permission.equals(Manifest.permission.READ_MEDIA_VIDEO)
                || permission.equals(Manifest.permission.READ_MEDIA_IMAGES)
                || permission.equals("android.permission.READ_MEDIA_VISUAL")
                || permission.equals("android.permission.READ_MEDIA_AURAL")
                || permission.equals(Manifest.permission.ACCESS_MEDIA_LOCATION)) {
            return true;
        }
        if (permission.equals("android.permission.READ_MEDIA_AUDIO_USER_SELECTED")
                || permission.equals("android.permission.READ_MEDIA_VIDEO_USER_SELECTED")
                || permission.equals("android.permission.READ_MEDIA_IMAGES_USER_SELECTED")
                || permission.equals("android.permission.READ_MEDIA_VISUAL_USER_SELECTED")
                || permission.equals("android.permission.READ_MEDIA_AURAL_USER_SELECTED")) {
                return true;
        }
        return false;
    }

    
    @ProxyMethod("setTaskDescription")
    public static class SetTaskDescription extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            ActivityManager.TaskDescription td = (ActivityManager.TaskDescription) args[1];
            args[1] = TaskDescriptionCompat.fix(td);
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("setRequestedOrientation")
    public static class setRequestedOrientation extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            try {
                return method.invoke(who, args);
            } catch (Throwable e) {
                e.printStackTrace();
            }
            return 0;
        }
    }

    @ProxyMethod("registerUidObserver")
    public static class registerUidObserver extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return 0;
        }
    }

    @ProxyMethod("unregisterUidObserver")
    public static class unregisterUidObserver extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return 0;
        }
    }

    @ProxyMethod("updateConfiguration")
    public static class updateConfiguration extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return 0;
        }
    }
}
