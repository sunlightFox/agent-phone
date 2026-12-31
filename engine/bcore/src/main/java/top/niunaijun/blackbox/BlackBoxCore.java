// Agent Phone: adapted for isolated guest execution.
package top.niunaijun.blackbox;

import android.annotation.SuppressLint;
import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Process;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;


import black.android.app.BRActivityThread;
import black.android.os.BRUserHandle;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.app.configuration.AppLifecycleCallback;
import top.niunaijun.blackbox.app.configuration.ClientConfiguration;
import top.niunaijun.blackbox.core.GmsCore;
import top.niunaijun.blackbox.core.HiddenApiCompat;
import top.niunaijun.blackbox.core.env.BEnvironment;
import top.niunaijun.blackbox.core.system.ServiceManager;
import top.niunaijun.blackbox.core.system.BProcessManagerService;
import top.niunaijun.blackbox.core.system.user.BUserInfo;
import top.niunaijun.blackbox.entity.pm.InstallOption;
import top.niunaijun.blackbox.entity.pm.InstallResult;

import top.niunaijun.blackbox.fake.delegate.ContentProviderDelegate;
import top.niunaijun.blackbox.fake.frameworks.BActivityManager;
import top.niunaijun.blackbox.fake.frameworks.BJobManager;
import top.niunaijun.blackbox.fake.frameworks.BPackageManager;
import top.niunaijun.blackbox.fake.frameworks.BStorageManager;
import top.niunaijun.blackbox.fake.frameworks.BUserManager;

import top.niunaijun.blackbox.fake.hook.HookManager;
import top.niunaijun.blackbox.proxy.ProxyManifest;
import top.niunaijun.blackbox.utils.Slog;
import top.niunaijun.blackbox.utils.compat.BuildCompat;
import top.niunaijun.blackbox.utils.compat.BundleCompat;

import top.niunaijun.blackbox.utils.provider.ProviderCall;
import top.niunaijun.blackbox.utils.StoragePermissionHelper;



@SuppressLint({"StaticFieldLeak", "NewApi"})
@SuppressWarnings({"unchecked", "deprecation"})
public class BlackBoxCore extends ClientConfiguration {
    public static final String TAG = "BlackBoxCore";

    private static final BlackBoxCore sBlackBoxCore = new BlackBoxCore();
    private static Context sContext;
    
    
    private ProcessType mProcessType;
    private volatile boolean mAttached;
    private volatile boolean mGuestHooksReady;
    private volatile boolean mCreated;
    private final Map<String, IBinder> mServices = new java.util.concurrent.ConcurrentHashMap<>();
    private Thread.UncaughtExceptionHandler mExceptionHandler;
    private ClientConfiguration mClientConfiguration;
    private final List<AppLifecycleCallback> mAppLifecycleCallbacks = new ArrayList<>();
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    // In an isolated stub process Process.myUid() is the isolated uid, not
    // the host app uid; resolve the host uid from the package identity.
    private volatile int mHostUid = Process.myUid();
    // BRUserHandle is a generated hidden-API wrapper. Resolve it after the best-effort
    // hidden-API setup instead of touching it while this singleton is being initialized.
    private volatile int mHostUserId = Integer.MIN_VALUE;

    private int mCurrentAppUid = -1;
    private String mCurrentAppPackage = null;
    private boolean mIsSandboxedEnvironment = false;

    public static BlackBoxCore get() {
        return sBlackBoxCore;
    }

    public Handler getHandler() {
        return mHandler;
    }

    public static PackageManager getPackageManager() {
        return sContext.getPackageManager();
    }

    public static String getHostPkg() {
        return get().getHostPackageName();
    }

    public static int getHostUid() {
        BlackBoxCore core = get();
        int uid = core.mHostUid;
        if (uid >= 99000 && sContext != null) {
            try {
                int appUid = sContext.getApplicationInfo().uid;
                if (appUid > 0 && appUid < 99000) {
                    core.mHostUid = appUid;
                    return appUid;
                }
            } catch (Throwable ignored) {
            }
        }
        return uid;
    }

    /** True when this process runs under an isolated uid (isolated stub). */
    public static boolean isIsolatedProcess() {
        return Process.myUid() >= 99000;
    }

