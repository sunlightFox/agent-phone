// Agent Phone: preserve ordinary host network connectivity for guest processes.
// Agent Phone: adapted for isolated guest execution.
package top.niunaijun.blackbox.fake.hook;

import android.util.Log;

import java.util.HashMap;
import java.util.Map;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.fake.delegate.AppInstrumentation;

import top.niunaijun.blackbox.fake.service.HCallbackProxy;
import top.niunaijun.blackbox.fake.service.IAccessibilityManagerProxy;
import top.niunaijun.blackbox.fake.service.IAccountManagerProxy;
import top.niunaijun.blackbox.fake.service.IActivityClientProxy;
import top.niunaijun.blackbox.fake.service.IActivityManagerProxy;
import top.niunaijun.blackbox.fake.service.IActivityTaskManagerProxy;
import top.niunaijun.blackbox.fake.service.IAlarmManagerProxy;
import top.niunaijun.blackbox.fake.service.IClipboardProxy;
import top.niunaijun.blackbox.fake.service.IInputMethodManagerProxy;
import top.niunaijun.blackbox.fake.service.IJobSchedulerProxy;
import top.niunaijun.blackbox.fake.service.ILocaleManagerProxy;
import top.niunaijun.blackbox.fake.service.IRoleManagerProxy;
import top.niunaijun.blackbox.fake.service.IAppOpsManagerProxy;
import top.niunaijun.blackbox.fake.service.IAppWidgetManagerProxy;
import top.niunaijun.blackbox.fake.service.IAttributionSourceProxy;
import top.niunaijun.blackbox.fake.service.IAutofillManagerProxy;
import top.niunaijun.blackbox.fake.service.ISensitiveContentProtectionManagerProxy;
import top.niunaijun.blackbox.fake.service.ISettingsSystemProxy;
import top.niunaijun.blackbox.fake.service.ISystemSensorManagerProxy;
import top.niunaijun.blackbox.fake.service.IContentProviderProxy;
import top.niunaijun.blackbox.fake.service.IXiaomiAttributionSourceProxy;
import top.niunaijun.blackbox.fake.service.IXiaomiSettingsProxy;
import top.niunaijun.blackbox.fake.service.IXiaomiMiuiServicesProxy;
import top.niunaijun.blackbox.fake.service.IContextHubServiceProxy;
import top.niunaijun.blackbox.fake.service.IDeviceIdentifiersPolicyProxy;
import top.niunaijun.blackbox.fake.service.IDevicePolicyManagerProxy;
import top.niunaijun.blackbox.fake.service.IDisplayManagerProxy;
import top.niunaijun.blackbox.fake.service.IFingerprintManagerProxy;
import top.niunaijun.blackbox.fake.service.IGraphicsStatsProxy;
import top.niunaijun.blackbox.fake.service.ILauncherAppsProxy;
import top.niunaijun.blackbox.fake.service.ILocationManagerProxy;
import top.niunaijun.blackbox.fake.service.IMediaRouterServiceProxy;
import top.niunaijun.blackbox.fake.service.IMediaSessionManagerProxy;
import top.niunaijun.blackbox.fake.service.IAudioServiceProxy;
import top.niunaijun.blackbox.fake.service.ISensorPrivacyManagerProxy;
import top.niunaijun.blackbox.fake.service.ContentResolverProxy;
import top.niunaijun.blackbox.fake.service.IMiuiSecurityManagerProxy;
import top.niunaijun.blackbox.fake.service.SystemLibraryProxy;
import top.niunaijun.blackbox.fake.service.ReLinkerProxy;
import top.niunaijun.blackbox.fake.service.MediaRecorderProxy;
import top.niunaijun.blackbox.fake.service.AudioRecordProxy;
import top.niunaijun.blackbox.fake.service.MediaRecorderClassProxy;
import top.niunaijun.blackbox.fake.service.SQLiteDatabaseProxy;
import top.niunaijun.blackbox.fake.service.ClassLoaderProxy;
import top.niunaijun.blackbox.fake.service.FileSystemProxy;
import top.niunaijun.blackbox.fake.service.LevelDbProxy;
import top.niunaijun.blackbox.fake.service.AudioPermissionProxy;

