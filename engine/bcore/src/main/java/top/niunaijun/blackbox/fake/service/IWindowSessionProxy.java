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
        String pkg; long epoch; String sessionId;
        Applied(int t, IBinder tok, boolean nf, int display, String guestPkg,
                long leaseEpoch, String leaseSessionId) {
            type = t; token = tok; notFocusable = nf; displayId = display;
            pkg = guestPkg; epoch = leaseEpoch; sessionId = leaseSessionId;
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

    /** Drop per-window state as soon as the package config advances or is cleared. */
    static void pruneApplied(String pkg, OffscreenDisplay.Entry current) {
        if (pkg == null || pkg.isEmpty()) return;
        synchronized (APPLIED) {
            java.util.Iterator<java.util.Map.Entry<IBinder, Applied>> iterator = APPLIED.entrySet().iterator();
            while (iterator.hasNext()) {
                Applied applied = iterator.next().getValue();
                if (!pkg.equals(applied.pkg)) continue;
                boolean matches = current != null && applied.displayId == current.displayId
                        && applied.epoch == current.epoch
                        && applied.sessionId.equals(current.sessionId);
                if (!matches) {
                    iterator.remove();
                    EngineDiag.log("offscreen", "stage=window_relayout_stale_config"
                            + " stageDetail=window_applied_pruned pkg=" + pkg
                            + " oldDisplay=" + applied.displayId
                            + " oldEpoch=" + applied.epoch
                            + " currentDisplay=" + (current == null ? -1 : current.displayId)
                            + " currentEpoch=" + (current == null ? -1 : current.epoch));
                }
            }
            clearLastAppliedIfUnused(pkg);
        }
    }

    private static void clearLastAppliedIfUnused(String pkg) {
        synchronized (APPLIED) {
            for (Applied applied : APPLIED.values()) {
                if (pkg.equals(applied.pkg)
                        && applied.displayId == OffscreenDisplay.lastAppliedDisplay
                        && applied.epoch == OffscreenDisplay.lastAppliedEpoch
                        && applied.sessionId.equals(OffscreenDisplay.lastAppliedSessionId)) return;
            }
        }
        if (OffscreenDisplay.lastAppliedPkg.equals(pkg)
                && OffscreenDisplay.lastAppliedEpoch > 0) {
            OffscreenDisplay.clearLastApplied(pkg, OffscreenDisplay.lastAppliedDisplay,
                    OffscreenDisplay.lastAppliedEpoch, OffscreenDisplay.lastAppliedSessionId);
        }
    }

    /** Guest session revoke clears all binder rewrites owned by that exact lease. */
    public static void clearAppliedForLease(String pkg, long epoch, String sessionId) {
        if (pkg == null || sessionId == null || epoch <= 0) return;
        int removed = 0;
        synchronized (APPLIED) {
            java.util.Iterator<java.util.Map.Entry<IBinder, Applied>> iterator = APPLIED.entrySet().iterator();
            while (iterator.hasNext()) {
                Applied applied = iterator.next().getValue();
                if (pkg.equals(applied.pkg) && applied.epoch == epoch
                        && sessionId.equals(applied.sessionId)) {
                    iterator.remove();
                    removed++;
                }
            }
            if (OffscreenDisplay.lastAppliedPkg.equals(pkg)
                    && OffscreenDisplay.lastAppliedEpoch == epoch
                    && OffscreenDisplay.lastAppliedSessionId.equals(sessionId)) {
                clearLastAppliedIfUnused(pkg);
            }
        }
        EngineDiag.log("offscreen", "stage=window_applied_lease_cleared pkg=" + pkg
                + " epoch=" + epoch + " removed=" + removed);
    }

    private static IBinder windowBinder(Object[] args) {
        if (args.length == 0 || args[0] == null) return null;
        if (args[0] instanceof IBinder) return (IBinder) args[0];
        if (args[0] instanceof IInterface) return ((IInterface) args[0]).asBinder();
        return null;
    }

    /** Requests the guest-side bounded Activity rebuild without waiting on the UI thread. */
    private static void requestWindowRebuild(OffscreenDisplay.Entry current, int appliedDisplay) {
        if (current == null || current.displayId <= 0 || current.displayId == appliedDisplay) return;
        long started = android.os.SystemClock.elapsedRealtime();
        try {
            Class<?> agent = Class.forName("dev.agentphone.offscreen.GuestProcessAgent");
            agent.getMethod("requestWindowRebuildForStaleConfig", String.class, String.class,
                    long.class, String.class, int.class, int.class)
                    .invoke(null, current.pkg, current.appId, current.epoch, current.sessionId,
                            current.displayId, appliedDisplay);
            EngineDiag.log("offscreen", "stage=window_rebuild_dispatch pkg=" + current.pkg
                    + " epoch=" + current.epoch + " applied=" + appliedDisplay
                    + " target=" + current.displayId + " elapsedMs="
                    + (android.os.SystemClock.elapsedRealtime() - started));
        } catch (Throwable failure) {
            EngineDiag.log("offscreen", "stage=window_rebuild_dispatch_failed pkg=" + current.pkg
                    + " epoch=" + current.epoch + " applied=" + appliedDisplay
                    + " target=" + current.displayId + " elapsedMs="
                    + (android.os.SystemClock.elapsedRealtime() - started), failure);
        }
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
                // Replace any previous failed/old record before the system
                // result is known. Only a successful add becomes proof.
                if (wb != null) {
                    Applied previous = APPLIED.remove(wb);
                    if (previous != null) clearLastAppliedIfUnused(previous.pkg);
                }
            }
            try {
                Object result = method.invoke(who, args);
                if (!redirect && mainWin && result instanceof Integer
                        && ((Integer) result).intValue() >= 0
                        && origDisplay instanceof Integer) {
                    OffscreenDisplay.recordApplied(OffscreenDisplay.guestPkg(), null,
                            (Integer) origDisplay);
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
                        IBinder wb = windowBinder(args);
                        String guest = OffscreenDisplay.guestPkg();
                        if (wb != null) APPLIED.put(wb, new Applied(lp.type, lp.token, true,
                                target, guest, entry.epoch, entry.sessionId));
                        OffscreenDisplay.recordApplied(guest, entry, target);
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
            // entry() prunes records from old leases. Capture this window's
            // applied value first so a config advance still triggers repair.
            OffscreenDisplay.Entry current = OffscreenDisplay.entry();
            boolean reasserted = false;
            if (ap != null && (current == null || !ap.pkg.equals(OffscreenDisplay.guestPkg())
                    || ap.displayId != current.displayId || ap.epoch != current.epoch
                    || !ap.sessionId.equals(current.sessionId))) {
                APPLIED.remove(wb);
                clearLastAppliedIfUnused(ap.pkg);
                EngineDiag.log("offscreen", "stage=window_relayout_stale_config"
                        + " appliedDisplay=" + ap.displayId
                        + " currentTarget=" + (current == null ? -1 : current.displayId)
                        + " appliedEpoch=" + ap.epoch
                        + " currentEpoch=" + (current == null ? -1 : current.epoch)
                        + " action=drop_old_rewrite_request_bounded_rebuild");
                requestWindowRebuild(current, ap.displayId);
                ap = null;
            }
            if (ap != null) {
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
            Applied applied = wb == null ? null : APPLIED.remove(wb);
            if (applied != null) {
                clearLastAppliedIfUnused(applied.pkg);
                EngineDiag.log("offscreen", "stage=window_applied_removed pkg=" + applied.pkg
                        + " display=" + applied.displayId + " epoch=" + applied.epoch);
            }
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("removeImmediate")
    public static class RemoveImmediate extends Remove {
    }
}
