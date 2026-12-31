package top.niunaijun.blackbox.fake.service;

import android.content.Context;
import android.os.IBinder;

import java.lang.reflect.Method;

import black.android.os.BRServiceManager;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.utils.Slog;

/**
 * Guest LocaleManager identity rewrite. The platform requires
 * READ_APP_SPECIFIC_LOCALES to read another package's locales; a guest
 * asking for its own package under the host UID is rejected with
 * SecurityException, which some guests let crash the main thread. Rewrite
 * the package argument to the host package so the answer is the real
 * host/container locale state, and absorb writes the same way.
 */
public class ILocaleManagerProxy extends BinderInvocationStub {
    public static final String TAG = "ILocaleManagerProxy";

    public ILocaleManagerProxy() {
        super(BRServiceManager.get().getService(Context.LOCALE_SERVICE));
    }

    @Override
    protected Object getWho() {
        try {
            IBinder binder = BRServiceManager.get().getService(Context.LOCALE_SERVICE);
            Class<?> stub = Class.forName("android.app.ILocaleManager$Stub");
            return stub.getMethod("asInterface", IBinder.class).invoke(null, binder);
        } catch (Throwable e) {
            Slog.w(TAG, "ILocaleManager unavailable", e);
            return null;
        }
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService(Context.LOCALE_SERVICE);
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
            Slog.w(TAG, "Absorbed locale SecurityException " + method.getName(), e);
            Class<?> rt = method.getReturnType();
            if (rt == boolean.class) return false;
            if (rt == int.class) return 0;
            return null;
        }
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }
}
