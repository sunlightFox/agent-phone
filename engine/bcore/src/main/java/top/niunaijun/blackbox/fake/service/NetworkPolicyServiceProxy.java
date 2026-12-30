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
    /**
     * Shared across both services and all guest processes in this process:
     * evidence lines are first-occurrence plus at most one per interval per
     * (service, method, outcome), so logging never enters the getter hot
     * path. Check the limiter before formatting anything.
     */
    private static final NetworkPolicyGetterDiff.RateLimiter LOG_LIMITER =
            new NetworkPolicyGetterDiff.RateLimiter();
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
            // Absorption semantics unchanged; only the log line is throttled.
            long suppressed = LOG_LIMITER.tryAcquire(
                    serviceName + "|setter|" + method.getName(), System.currentTimeMillis());
            if (suppressed >= 0) {
                Log.i(TAG, "Absorbed privileged setter " + guestIdentity()
                        + " service=" + serviceName
                        + " method=" + method.getName() + " args=" + summarize(args)
                        + " suppressed=" + suppressed);
            }
            return NetworkPolicyMethodPolicy.noChangeValue(method.getReturnType());
        }
        if (action == NetworkPolicyMethodPolicy.Action.READ_THROUGH) {
            // Field-by-field real pass-through: the host value (or its
            // failure) reaches the guest unchanged; evidence only records
            // method, declared return type, bounded value and exception
            // class so the same getter can be diffed against the host.
            try {
                Object result = method.invoke(getBase(), args);
                logGetterEvidence(method, args,
                        result == null ? NetworkPolicyGetterDiff.Outcome.NULL_VALUE
                                : NetworkPolicyGetterDiff.Outcome.VALUE,
                        result, null);
                return result;
            } catch (InvocationTargetException wrapped) {
                Throwable cause = wrapped.getCause() == null ? wrapped : wrapped.getCause();
                if (cause instanceof SecurityException) {
                    Object fallback = NetworkPolicyMethodPolicy.noChangeValue(method.getReturnType());
                    logGetterEvidence(method, args,
                            NetworkPolicyGetterDiff.Outcome.DEFAULTED_SECURITY, fallback, cause);
                    return fallback;
                }
                logGetterEvidence(method, args,
                        NetworkPolicyGetterDiff.Outcome.RETHROWN, null, cause);
                throw cause;
            } catch (SecurityException denied) {
                Object fallback = NetworkPolicyMethodPolicy.noChangeValue(method.getReturnType());
                logGetterEvidence(method, args,
                        NetworkPolicyGetterDiff.Outcome.DEFAULTED_SECURITY, fallback, denied);
                return fallback;
            }
        }
        try {
            return super.invoke(proxy, method, args);
        } catch (SecurityException denied) {
            if (!NetworkPolicyMethodPolicy.shouldAbsorbPassThroughSecurityException(method.getName())) {
                throw denied;
            }
            long suppressed = LOG_LIMITER.tryAcquire(
                    serviceName + "|passthrough_denied|" + method.getName(),
                    System.currentTimeMillis());
            if (suppressed >= 0) {
                Log.w(TAG, "Pass-through denied, using conservative default " + guestIdentity()
                        + " service=" + serviceName
                        + " method=" + method.getName() + " args=" + summarize(args)
                        + " suppressed=" + suppressed);
            }
            return NetworkPolicyMethodPolicy.noChangeValue(method.getReturnType());
        }
    }

    private void logGetterEvidence(Method method, Object[] args,
                                   NetworkPolicyGetterDiff.Outcome outcome,
                                   Object value, Throwable error) {
        long suppressed = LOG_LIMITER.tryAcquire(
                serviceName + "|getter|" + method.getName() + "|" + outcome.name(),
                System.currentTimeMillis());
        if (suppressed < 0) return;
        String line = NetworkPolicyGetterDiff.formatEvidence(
                serviceName, method.getName(), method.getReturnType(), outcome, value, error,
                suppressed)
                + " args=" + summarize(args) + " " + guestIdentity();
        if (outcome == NetworkPolicyGetterDiff.Outcome.VALUE
                || outcome == NetworkPolicyGetterDiff.Outcome.NULL_VALUE) {
            Log.i(TAG, line);
        } else {
            Log.w(TAG, line);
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