import top.niunaijun.blackbox.fake.service.INotificationManagerProxy;
import top.niunaijun.blackbox.fake.service.IPackageManagerProxy;
import top.niunaijun.blackbox.fake.service.IPermissionManagerProxy;
import top.niunaijun.blackbox.fake.service.IPersistentDataBlockServiceProxy;
import top.niunaijun.blackbox.fake.service.IPhoneSubInfoProxy;
import top.niunaijun.blackbox.fake.service.IPowerManagerProxy;
import top.niunaijun.blackbox.fake.service.ApkAssetsProxy;
import top.niunaijun.blackbox.fake.service.ResourcesManagerProxy;
import top.niunaijun.blackbox.fake.service.IShortcutManagerProxy;
import top.niunaijun.blackbox.fake.service.IStorageManagerProxy;
import top.niunaijun.blackbox.fake.service.IStorageStatsManagerProxy;
import top.niunaijun.blackbox.fake.service.ISystemUpdateProxy;
import top.niunaijun.blackbox.fake.service.ITelephonyManagerProxy;
import top.niunaijun.blackbox.fake.service.ITelephonyRegistryProxy;
import top.niunaijun.blackbox.fake.service.IUserManagerProxy;
import top.niunaijun.blackbox.fake.service.IVibratorServiceProxy;
import top.niunaijun.blackbox.fake.service.IWifiManagerProxy;
import top.niunaijun.blackbox.fake.service.IWifiScannerProxy;
import top.niunaijun.blackbox.fake.service.INetworkManagementServiceProxy;
import top.niunaijun.blackbox.fake.service.INetworkPolicyManagerProxy;
import top.niunaijun.blackbox.fake.service.IWindowManagerProxy;
import top.niunaijun.blackbox.fake.service.context.ContentServiceStub;
import top.niunaijun.blackbox.fake.service.context.RestrictionsManagerStub;
import top.niunaijun.blackbox.fake.service.libcore.OsStub;
import top.niunaijun.blackbox.utils.Slog;
import top.niunaijun.blackbox.utils.compat.BuildCompat;
import top.niunaijun.blackbox.fake.service.ISettingsProviderProxy;
import top.niunaijun.blackbox.fake.service.FeatureFlagUtilsProxy;
import top.niunaijun.blackbox.fake.service.WorkManagerProxy;



public class HookManager {
    public static final String TAG = "HookManager";

    private static final HookManager sHookManager = new HookManager();

    private final Map<Class<?>, IInjectHook> mInjectors = new HashMap<>();

    public static HookManager get() {
        return sHookManager;
    }

