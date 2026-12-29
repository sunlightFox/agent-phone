package top.niunaijun.blackbox.fake.service;

import android.os.IBinder;
import android.os.IInterface;
import android.view.WindowManager;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicInteger;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.EngineDiag;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;

/**
 * Window-session hook. Offscreen route (old container v0.4.72, mode
 * "1b-relayout"): the guest Activity is launched on the default display
 * and its window is redirected here, in the guest process, to the
 * leased VirtualDisplay. Main windows get displayId=VD, type=2030,
 * token=null, FLAG_NOT_FOCUSABLE; sub/follow windows (Dialog/Popup/
 * Toast/IME) follow display-only so parent links survive, with one
 * retry on the original display if WMS rejects them on the VD.
 * relayout MUST re-assert the rewrite synchronously: PhoneWindow
 * relayouts carry the original attrs, and without re-assertion WMS
 * moves the window back / rejects it (the v0.4.72 root cause).
 * Main windows never fall back to the physical screen.
 */
public class IWindowSessionProxy extends BinderInvocationStub {
    public static final String TAG = "WindowSessionStub";

    private IInterface mSession;

    public IWindowSessionProxy(IInterface session) {
        super(session.asBinder());
        mSession = session;
    }

    @Override
    protected Object getWho() {
        return mSession;
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    @Override
    public Object getProxyInvocation() {
        return super.getProxyInvocation();
    }

    // Per-window applied rewrite, keyed by IWindow binder, for relayout
    // re-assertion. Bounded LRU; remove/removeImmediate clear entries.
    static final class Applied {
        int type; IBinder token; boolean notFocusable; int displayId;
        Applied(int t, IBinder tok, boolean nf, int display) {
            type = t; token = tok; notFocusable = nf; displayId = display;
        }
    }
    static final int APPLIED_CAP = 64;
    static final java.util.Map<IBinder, Applied> APPLIED =
            java.util.Collections.synchronizedMap(
                    new java.util.LinkedHashMap<IBinder, Applied>(16, 0.75f, true) {
                        @Override
                        protected boolean removeEldestEntry(java.util.Map.Entry<IBinder, Applied> e) {
                            return size() > APPLIED_CAP;
                        }
                    });
    static final AtomicInteger RELAYOUT_LOGS = new AtomicInteger();
    static final AtomicInteger STALE_RELAYOUT_LOGS = new AtomicInteger();

    private static IBinder windowBinder(Object[] args) {
        if (args.length == 0 || args[0] == null) return null;
        if (args[0] instanceof IBinder) return (IBinder) args[0];
        if (args[0] instanceof IInterface) return ((IInterface) args[0]).asBinder();
        return null;
    }

    @ProxyMethod("addToDisplay")
    public static class AddToDisplay extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            int lpIndex = -1;
            WindowManager.LayoutParams lp = null;
            for (int i = 0; i < args.length; i++) {
                if (args[i] instanceof WindowManager.LayoutParams) {
                    lp = (WindowManager.LayoutParams) args[i];
                    lpIndex = i;
                    lp.packageName = BlackBoxCore.getHostPkg();
                    if (BlackBoxCore.get().isDisableFlagSecure()) {
                        lp.flags &= ~WindowManager.LayoutParams.FLAG_SECURE;
                    }
                }
            }
            OffscreenDisplay.Entry entry = OffscreenDisplay.entry();
            int target = entry == null ? -1 : entry.displayId;
            int origType = lp == null ? -1 : lp.type;
            Object origDisplay = (lpIndex >= 0 && lpIndex + 2 < args.length)
                    ? args[lpIndex + 2] : null;
            int kind = lp == null ? OffscreenDisplay.KIND_NONE
                    : OffscreenDisplay.kindOf(lp.type);
            boolean mainWin = kind == OffscreenDisplay.KIND_MAIN;
            boolean followWin = kind == OffscreenDisplay.KIND_SUB
                    || kind == OffscreenDisplay.KIND_FOLLOW;
            boolean redirect = target > 0 && lp != null
                    && kind != OffscreenDisplay.KIND_NONE
                    && lpIndex + 2 < args.length
                    && args[lpIndex + 2] instanceof Integer;
            if (redirect && followWin) {
                args[lpIndex + 2] = target;
            } else if (redirect) {
                args[lpIndex + 2] = target;
                lp.type = 2030;
                lp.token = null;
                lp.flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
                IBinder wb = windowBinder(args);
                if (wb != null) APPLIED.put(wb, new Applied(lp.type, lp.token, true, target));
            }
            try {
                Object result = method.invoke(who, args);
                if (!redirect && mainWin && result instanceof Integer
                        && ((Integer) result).intValue() >= 0
                        && origDisplay instanceof Integer) {
                    OffscreenDisplay.lastAppliedDisplay = (Integer) origDisplay;
                    OffscreenDisplay.lastAppliedPkg = OffscreenDisplay.guestPkg();
                    OffscreenDisplay.lastAppliedAtMs = System.currentTimeMillis();
                }
                if (redirect) {
                    EngineDiag.log("offscreen", "stage=window_add kind=" + kind
                            + " type=" + origType + "->" + lp.type
                            + " display=" + origDisplay + "->" + target
                            + " result=" + result
                            + " guest=" + OffscreenDisplay.guestPkg()
                            + " pid=" + android.os.Process.myPid());
                    if (mainWin && result instanceof Integer
                            && ((Integer) result).intValue() >= 0) {
                        OffscreenDisplay.lastAppliedDisplay = target;
                        OffscreenDisplay.lastAppliedPkg = OffscreenDisplay.guestPkg();
                        OffscreenDisplay.lastAppliedAtMs = System.currentTimeMillis();
                    }
                }
                // WMS rejects sub/follow windows on a VD mostly via a
                // negative return code, not an exception. Retry once on
                // the original display; main windows never fall back.
                if (redirect && followWin
                        && result instanceof Integer
                        && ((Integer) result).intValue() < 0
                        && origDisplay instanceof Integer
                        && ((Integer) origDisplay).intValue() != target) {
                    args[lpIndex + 2] = origDisplay;
                    EngineDiag.log("offscreen", "stage=window_follow_fallback result=" + result
                            + " type=" + origType + " display->" + origDisplay
                            + " guest=" + OffscreenDisplay.guestPkg());
                    return method.invoke(who, args);
                }
                return result;
            } catch (InvocationTargetException e) {
                Throwable c = e.getCause() != null ? e.getCause() : e;
                if (redirect) {
                    EngineDiag.log("offscreen", "stage=window_add_failed kind=" + kind
                            + " type=" + origType + "->" + lp.type
                            + " display=" + origDisplay + "->" + target
                            + " guest=" + OffscreenDisplay.guestPkg(), c);
                }
                if (redirect && followWin && origDisplay instanceof Integer) {
                    args[lpIndex + 2] = origDisplay;
                    EngineDiag.log("offscreen", "stage=window_follow_fallback type=" + origType
                            + " display->" + origDisplay
                            + " guest=" + OffscreenDisplay.guestPkg());
                    return method.invoke(who, args);
                }
                throw e;
            }
        }
    }

    @ProxyMethod("addToDisplayAsUser")
    public static class AddToDisplayAsUser extends AddToDisplay {
    }

    @ProxyMethod("relayout")
    public static class Relayout extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            WindowManager.LayoutParams lp = null;
            for (Object arg : args) {
                if (arg instanceof WindowManager.LayoutParams) {
                    lp = (WindowManager.LayoutParams) arg;
                    if (BlackBoxCore.get().isDisableFlagSecure()) {
                        lp.flags &= ~WindowManager.LayoutParams.FLAG_SECURE;
                    }
                }
            }
            // Synchronous re-assertion (v0.4.72 root cause): relayout may
            // carry PhoneWindow's original type/token/flags.
            IBinder wb = windowBinder(args);
            Applied ap = wb == null ? null : APPLIED.get(wb);
            boolean reasserted = false;
            if (ap != null) {
                int cur = OffscreenDisplay.targetDisplayId();
                if (cur != ap.displayId && STALE_RELAYOUT_LOGS.incrementAndGet() <= 8) {
                    EngineDiag.log("offscreen", "stage=window_relayout_stale_config"
                            + " appliedDisplay=" + ap.displayId + " currentTarget=" + cur
                            + " guest=" + OffscreenDisplay.guestPkg()
                            + " (reassert until window recreate)");
                }
                if (lp != null) {
                    lp.type = ap.type;
                    lp.token = ap.token;
                    if (ap.notFocusable)
                        lp.flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
                    reasserted = true;
                }
            }
            int n = RELAYOUT_LOGS.incrementAndGet();
            try {
                Object result = method.invoke(who, args);
                // Throttled: logging every reasserted relayout janks the
                // guest main thread during scroll/IME relayouts.
                if (reasserted && (n <= 8 || n % 100 == 0)) {
                    EngineDiag.log("offscreen", "stage=window_relayout n=" + n
                            + " type=" + (lp == null ? -1 : lp.type)
                            + " display=" + ap.displayId + " result=" + result
                            + " guest=" + OffscreenDisplay.guestPkg());
                }
                return result;
            } catch (InvocationTargetException e) {
                Throwable c = e.getCause() != null ? e.getCause() : e;
                if (reasserted) {
                    EngineDiag.log("offscreen", "stage=window_relayout_failed n=" + n
                            + " type=" + (lp == null ? -1 : lp.type)
                            + " guest=" + OffscreenDisplay.guestPkg(), c);
                }
                throw e;
            }
        }
    }

    @ProxyMethod("remove")
    public static class Remove extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            IBinder wb = windowBinder(args);
            if (wb != null) APPLIED.remove(wb);
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("removeImmediate")
    public static class RemoveImmediate extends Remove {
    }
}
