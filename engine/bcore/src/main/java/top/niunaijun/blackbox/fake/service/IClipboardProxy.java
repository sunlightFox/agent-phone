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
 * Guest Clipboard identity rewrite (final25 matrix: previously uncovered).
 *
 * <p>Every IClipboard call carries the calling package name
 * (getPrimaryClip/setPrimaryClip/hasPrimaryClip/
 * addPrimaryClipChangedListener/...). The clipboard service validates
 * that package against the calling UID and also gates reads on the
 * OP_READ_CLIPBOARD app-op for that package/UID pair. A guest presenting
 * its own package under the host UID fails that check
 * (SecurityException / empty clip), so copy-paste inside guests broke
 * or crashed depending on the caller.
 *
 * <p>Rewrite the guest package argument to the host package the process
 * really runs under and forward: the clip is then the real host-user
 * clipboard (same user, same device — the truthful shared clipboard),
 * and the platform still applies its focus/app-op rules. A residual
 * SecurityException is absorbed with the ordinary failure value
 * (null clip / false) instead of reaching the guest.
 */
public class IClipboardProxy extends BinderInvocationStub {
    public static final String TAG = "IClipboardProxy";

    public IClipboardProxy() {
        super(BRServiceManager.get().getService(Context.CLIPBOARD_SERVICE));
    }

    @Override
    protected Object getWho() {
        try {
            IBinder binder = BRServiceManager.get().getService(Context.CLIPBOARD_SERVICE);
            if (binder == null) return null;
            Class<?> stub = Class.forName("android.content.IClipboard$Stub");
            return stub.getMethod("asInterface", IBinder.class).invoke(null, binder);
        } catch (Throwable e) {
            Slog.w(TAG, "IClipboard unavailable", e);
            return null;
        }
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService(Context.CLIPBOARD_SERVICE);
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        IdentityAbsorptionPolicy.rewriteGuestPackage(args,
                BActivityThread.getAppPackageName(), BlackBoxCore.getHostPkg());
        try {
            return super.invoke(proxy, method, args);
        } catch (Throwable e) {
            Throwable cause = IdentityAbsorptionPolicy.unwrap(e);
            if (cause instanceof SecurityException) {
                Slog.w(TAG, "Absorbed clipboard SecurityException " + method.getName(),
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
