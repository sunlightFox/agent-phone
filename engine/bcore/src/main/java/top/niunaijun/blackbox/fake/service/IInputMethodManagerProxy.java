package top.niunaijun.blackbox.fake.service;

import android.content.Context;
import android.os.IBinder;

import java.lang.reflect.Method;

import black.android.os.BRServiceManager;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.utils.AttributionSourceUtils;
import top.niunaijun.blackbox.utils.Slog;

/**
 * Guest InputMethodManager identity absorption (final25 matrix: the proxy
 * class existed but was never installed in HookManager and its getWho()
 * returned the raw binder, so no hook could ever run).
 *
 * <p>IME calls (startInputOrWindowGainedFocus, showSoftInput,
 * hideSoftInput, ...) are validated against the window token's owning
 * UID and, on newer releases, an AttributionSource carrying the guest
 * package/virtual UID. Under the host UID that source identity does not
 * match the caller and the service can reject the call, leaving guests
 * without a keyboard or crashing the input path. Rewrite the guest
 * package argument and any AttributionSource to the host identity and
 * forward; absorb a residual SecurityException as the ordinary failure
 * value (false = input not shown/started).
 */
public class IInputMethodManagerProxy extends BinderInvocationStub {
    public static final String TAG = "IInputMethodManagerProxy";

    public IInputMethodManagerProxy() {
        super(BRServiceManager.get().getService(Context.INPUT_METHOD_SERVICE));
    }

    @Override
    protected Object getWho() {
        try {
            IBinder binder = BRServiceManager.get().getService(Context.INPUT_METHOD_SERVICE);
            if (binder == null) return null;
            Class<?> stub = Class.forName("android.view.inputmethod.IInputMethodManager$Stub");
            return stub.getMethod("asInterface", IBinder.class).invoke(null, binder);
        } catch (Throwable e) {
            Slog.w(TAG, "IInputMethodManager unavailable", e);
            return null;
        }
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService(Context.INPUT_METHOD_SERVICE);
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        IdentityAbsorptionPolicy.rewriteGuestPackage(args,
                BActivityThread.getAppPackageName(), BlackBoxCore.getHostPkg());
        AttributionSourceUtils.fixAttributionSourceInArgs(args);
        try {
            return super.invoke(proxy, method, args);
        } catch (Throwable e) {
            Throwable cause = IdentityAbsorptionPolicy.unwrap(e);
            if (cause instanceof SecurityException) {
                Slog.w(TAG, "Absorbed IME SecurityException " + method.getName(),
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