    public static int getHostUserId() {
        BlackBoxCore core = get();
        int cached = core.mHostUserId;
        if (cached != Integer.MIN_VALUE) return cached;
        try {
            cached = BRUserHandle.get().myUserId();
        } catch (Throwable error) {
            Slog.e(TAG, "Could not resolve host user id, using user 0", error);
            cached = 0;
        }
        core.mHostUserId = cached;
        return cached;
    }

    public static Context getContext() {
        return sContext;
    }

    public Thread.UncaughtExceptionHandler getExceptionHandler() {
        return mExceptionHandler;
    }

    public void setExceptionHandler(Thread.UncaughtExceptionHandler exceptionHandler) {
        mExceptionHandler = exceptionHandler;
    }

    
    public void setCurrentAppUid(int uid, String packageName) {
        mCurrentAppUid = uid;
        mCurrentAppPackage = packageName;
        
        
        if (uid != mHostUid && uid > Process.FIRST_APPLICATION_UID && uid < Process.LAST_APPLICATION_UID) {
            mIsSandboxedEnvironment = true;
            Slog.d("BlackBoxCore", "Detected sandboxed environment for " + packageName + " with UID: " + uid);
        }
    }

    public int getCurrentAppUid() {
        return mCurrentAppUid > 0 ? mCurrentAppUid : mHostUid;
    }

    public String getCurrentAppPackage() {
        return mCurrentAppPackage != null ? mCurrentAppPackage : getHostPackageName();
    }

    public boolean isSandboxedEnvironment() {
        return mIsSandboxedEnvironment;
    }

    
    public int resolveUidForOperation(int originalUid, String operation) {
        try {
            
            if (originalUid > 0 && originalUid < Process.FIRST_APPLICATION_UID) {
                return originalUid;
            }
            
            
            if (originalUid > Process.LAST_APPLICATION_UID) {
                return originalUid;
            }

            
            if (mIsSandboxedEnvironment && mCurrentAppUid > 0) {
                Slog.d("BlackBoxCore", "Resolving UID for " + operation + ": " + originalUid + " -> " + mCurrentAppUid);
                return mCurrentAppUid;
            }

            
            return originalUid;
        } catch (Exception e) {
            Slog.e("BlackBoxCore", "Error resolving UID for " + operation + ": " + e.getMessage());
            return originalUid;
        }
    }

