package top.niunaijun.blackbox.fake.service;

import android.app.AppOpsManager;
import android.content.Context;
import android.os.IBinder;

import black.android.app.BRAppOpsManager;
import black.android.os.BRServiceManager;
import black.com.android.internal.app.BRIAppOpsServiceStub;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.utils.AttributionSourceUtils;
import top.niunaijun.blackbox.utils.Slog;

/**
 * AppOps passthrough with host identity.
 *
 * <p>The previous implementation answered MODE_ALLOWED to every
 * check/note/start call. That is a fabricated signal: a guest could believe
 * camera/mic/location ops were allowed while the host UID held no such grant
 * (and the underlying API then failed), and permission-state fingerprinting
 * saw an impossible all-allowed profile.
 *
 * <p>Guest processes run under the host UID, so the converged answer is the
 * real AppOps state for the host package/UID: rewrite guest package/UID
 * arguments to the host identity and let the platform decide. When the user
 * grants the container a permission, guest ops for it become allowed through
 * the same mechanism as a native app.
 */
public class IAppOpsManagerProxy extends BinderInvocationStub {
    public static final String TAG = "IAppOpsManagerProxy";

    public IAppOpsManagerProxy() {
        super(BRServiceManager.get().getService(Context.APP_OPS_SERVICE));
    }

    @Override
    protected Object getWho() {
        IBinder call = BRServiceManager.get().getService(Context.APP_OPS_SERVICE);
        return BRIAppOpsServiceStub.get().asInterface(call);
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        if (BRAppOpsManager.get(null)._check_mService() != null) {
            AppOpsManager appOpsManager = (AppOpsManager) BlackBoxCore.getContext().getSystemService(Context.APP_OPS_SERVICE);
            try {
                BRAppOpsManager.get(appOpsManager)._set_mService(getProxyInvocation());
            } catch (Exception e) {
                e.printStackTrace();
            }
        }
        replaceSystemService(Context.APP_OPS_SERVICE);
    }

    @Override
    public Object invoke(Object proxy, java.lang.reflect.Method method, Object[] args) throws Throwable {
        rewriteGuestIdentity(args);
        Object result = super.invoke(proxy, method, args);
        String name = method.getName();
        if (name.startsWith("check") || name.startsWith("note") || name.startsWith("start")) {
            Slog.d(TAG, "SignalDiag appop " + name + " mode=" + result
                    + " guest=" + BActivityThread.getAppPackageName());
        }
        return result;
    }

    private static void rewriteGuestIdentity(Object[] args) {
        if (args == null) return;
        String guestPkg = BActivityThread.getAppPackageName();
        int guestUid = BlackBoxCore.getBUid();
        for (int i = 0; i < args.length; i++) {
            Object arg = args[i];
            if (arg instanceof Integer && guestUid > 0 && (Integer) arg == guestUid) {
                args[i] = BlackBoxCore.getHostUid();
            } else if (arg instanceof String && guestPkg != null && guestPkg.equals(arg)) {
                args[i] = BlackBoxCore.getHostPkg();
            } else if (arg != null && arg.getClass().getName().contains("AttributionSource")) {
                AttributionSourceUtils.fixAttributionSourceUid(arg);
            }
        }
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }
}
