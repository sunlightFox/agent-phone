package top.niunaijun.blackbox.fake.service;

import android.content.Context;
import android.os.IBinder;

import java.lang.reflect.Method;
import java.util.Collections;

import black.android.os.BRServiceManager;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.utils.Slog;

/**
 * Guest RoleManager identity rewrite. RoleService.isRoleHeld runs
 * AppOpsManager.checkPackage(packageName, callingUid); a guest asking
 * about its own package under the host UID is rejected with
 * SecurityException ("Package X does not belong to <host uid>"), which
 * guests may let crash the main thread during startup. Rewrite the
 * guest package argument to the host package so the answer reflects the
 * real container identity, and absorb any residual SecurityException
 * with a bounded default instead of crashing the guest.
 */
public class IRoleManagerProxy extends BinderInvocationStub {
    public static final String TAG = "IRoleManagerProxy";

    public IRoleManagerProxy() {
        super(BRServiceManager.get().getService(Context.ROLE_SERVICE));
    }

    @Override
    protected Object getWho() {
        try {
            IBinder binder = BRServiceManager.get().getService(Context.ROLE_SERVICE);
            Class<?> stub = Class.forName("android.app.role.IRoleManager$Stub");
            return stub.getMethod("asInterface", IBinder.class).invoke(null, binder);
        } catch (Throwable e) {
            Slog.w(TAG, "IRoleManager unavailable", e);
            return null;
        }
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService(Context.ROLE_SERVICE);
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        if (args != null) {
            String guest = BActivityThread.getAppPackageName();
            for (int i = 0; i < args.length; i++) {
                if (args[i] instanceof String && guest != null && guest.equals(args[i])) {
                    args[i] = BlackBoxCore.getHostPkg();
                }
            }
        }
        try {
            return super.invoke(proxy, method, args);
        } catch (SecurityException e) {
            Slog.w(TAG, "Absorbed role SecurityException " + method.getName(), e);
            Class<?> rt = method.getReturnType();
            if (rt == boolean.class) return false;
            if (rt == int.class) return 0;
            if (java.util.List.class.isAssignableFrom(rt)) return Collections.emptyList();
            return null;
        }
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }
}