    // Only :black owns package and process state. A local fallback would split
    // the registry across processes and could report a false successful install.
    public IBinder getService(String name) {
        if (isServerProcess()) return ServiceManager.getService(name);
        IBinder binder = mServices.get(name);
        if (binder != null && binder.isBinderAlive()) return binder;
        if (binder != null) mServices.remove(name, binder);
        // The provider call also wakes a frozen/dead :black process: the
        // system unfreezes (or restarts) the provider's process to serve it.
        // Retry once because a just-unfrozen server may miss the first call.
        for (int attempt = 0; attempt < 2; attempt++) {
            Bundle args = new Bundle();
            args.putString("_B_|_server_name_", name);
            Bundle result = ProviderCall.callSafely(ProxyManifest.getBindProvider(), "VM", null, args);
            binder = result == null ? null : BundleCompat.getBinder(result, "_B_|_server_");
            if (binder != null && binder.isBinderAlive()) {
                mServices.put(name, binder);
                final IBinder bound = binder;
                try {
                    bound.linkToDeath(() -> mServices.remove(name, bound), 0);
                } catch (android.os.RemoteException ignored) {
                    mServices.remove(name, bound);
                }
                return binder;
            }
            if (attempt == 0) {
                try { Thread.sleep(300); } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        return null;
    }

    /**
     * Seed the server-binder cache directly. Isolated stub processes are
     * not allowed to call getContentProvider, so the bind-provider channel
     * getService normally uses is unavailable to them; the server passes
     * its service binders in the stub intent instead.
     */
    public void seedService(String name, IBinder binder) {
        if (name != null && binder != null) mServices.put(name, binder);
    }

    /** Evict a cached server binder so the next getService rebinds (waking :black). */
    public void invalidateService(String name) {
        mServices.remove(name);
    }

    public synchronized void doAttachBaseContext(Context context, ClientConfiguration configuration) {
        if (mAttached) return;
        if (context == null) throw new IllegalArgumentException("context == null");
        if (configuration == null) throw new IllegalArgumentException("configuration == null");
        sContext = context;
        mClientConfiguration = configuration;
        String process = Application.getProcessName();
        boolean guestStub = !process.equals(getHostPkg())
                && !process.equals(getHostPkg()
                        + context.getString(R.string.black_box_service_name));
        if (!guestStub) {
            HiddenApiCompat.Result hiddenApi = HiddenApiCompat.ensure();
            if (!hiddenApi.enabled) {
                Slog.e(TAG, "Hidden API compatibility unavailable, continuing attach: "
                        + hiddenApi.reason);
            }
        }
        // Guest stub: hidden-API/native setup is deferred to
        // ensureGuestHooks() so provider publication stays fast.
        if (process.equals(getHostPkg())) {
            mProcessType = ProcessType.Main;
            // Previous process's VirtualDisplays are gone; a stale
            // offscreen config would redirect guest windows to a dead
            // display. Only the host main process clears it.
            top.niunaijun.blackbox.fake.service.OffscreenDisplay.clearStaleConfig(context);
        } else if (process.equals(getHostPkg() + context.getString(R.string.black_box_service_name))) {
            mProcessType = ProcessType.Server;
        } else {
            mProcessType = ProcessType.BAppClient;
            // Deferred: installing every hook inside attachBaseContext blocks
            // content-provider publication in a freshly forked stub process.
            // Under load that exceeds the system's provider-publish timeout
            // and the stub is killed before the guest process can start
            // (observed: sandboxed/privileged child binds absorbed after two
            // publish timeouts). Hooks are installed by ensureGuestHooks()
            // once the provider is published, before any guest code runs.
        }
        mAttached = true;
    }

    public synchronized void doCreate() {
        if (mCreated) return;
        if (!mAttached) throw new IllegalStateException("BlackBoxCore.doAttachBaseContext was not called");
        // Guest stub setup (delegate/instrumentation/hooks) is deferred to
        // ensureGuestHooks(): Application.onCreate runs before content
        // providers are published, and doing it here risks the system's
        // provider-publish timeout killing the stub under load.
        mCreated = true;
        if (mProcessType == ProcessType.BAppClient) {
            // Prewarm guest hooks in parallel with provider publication /
            // bind delivery. Started from onCreate, not attach: installing
            // hooks before the framework's handleBindApplication makes its
            // package-info query go through the virtual PM and crash the
            // isolated stub. ensureGuestHooks() is idempotent and guest
            // code paths still block on it before running.
            Thread prewarm = new Thread(this::ensureGuestHooks, "guest-hooks-prewarm");
            prewarm.setDaemon(true);
            prewarm.start();
        }
    }

    /**
     * Installs the guest-process hooks exactly once, after the stub
     * process's providers have been published. Called on every path that is
     * about to run guest code (init_process provider call, service bind,
     * guest bindApplication). No-op outside guest stub processes.
     */
    public boolean guestHooksReady() {
        return mGuestHooksReady || mProcessType != ProcessType.BAppClient;
    }

    public void ensureGuestHooks() {
        if (mGuestHooksReady || mProcessType != ProcessType.BAppClient) return;
        synchronized (this) {
            if (mGuestHooksReady) return;
            long started = android.os.SystemClock.elapsedRealtime();
            HiddenApiCompat.ensure();
            try {
                BEnvironment.load();
            } catch (Throwable ignored) {
                // Isolated stub processes cannot write the host data dir;
                // directory creation is best-effort there.
            }
            HookManager.get().init();
            // Each remaining step is best-effort: in an isolated stub
            // process several system services are unpublished (e.g. no
            // user service), and ContentProviderDelegate.init() acquiring
            // the settings provider NPEs there. That must not kill the
            // guest child process before it can bind.
            try {
                addAppLifecycleCallback(new top.niunaijun.blackbox.app.GuestActivityEvidence());
            } catch (Throwable ignored) {
            }
            try {
                ContentProviderDelegate.init();
            } catch (Throwable error) {
                Slog.w(TAG, "ContentProviderDelegate unavailable in this process: " + error);
            }
            try {
                BActivityThread.hookActivityThread();
            } catch (Throwable error) {
                Slog.w(TAG, "hookActivityThread unavailable in this process: " + error);
            }
            mGuestHooksReady = true;
            top.niunaijun.blackbox.EngineDiag.log("compat",
                    "stage=guest_hooks_ready process=" + Application.getProcessName()
                            + " ms=" + (android.os.SystemClock.elapsedRealtime() - started));
        }
    }

    public static Object mainThread() {
        return BRActivityThread.get().currentActivityThread();
    }

    public void startActivity(Intent intent, int userId) {
        getBActivityManager().startActivity(intent, userId);
    }

    public static BJobManager getBJobManager() {
        return BJobManager.get();
    }

    public static BPackageManager getBPackageManager() {
        return BPackageManager.get();
    }

    public static BActivityManager getBActivityManager() {
        return BActivityManager.get();
    }

    public static BStorageManager getBStorageManager() {
        return BStorageManager.get();
    }
    
    
    
    
    public boolean hasStoragePermission() {
        return StoragePermissionHelper.hasStoragePermission(sContext);
    }
    
    
    public boolean hasAllFilesAccess() {
        return StoragePermissionHelper.hasAllFilesAccess();
    }
    
    
    public boolean hasFullFileAccess() {
        return StoragePermissionHelper.hasFullFileAccess(sContext);
    }
    
    
    public void requestStoragePermission(android.app.Activity activity) {
        StoragePermissionHelper.requestStoragePermission(activity);
    }
    
    
    public void requestAllFilesAccess(android.app.Activity activity) {
        StoragePermissionHelper.requestAllFilesAccess(activity);
    }
    
    
    public void requestFullFileAccess(android.app.Activity activity) {
        StoragePermissionHelper.requestFullFileAccess(activity);
    }
    
    
    public boolean handleStoragePermissionResult(android.app.Activity activity, int requestCode, 
            String[] permissions, int[] grantResults) {
        return StoragePermissionHelper.handlePermissionResult(activity, requestCode, permissions, grantResults);
    }
    
    
    public boolean handleAllFilesAccessResult(int requestCode) {
        return StoragePermissionHelper.handleAllFilesAccessResult(requestCode);
    }
    
    
    public static int getStoragePermissionRequestCode() {
        return StoragePermissionHelper.REQUEST_CODE_STORAGE_PERMISSION;
    }
    
    public static int getAllFilesAccessRequestCode() {
        return StoragePermissionHelper.REQUEST_CODE_MANAGE_STORAGE;
    }

    public boolean launchApk(String packageName, int userId) {
        return launchApk(packageName, userId, null);
    }

    /** Null selects the default display. A leased display must never reuse another display's task. */
    public boolean launchApk(String packageName, int userId, Integer displayId) {
        return launchApkStage(packageName, userId, displayId).startsWith("ok");
    }

    /** Stage-coded launch: ok / no_launch_intent / bad_display / guest_crashed / ams_<code>. */
    public String launchApkStage(String packageName, int userId, Integer displayId) {
        EngineDiag.log("launch", "pkg=" + packageName + " display=" + displayId
                + " installed=" + getBPackageManager().isInstalled(packageName, userId));
        onBeforeMainLaunchApk(packageName, userId);
        Intent target = getBPackageManager().getLaunchIntentForPackage(packageName, userId);
        if (target == null || target.getComponent() == null ||
                !packageName.equals(target.getComponent().getPackageName())) {
            EngineDiag.log("launch", "stage=no_launch_intent pkg=" + packageName
                    + " target=" + target);
            return "no_launch_intent";
        }
        if (displayId != null && displayId <= 0) return "bad_display";
        Bundle options = new Bundle();
        options.putInt(LEASE_DISPLAY, displayId == null
                ? android.view.Display.DEFAULT_DISPLAY : displayId);
        int code = getBActivityManager().startActivityAms(
                userId, target, null, null, null, -1, 0, options);
        if (code == BProcessManagerService.START_RESULT_GUEST_CRASHED) {
            EngineDiag.log("launch", "stage=guest_crashed pkg=" + packageName
                    + " component=" + target.getComponent().flattenToShortString());
            return "guest_crashed";
        }
        EngineDiag.log("launch", "stage=ams code=" + code + " pkg=" + packageName
                + " component=" + target.getComponent().flattenToShortString());
        return code == 0 ? "ok" : "ams_" + code;
    }

    public static final String LEASE_DISPLAY = "dev.agentphone.leaseDisplay";

    public boolean isInstalled(String packageName, int userId) {
        return getBPackageManager().isInstalled(packageName, userId);
    }

    public void uninstallPackageAsUser(String packageName, int userId) {
        getBPackageManager().uninstallPackageAsUser(packageName, userId);
    }

    public void uninstallPackage(String packageName) {
        getBPackageManager().uninstallPackage(packageName);
    }

    public InstallResult installPackageAsUser(String packageName, int userId) {
        try {
            
            if (packageName.equals(getHostPkg())) {
                return new InstallResult().installError("Cannot clone BlackBox app from within BlackBox. This would create infinite recursion and is not allowed for security reasons.");
            }
            
            PackageInfo packageInfo = getPackageManager().getPackageInfo(packageName, 0);
            return getBPackageManager().installPackageAsUser(packageInfo.applicationInfo.sourceDir, InstallOption.installBySystem(), userId);
        } catch (PackageManager.NameNotFoundException e) {
            e.printStackTrace();
            return new InstallResult().installError(e.getMessage());
        }
    }

    public InstallResult installPackageAsUser(File apk, int userId) {
        
        try {
            PackageInfo packageInfo = getPackageManager().getPackageArchiveInfo(apk.getAbsolutePath(), 0);
            if (packageInfo != null) {
                String packageName = packageInfo.packageName;
                if (packageName.equals(getHostPkg())) {
                    return new InstallResult().installError("Cannot clone BlackBox app from within BlackBox. This would create infinite recursion and is not allowed for security reasons.");
                }
            }
        } catch (Exception e) {
            
            Slog.w(TAG, "Could not verify package info for APK: " + apk.getAbsolutePath());
        }
        
        return getBPackageManager().installPackageAsUser(apk.getAbsolutePath(), InstallOption.installByStorage(), userId);
    }

    public InstallResult installPackageAsUser(Uri apk, int userId) {
        
        return getBPackageManager().installPackageAsUser(apk.toString(), InstallOption.installByStorage().makeUriFile(), userId);
    }





    public List<ApplicationInfo> getInstalledApplications(int flags, int userId) {
        return getBPackageManager().getInstalledApplications(flags, userId);
    }

    public List<PackageInfo> getInstalledPackages(int flags, int userId) {
        return getBPackageManager().getInstalledPackages(flags, userId);
    }

    public void clearPackage(String packageName, int userId) {
        BPackageManager.get().clearPackage(packageName, userId);
    }

    public void stopPackage(String packageName, int userId) {
        BPackageManager.get().stopPackage(packageName, userId);
    }

    public List<BUserInfo> getUsers() {
        return BUserManager.get().getUsers();
    }

    public BUserInfo createUser(int userId) {
        return BUserManager.get().createUser(userId);
    }

    public void deleteUser(int userId) {
        BUserManager.get().deleteUser(userId);
    }

    public List<AppLifecycleCallback> getAppLifecycleCallbacks() {
        return mAppLifecycleCallbacks;
    }

    public void removeAppLifecycleCallback(AppLifecycleCallback appLifecycleCallback) {
        mAppLifecycleCallbacks.remove(appLifecycleCallback);
    }

    public void addAppLifecycleCallback(AppLifecycleCallback appLifecycleCallback) {
        mAppLifecycleCallbacks.add(appLifecycleCallback);
    }

    public boolean isSupportGms() {
        return GmsCore.isSupportGms();
    }

    public boolean isInstallGms(int userId) {
        return GmsCore.isInstalledGoogleService(userId);
    }

    public InstallResult installGms(int userId) {
        return GmsCore.installGApps(userId);
    }

    public boolean uninstallGms(int userId) {
        GmsCore.uninstallGApps(userId);
        return !GmsCore.isInstalledGoogleService(userId);
    }

    
    private enum ProcessType {
        
        Server,
        
        BAppClient,
        
        Main,
    }

    public boolean isBlackProcess() {
        return mProcessType == ProcessType.BAppClient;
    }

    public boolean isMainProcess() {
        return mProcessType == ProcessType.Main;
    }

    public boolean isServerProcess() {
        return mProcessType == ProcessType.Server;
    }

    @Override
    public boolean isHideRoot() {
        return mClientConfiguration.isHideRoot();
    }

    @Override
    public boolean isDisableFlagSecure() {
        return mClientConfiguration.isDisableFlagSecure();
    }



    @Override
    public String getHostPackageName() {
        return mClientConfiguration.getHostPackageName();
    }

    @Override
    public boolean requestInstallPackage(File file, int userId) {
        return mClientConfiguration.requestInstallPackage(file, userId);
    }

    public static boolean is64Bit() {
        if (BuildCompat.isM()) {
            return Process.is64Bit();
        } else {
            return Build.CPU_ABI.equals("arm64-v8a");
        }
    }

    public void onBeforeMainLaunchApk(String packageName,int userid) {
        for (AppLifecycleCallback appLifecycleCallback : BlackBoxCore.get().getAppLifecycleCallbacks()) {
            appLifecycleCallback.beforeMainLaunchApk(packageName,userid);
        }
    }
    public void onBeforeMainApplicationAttach(Application app, Context context) {
        for (AppLifecycleCallback appLifecycleCallback : BlackBoxCore.get().getAppLifecycleCallbacks()) {
            appLifecycleCallback.beforeMainApplicationAttach(app, context);
        }
    }
    public void onAfterMainApplicationAttach(Application app, Context context) {
        for (AppLifecycleCallback appLifecycleCallback : BlackBoxCore.get().getAppLifecycleCallbacks()) {
            appLifecycleCallback.afterMainApplicationAttach(app, context);
        }
    }
    public void onBeforeMainActivityOnCreate(android.app.Activity activity) {
        for (AppLifecycleCallback appLifecycleCallback : BlackBoxCore.get().getAppLifecycleCallbacks()) {
            appLifecycleCallback.beforeMainActivityOnCreate(activity);
        }
    }
    public void onAfterMainActivityOnCreate(android.app.Activity activity) {
        for (AppLifecycleCallback appLifecycleCallback : BlackBoxCore.get().getAppLifecycleCallbacks()) {
            appLifecycleCallback.afterMainActivityOnCreate(activity);
        }
    }


    public static boolean isThreadInit() {
        try {
            return BActivityThread.isThreadInit();
        } catch (Exception e) {
            Slog.w(TAG, "BActivityThread.isThreadInit() failed, returning false", e);
            return false;
        }
    }

    public static BActivityThread currentActivityThread() {
        try {
            return BActivityThread.currentActivityThread();
        } catch (Exception e) {
            Slog.w(TAG, "BActivityThread.currentActivityThread() failed, returning null", e);
            return null;
        }
    }

    public static top.niunaijun.blackbox.entity.AppConfig getAppConfig() {
        try {
            return BActivityThread.getAppConfig();
        } catch (Exception e) {
            Slog.w(TAG, "BActivityThread.getAppConfig() failed, returning null", e);
            return null;
        }
    }

    public static String getAppProcessName() {
        try {
            return BActivityThread.getAppProcessName();
        } catch (Exception e) {
            Slog.w(TAG, "BActivityThread.getAppProcessName() failed, returning null", e);
            return null;
        }
    }

    public static String getAppPackageName() {
        try {
            return BActivityThread.getAppPackageName();
        } catch (Exception e) {
            Slog.w(TAG, "BActivityThread.getAppPackageName() failed, returning null", e);
            return null;
        }
    }

    public static Application getApplication() {
        try {
            return BActivityThread.getApplication();
        } catch (Exception e) {
            Slog.w(TAG, "BActivityThread.getApplication() failed, returning null", e);
            return null;
        }
    }

    public static int getAppPid() {
        try {
            return BActivityThread.getAppPid();
        } catch (Exception e) {
            Slog.w(TAG, "BActivityThread.getAppPid() failed, returning -1", e);
            return -1;
        }
    }

    public static int getBUid() {
        try {
            return BActivityThread.getBUid();
        } catch (Exception e) {
            Slog.w(TAG, "BActivityThread.getBUid() failed, returning -1", e);
            return -1;
        }
    }

    public static int getCallingBUid() {
        try {
            return BActivityThread.getCallingBUid();
        } catch (Exception e) {
            Slog.w(TAG, "BActivityThread.getCallingBUid() failed, returning -1", e);
            return -1;
        }
    }

    public static int getUid() {
        try {
            return BActivityThread.getUid();
        } catch (Exception e) {
            Slog.w(TAG, "BActivityThread.getUid() failed, returning -1", e);
            return -1;
        }
    }

    public static int getUserId() {
        try {
            return BActivityThread.getUserId();
        } catch (Exception e) {
            Slog.w(TAG, "BActivityThread.getUserId() failed, returning -1", e);
            return -1;
        }
    }

    public static void ensureActivityContext(android.app.Activity activity) {
        try {
            BActivityThread.ensureActivityContext(activity);
        } catch (Exception e) {
            Slog.w(TAG, "BActivityThread.ensureActivityContext() failed", e);
        }
    }
}
