package top.niunaijun.blackbox.fake.service;

import android.content.Context;

import java.lang.reflect.Method;

import black.android.app.BRIAlarmManagerStub;
import black.android.os.BRServiceManager;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;
import top.niunaijun.blackbox.utils.Slog;


public class IAlarmManagerProxy extends BinderInvocationStub {

    public IAlarmManagerProxy() {
        super(BRServiceManager.get().getService(Context.ALARM_SERVICE));
    }

    @Override
    protected Object getWho() {
        return BRIAlarmManagerStub.get().asInterface(BRServiceManager.get().getService(Context.ALARM_SERVICE));
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService(Context.ALARM_SERVICE);
    }

    @ProxyMethod("set")
    public static class Set extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return 0;
        }
    }

    /**
     * Unhooked alarm queries (canScheduleExactAlarms(pkg, userId),
     * getNextAlarmClock, remove) validate the presented package against
     * the calling UID. Rewrite guest package to host identity and
     * forward; absorb a residual SecurityException as the ordinary
     * failure value. Scheduling itself stays absorbed by the set hook.
     */
    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        IdentityAbsorptionPolicy.rewriteGuestPackage(args,
                BActivityThread.getAppPackageName(), BlackBoxCore.getHostPkg());
        try {
            return super.invoke(proxy, method, args);
        } catch (Throwable e) {
            Throwable cause = IdentityAbsorptionPolicy.unwrap(e);
            if (cause instanceof SecurityException) {
                Slog.w("IAlarmManagerProxy",
                        "Absorbed alarm SecurityException " + method.getName(),
                        (SecurityException) cause);
                return IdentityAbsorptionPolicy.safeDefault(method.getReturnType());
            }
            throw cause;
        }
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }
}