    public void init() {
        long probeStart = top.niunaijun.blackbox.ColdStartProbe.now();
        if (BlackBoxCore.get().isBlackProcess() || BlackBoxCore.get().isServerProcess()) {
            tryAdd("IDisplayManagerProxy", () -> new IDisplayManagerProxy());
            tryAdd("OsStub", () -> new OsStub());
            tryAdd("IActivityManagerProxy", () -> new IActivityManagerProxy());
            tryAdd("IPackageManagerProxy", () -> new IPackageManagerProxy());
            tryAdd("ITelephonyManagerProxy", () -> new ITelephonyManagerProxy());
            tryAdd("HCallbackProxy", () -> new HCallbackProxy());
            tryAdd("IAppOpsManagerProxy", () -> new IAppOpsManagerProxy());
            tryAdd("INotificationManagerProxy", () -> new INotificationManagerProxy());
            tryAdd("IAlarmManagerProxy", () -> new IAlarmManagerProxy());
            tryAdd("IAppWidgetManagerProxy", () -> new IAppWidgetManagerProxy());
            tryAdd("ContentServiceStub", () -> new ContentServiceStub());
            tryAdd("IWindowManagerProxy", () -> new IWindowManagerProxy());
            tryAdd("IUserManagerProxy", () -> new IUserManagerProxy());
            tryAdd("RestrictionsManagerStub", () -> new RestrictionsManagerStub());
            tryAdd("IMediaSessionManagerProxy", () -> new IMediaSessionManagerProxy());
            tryAdd("IAudioServiceProxy", () -> new IAudioServiceProxy());
            tryAdd("ISensorPrivacyManagerProxy", () -> new ISensorPrivacyManagerProxy());
            tryAdd("ContentResolverProxy", () -> new ContentResolverProxy());
            tryAdd("SystemLibraryProxy", () -> new SystemLibraryProxy());
            tryAdd("ReLinkerProxy", () -> new ReLinkerProxy());
            tryAdd("WorkManagerProxy", () -> new WorkManagerProxy());
            tryAdd("MediaRecorderProxy", () -> new MediaRecorderProxy());
            tryAdd("AudioRecordProxy", () -> new AudioRecordProxy());
            tryAdd("IMiuiSecurityManagerProxy", () -> new IMiuiSecurityManagerProxy());
            tryAdd("ISettingsProviderProxy", () -> new ISettingsProviderProxy());
            tryAdd("FeatureFlagUtilsProxy", () -> new FeatureFlagUtilsProxy());
            tryAdd("MediaRecorderClassProxy", () -> new MediaRecorderClassProxy());
            tryAdd("SQLiteDatabaseProxy", () -> new SQLiteDatabaseProxy());
            tryAdd("ClassLoaderProxy", () -> new ClassLoaderProxy());
            tryAdd("FileSystemProxy", () -> new FileSystemProxy());
            tryAdd("LevelDbProxy", () -> new LevelDbProxy());
            tryAdd("AudioPermissionProxy", () -> new AudioPermissionProxy());
            tryAdd("ILocationManagerProxy", () -> new ILocationManagerProxy());
            tryAdd("IStorageManagerProxy", () -> new IStorageManagerProxy());
            tryAdd("ILauncherAppsProxy", () -> new ILauncherAppsProxy());
            tryAdd("IAccessibilityManagerProxy", () -> new IAccessibilityManagerProxy());
            tryAdd("ITelephonyRegistryProxy", () -> new ITelephonyRegistryProxy());
            tryAdd("IDevicePolicyManagerProxy", () -> new IDevicePolicyManagerProxy());
            tryAdd("IAccountManagerProxy", () -> new IAccountManagerProxy());
                    tryAdd("IAttributionSourceProxy", () -> new IAttributionSourceProxy());
        tryAdd("IContentProviderProxy", () -> new IContentProviderProxy());
        tryAdd("ISettingsSystemProxy", () -> new ISettingsSystemProxy());
        tryAdd("ISystemSensorManagerProxy", () -> new ISystemSensorManagerProxy());
        
        
        tryAdd("IXiaomiAttributionSourceProxy", () -> new IXiaomiAttributionSourceProxy());
        tryAdd("IXiaomiSettingsProxy", () -> new IXiaomiSettingsProxy());
        tryAdd("IXiaomiMiuiServicesProxy", () -> new IXiaomiMiuiServicesProxy());
            tryAdd("IPhoneSubInfoProxy", () -> new IPhoneSubInfoProxy());
            tryAdd("IMediaRouterServiceProxy", () -> new IMediaRouterServiceProxy());
            tryAdd("IPowerManagerProxy", () -> new IPowerManagerProxy());
            tryAdd("IContextHubServiceProxy", () -> new IContextHubServiceProxy());
            
            tryAdd("IVibratorServiceProxy", () -> new IVibratorServiceProxy());
            tryAdd("IPersistentDataBlockServiceProxy", () -> new IPersistentDataBlockServiceProxy());
            tryAdd("AppInstrumentation", () -> AppInstrumentation.get());
            
            tryAdd("IWifiManagerProxy", () -> new IWifiManagerProxy());
            tryAdd("IWifiScannerProxy", () -> new IWifiScannerProxy());
            // Install in the guest attach path before Application.onCreate and
            // libraries such as Cronet can reach the privileged Binder APIs.
            tryAdd("INetworkManagementServiceProxy", () -> new INetworkManagementServiceProxy());
            tryAdd("INetworkPolicyManagerProxy", () -> new INetworkPolicyManagerProxy());
            tryAdd("IJobSchedulerProxy", () -> new IJobSchedulerProxy());
            tryAdd("IClipboardProxy", () -> new IClipboardProxy());
            tryAdd("IInputMethodManagerProxy", () -> new IInputMethodManagerProxy());
            tryAdd("ILocaleManagerProxy", () -> new ILocaleManagerProxy());
            tryAdd("IRoleManagerProxy", () -> new IRoleManagerProxy());
            tryAdd("ApkAssetsProxy", () -> new ApkAssetsProxy());
            tryAdd("ResourcesManagerProxy", () -> new ResourcesManagerProxy());
            
            if (BuildCompat.isS()) {
                tryAdd("IActivityClientProxy", () -> new IActivityClientProxy(null));
            }
            
            if (BuildCompat.isS()) {
                tryAdd("ISensitiveContentProtectionManagerProxy", () -> new ISensitiveContentProtectionManagerProxy());
            }
            
            if (BuildCompat.isR()) {
                tryAdd("IPermissionManagerProxy", () -> new IPermissionManagerProxy());
            }
            
            if (BuildCompat.isQ()) {
                tryAdd("IActivityTaskManagerProxy", () -> new IActivityTaskManagerProxy());
            }
            
            if (BuildCompat.isPie()) {
                tryAdd("ISystemUpdateProxy", () -> new ISystemUpdateProxy());
            }
            
            if (BuildCompat.isOreo()) {
                tryAdd("IAutofillManagerProxy", () -> new IAutofillManagerProxy());
                tryAdd("IDeviceIdentifiersPolicyProxy", () -> new IDeviceIdentifiersPolicyProxy());
                tryAdd("IStorageStatsManagerProxy", () -> new IStorageStatsManagerProxy());
            }
            
            if (BuildCompat.isN_MR1()) {
                tryAdd("IShortcutManagerProxy", () -> new IShortcutManagerProxy());
            }
            
            
            if (BuildCompat.isM()) {
                tryAdd("IFingerprintManagerProxy", () -> new IFingerprintManagerProxy());
                tryAdd("IGraphicsStatsProxy", () -> new IGraphicsStatsProxy());
            }
            

        }
        injectAll();
        top.niunaijun.blackbox.ColdStartProbe.span(
                BlackBoxCore.getAppPackageName(), "hook_init", probeStart,
                "injectors=" + mInjectors.size()
                        + " process=" + BlackBoxCore.getAppProcessName());
    }

