package top.niunaijun.blackbox.fake.service;

import android.os.IBinder;
import android.util.Log;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

import black.android.os.BRServiceManager;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;

/** Shared Binder proxy for the two privileged network policy system services. */
abstract class NetworkPolicyServiceProxy extends BinderInvocationStub {
    private static final String TAG = "NetworkPolicyProxy";
    private final String serviceName;

    NetworkPolicyServiceProxy(String serviceName) {
        super(getBinderSafely(serviceName));
        this.serviceName = serviceName;
    }

    private static IBinder getBinderSafely(String name) {
        try {
            return BRServiceManager.get().getService(name);
        } catch (Throwable error) {
            Log.w(TAG, "Unable to resolve service " + name, error);
            return null;
        }
    }

    @Override
    protected Object getWho() {
        IBinder binder;
        try {
            binder = BRServiceManager.get().getService(serviceName);
            if (binder == null) {
                Log.w(TAG, "Service unavailable, proxy not installed: " + serviceName);
                return null;
            }
            return asInterface(binder);
        } catch (Throwable error) {
            Log.w(TAG, "Unable to create " + serviceName + " interface proxy", error);
            return null;
        }
    }

    protected abstract Object asInterface(IBinder binder) throws Throwable;

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService(serviceName);
        Log.i(TAG, "Installed guest proxy for " + serviceName);
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        NetworkPolicyMethodPolicy.Action action = NetworkPolicyMethodPolicy.classify(method.getName());
        if (action == NetworkPolicyMethodPolicy.Action.ABSORB_SETTER) {
            Log.i(TAG, "Absorbed privileged setter " + guestIdentity()
                    + " service=" + serviceName
                    + " method=" + method.getName() + " args=" + summarize(args));
            return NetworkPolicyMethodPolicy.noChangeValue(method.getReturnType());
        }
        if (action == NetworkPolicyMethodPolicy.Action.READ_THROUGH) {
            try {
                return method.invoke(getBase(), args);
            } catch (InvocationTargetException wrapped) {
                Throwable cause = wrapped.getCause();
                if (cause instanceof SecurityException) {
                    Log.w(TAG, "Read denied, using conservative default " + guestIdentity()
                            + " service=" + serviceName
                            + " method=" + method.getName() + " args=" + summarize(args));
                    return NetworkPolicyMethodPolicy.noChangeValue(method.getReturnType());
                }
                throw cause;
            } catch (SecurityException denied) {
                Log.w(TAG, "Read denied, using conservative default " + guestIdentity()
                        + " service=" + serviceName
                        + " method=" + method.getName() + " args=" + summarize(args));
                return NetworkPolicyMethodPolicy.noChangeValue(method.getReturnType());
            }
        }
        try {
            return super.invoke(proxy, method, args);
        } catch (SecurityException denied) {
            if (!NetworkPolicyMethodPolicy.shouldAbsorbPassThroughSecurityException(method.getName())) {
                throw denied;
            }
            Log.w(TAG, "Pass-through denied, using conservative default " + guestIdentity()
                    + " service=" + serviceName
                    + " method=" + method.getName() + " args=" + summarize(args));
            return NetworkPolicyMethodPolicy.noChangeValue(method.getReturnType());
        }
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    private static String guestIdentity() {
        String packageName;
        int configuredUid = -1;
        int virtualBuid = -1;
        int userId = -1;
        try {
            packageName = BActivityThread.getAppPackageName();
            top.niunaijun.blackbox.entity.AppConfig config = BActivityThread.getAppConfig();
            if (config != null) {
                configuredUid = config.uid;
                virtualBuid = config.buid;
                userId = config.userId;
            }
        } catch (Throwable ignored) {
            packageName = null;
        }
        return "pkg=" + (packageName == null ? "unknown" : packageName)
                + " hostUid=" + android.os.Process.myUid()
                + " configuredUid=" + configuredUid + " guestBuid=" + virtualBuid
                + " userId=" + userId;
    }

    private static String summarize(Object[] args) {
        if (args == null || args.length == 0) return "[]";
        StringBuilder summary = new StringBuilder("[");
        int limit = Math.min(args.length, 8);
        for (int i = 0; i < limit; i++) {
            if (i > 0) summary.append(',');
            Object value = args[i];
            if (value == null) {
                summary.append("null");
            } else if (value instanceof Number || value instanceof Boolean || value instanceof Character) {
                summary.append(value);
            } else if (value instanceof String) {
                String text = ((String) value).replace('\n', ' ').replace('\r', ' ');
                summary.append('"').append(text, 0, Math.min(text.length(), 80)).append('"');
            } else {
                summary.append(value.getClass().getSimpleName());
            }
        }
        if (args.length > limit) summary.append(",…");
        return summary.append(']').toString();
    }
}