    public void checkEnv(Class<?> clazz) {
        IInjectHook iInjectHook = mInjectors.get(clazz);
        if (iInjectHook != null && iInjectHook.isBadEnv()) {
            Log.d(TAG, "checkEnv: " + clazz.getSimpleName() + " is bad env");
            iInjectHook.injectHook();
        }
    }

    public void checkAll() {
        for (Class<?> aClass : mInjectors.keySet()) {
            IInjectHook iInjectHook = mInjectors.get(aClass);
            if (iInjectHook != null && iInjectHook.isBadEnv()) {
                Log.d(TAG, "checkEnv: " + aClass.getSimpleName() + " is bad env");
                iInjectHook.injectHook();
            }
        }
    }

    void addInjector(IInjectHook injectHook) {
        mInjectors.put(injectHook.getClass(), injectHook);
    }

    /**
     * Constructs and registers one injector, skipping it when its target
     * service is unreachable in this process. In an isolated stub process
     * several system services are not published to the isolated uid and
     * their proxy constructors throw; that must not kill the guest child
     * process before it can bind.
     */
    /**
     * Injectors an isolated guest child process needs to bind its
     * Application and service. Isolated uid processes cannot reach most
     * system services anyway; constructing the full injector set there
     * only delays the bind (under load past the caller's child-process
     * timeout, which then falls back and drops the connection).
     */
    private static final java.util.Set<String> ISOLATED_INJECTORS = new java.util.HashSet<>(
            java.util.Arrays.asList(
                    "OsStub", "IActivityManagerProxy", "IPackageManagerProxy",
                    "HCallbackProxy", "IAppOpsManagerProxy", "ContentServiceStub",
                    "IWindowManagerProxy", "ContentResolverProxy",
                    "SystemLibraryProxy", "ReLinkerProxy", "SQLiteDatabaseProxy",
                    "ClassLoaderProxy", "FileSystemProxy", "LevelDbProxy",
                    "IStorageManagerProxy", "IAttributionSourceProxy",
                    "IContentProviderProxy", "ISettingsProviderProxy",
                    "ISettingsSystemProxy", "AppInstrumentation",
                    "INetworkManagementServiceProxy", "INetworkPolicyManagerProxy",
                    "ApkAssetsProxy", "ResourcesManagerProxy",
                    "IActivityClientProxy", "IPermissionManagerProxy",
                    "IActivityTaskManagerProxy", "IDisplayManagerProxy",
                    "ILocationManagerProxy", "IAccountManagerProxy",
                    "IJobSchedulerProxy", "IAudioServiceProxy",
                    "IUserManagerProxy", "IPowerManagerProxy"));

    void tryAdd(String name, java.util.function.Supplier<IInjectHook> supplier) {
        if (top.niunaijun.blackbox.BlackBoxCore.isIsolatedProcess()
                && !ISOLATED_INJECTORS.contains(name)) {
            return;
        }
        try {
            IInjectHook hook = supplier.get();
            if (hook != null) addInjector(hook);
        } catch (Throwable error) {
            Slog.w(TAG, "injector unavailable in this process, skipping: " + error);
        }
    }

    void injectAll() {
        for (IInjectHook value : mInjectors.values()) {
            try {
                Slog.d(TAG, "hook: " + value);
                value.injectHook();
            } catch (Exception e) {
                Slog.d(TAG, "hook error: " + value);
                
                handleHookError(value, e);
            }
        }
    }

    
    private void handleHookError(IInjectHook hook, Exception e) {
        String hookName = hook.getClass().getSimpleName();
        
        
        Slog.e(TAG, "Hook failed: " + hookName + " - " + e.getMessage(), e);
        
        
        if (hookName.contains("ActivityManager") || 
            hookName.contains("PackageManager") ||
            hookName.contains("WebView") ||
            hookName.contains("ContentProvider")) {
            
            Slog.w(TAG, "Critical hook failed: " + hookName + ", attempting recovery");
            
            try {
                
                if (hook.isBadEnv()) {
                    Slog.d(TAG, "Attempting to recover hook: " + hookName);
                    hook.injectHook();
                }
            } catch (Exception recoveryException) {
                Slog.e(TAG, "Hook recovery failed: " + hookName, recoveryException);
            }
        }
    }

    
    public boolean areCriticalHooksInstalled() {
        String[] criticalHooks = {
            "IActivityManagerProxy",
            "IPackageManagerProxy",
            "IContentProviderProxy"
        };
        
        for (String hookName : criticalHooks) {
            boolean found = false;
            for (Class<?> hookClass : mInjectors.keySet()) {
                if (hookClass.getSimpleName().equals(hookName)) {
                    found = true;
                    break;
                }
            }
            if (!found) {
                Slog.w(TAG, "Critical hook missing: " + hookName);
                return false;
            }
        }
        
        Slog.d(TAG, "All critical hooks are installed");
        return true;
    }

    
    public void reinitializeHooks() {
        Slog.d(TAG, "Reinitializing all hooks");
        
        
        mInjectors.clear();
        
        
        init();
        
        Slog.d(TAG, "Hook reinitialization completed");
    }
}
