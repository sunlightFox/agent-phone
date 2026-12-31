// Agent Phone: adapt private guest process lifecycle and service bindings.
package top.niunaijun.blackbox.core.system;

import android.app.ActivityManager;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Process;
import android.os.RemoteException;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.ColdStartProbe;
import top.niunaijun.blackbox.EngineDiag;
import top.niunaijun.blackbox.core.IBActivityThread;
import top.niunaijun.blackbox.core.env.BEnvironment;
import top.niunaijun.blackbox.core.system.notification.BNotificationManagerService;
import top.niunaijun.blackbox.core.system.pm.BPackageManagerService;
import top.niunaijun.blackbox.core.system.user.BUserHandle;
import top.niunaijun.blackbox.entity.AppConfig;
import top.niunaijun.blackbox.proxy.ProxyManifest;
import top.niunaijun.blackbox.utils.FileUtils;
import top.niunaijun.blackbox.utils.Slog;
import top.niunaijun.blackbox.utils.compat.ApplicationThreadCompat;
import top.niunaijun.blackbox.utils.compat.BundleCompat;
import top.niunaijun.blackbox.utils.provider.ProviderCall;


public class BProcessManagerService implements ISystemService {
    public static final String TAG = "BProcessManager";
    /** Stable bcore launch result for an open same-cause crash circuit. */
    public static final int START_RESULT_GUEST_CRASHED = -1001;

    public static BProcessManagerService sBProcessManagerService = new BProcessManagerService();
    private final Map<Integer, Map<String, ProcessRecord>> mProcessMap = new HashMap<>();
    private final List<ProcessRecord> mPidsSelfLocked = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final Object mProcessLock = new Object();
    private final GuestCrashCircuitBreaker mCrashCircuit = new GuestCrashCircuitBreaker();
    private final CrashFuse crashFuse = new CrashFuse(SystemClock::elapsedRealtime);
    private final ThreadLocal<Boolean> automaticRestart = new ThreadLocal<>();
    // pkg -> elapsedRealtime until which a CrashFuse block was last reported,
    // so ActivityStack can map a fuse rejection to guest_crashed as well.
    private final Map<String, Long> crashFuseBlockedUntil = new HashMap<>();

    public static BProcessManagerService get() {
        return sBProcessManagerService;
    }

    public ProcessRecord startProcessLocked(String packageName, String processName, int userId, int bpid, int callingPid) {
        return startProcessLocked(packageName, processName, userId, bpid, callingPid, null);
    }

    public ProcessRecord startProcessLocked(String packageName, String processName, int userId,
            int bpid, int callingPid, java.util.function.Consumer<ProcessRecord> onCreated) {
        long probeStart = ColdStartProbe.now();
        CrashFuse.Key fuseKey = new CrashFuse.Key(packageName, processName, userId);
        // restartAppProcess is an explicit automatic callback. Direct AMS
        // starts have no origin bit, so they receive the manual one-shot probe
        // semantics and cannot be silently trapped behind a stale cooldown.
        boolean manualAttempt = !Boolean.TRUE.equals(automaticRestart.get());
        ApplicationInfo info = BPackageManagerService.get().getApplicationInfo(packageName, 0, userId);
        if (info == null) {
            crashFuse.onStartFailure(fuseKey);
            return null;
        }
        ProcessRecord app;
        int buid = BUserHandle.getUid(userId, BPackageManagerService.get().getAppId(packageName));
        synchronized (mProcessLock) {
            Map<String, ProcessRecord> bProcess = mProcessMap.get(buid);

            if (bProcess == null) {
                bProcess = new HashMap<>();
            }
            ProcessRecord existing = bProcess.get(processName);
            if (existing != null) {
                boolean initialized = existing.initLock == null || existing.initLock.block(5000);
                boolean binderAlive = existing.bActivityThread != null
                        && existing.bActivityThread.asBinder().isBinderAlive();
                // Reuse the running guest whenever it is actually alive: a repeat
                // tap / repeat launch must never fork a replacement process.
                if (initialized && binderAlive && (bpid == -1 || existing.bpid == bpid)) {
                    ColdStartProbe.span(packageName, "process_reuse", probeStart,
                            "process=" + processName + " pid=" + existing.pid
                                    + " bpid=" + existing.bpid);
                    EngineDiag.log("process", "stage=reuse pkg=" + packageName
                            + " process=" + processName + " pid=" + existing.pid
                            + " bpid=" + existing.bpid + " uptimeMs="
                            + (SystemClock.elapsedRealtime() - existing.startedAtElapsedMs));
                    return existing;
                }
                EngineDiag.log("process", "stage=reuse_rejected pkg=" + packageName
                        + " process=" + processName + " pid=" + existing.pid
                        + " bpid=" + existing.bpid + " reason="
                        + (!initialized ? "init_timeout" : !binderAlive ? "binder_dead" : "slot_mismatch")
                        + " requestedBpid=" + bpid);
                stopIfCurrent(existing, "reuse_rejected");
            }
            // Check only after the live-record reuse path. A half-open probe
            // can already be healthy while a second launch request arrives.
            GuestCrashCircuitBreaker.Snapshot circuit = mCrashCircuit.getSnapshot(
                    packageName, SystemClock.elapsedRealtime());
            if (circuit.blocked) {
                EngineDiag.log("process", "stage=guest_crashed pkg=" + packageName
                        + " count=" + circuit.count + " windowMs=" + circuit.windowMs
                        + " lastSignature=" + circuit.lastSignature);
                return null;
            }
            CrashFuse.Gate gate = crashFuse.beforeStart(fuseKey, manualAttempt);
            if (!gate.allowed) {
                crashFuseBlockedUntil.put(packageName,
                        SystemClock.elapsedRealtime() + Math.max(1L, gate.cooldownRemainingMs));
                EngineDiag.log("process", "stage=guest_crashed pkg=" + packageName
                        + " process=" + processName + " reason=crash_fuse_open"
                        + " cooldownRemainingMs=" + gate.cooldownRemainingMs);
                EngineDiag.log("process", "stage=crash_fuse_open pkg=" + packageName
                        + " process=" + processName + " userId=" + userId
                        + " failures=" + gate.failures + " cooldownRemainingMs="
                        + gate.cooldownRemainingMs + " reason=" + gate.reason);
                return null;
            }
            if (gate.probe) {
                EngineDiag.log("process", "stage=crash_fuse_probe pkg=" + packageName
                        + " process=" + processName + " userId=" + userId
                        + " manual=" + manualAttempt + " failures=" + gate.failures);
            }
            boolean orphanReattach = false;
            if (bpid == -1) {
                // The server (:black) may have died while the guest stub stayed
                // alive; its slot still looks occupied, so a naive allocation
                // forks a second guest and leaks the first. Reattach instead.
                int orphanSlot = findOrphanSlot(packageName, processName, userId);
                if (orphanSlot >= 0) {
                    bpid = orphanSlot;
                    orphanReattach = true;
                } else {
                    bpid = getUsingBPidL();
                }
                Slog.d(TAG, "init bUid = " + buid + ", bPid = " + bpid);
            }
            if (bpid == -1) {
                throw new RuntimeException("No processes available");
            }
            app = new ProcessRecord(info, processName);
            app.uid = Process.myUid();
            app.bpid = bpid;
            app.buid = buid;
            app.callingBUid = getBUidByPidOrPackageName(callingPid, packageName);
            app.userId = userId;

            bProcess.put(processName, app);
            mPidsSelfLocked.add(app);

            mProcessMap.put(buid, bProcess);
            boolean attached = false;
            long pullupStart = ColdStartProbe.now();
            try {
                attached = initAppProcessL(app);
                ColdStartProbe.span(packageName, "process_pullup", pullupStart,
                        "process=" + processName + " pid=" + app.pid + " bpid=" + bpid
                                + " attached=" + attached + " orphan=" + orphanReattach);
                ColdStartProbe.span(packageName, "process_start", probeStart,
                        "process=" + processName + " pid=" + app.pid + " bpid=" + bpid);
                if (!attached) return null;
                if (orphanReattach) {
                    EngineDiag.log("process", "stage=orphan_reattached pkg=" + packageName
                            + " process=" + processName + " pid=" + app.pid + " bpid=" + bpid);
                }
                if (onCreated != null) onCreated.accept(app);
            } finally {
                if (!attached) {
                    bProcess.remove(processName);
                    mPidsSelfLocked.remove(app);
                    if (bProcess.isEmpty()) mProcessMap.remove(buid);
                    app.kill(orphanReattach ? "orphan_reattach_failed" : "init_failed");
                    // No binder callback is guaranteed for a provider/startup
                    // failure. Attribute this failed attempt to the same
                    // short-lived budget so it cannot spin forever.
                    crashFuse.onStartFailure(fuseKey);
                }
            }
        }
        return app;
    }

    /**
     * Registers a guest process that the system will fork as an isolated
     * stub process for the bind itself. Unlike startProcessLocked there is
     * no provider pull-up: the isolated process initializes from the
     * AppConfig in the stub intent and reports back via
     * {@link #attachIsolatedProcess}.
     */
    public ProcessRecord startIsolatedProcessLocked(String packageName, String processName,
            int userId, int callingPid) {
        ApplicationInfo info = BPackageManagerService.get().getApplicationInfo(packageName, 0, userId);
        if (info == null) return null;
        int buid = BUserHandle.getUid(userId, BPackageManagerService.get().getAppId(packageName));
        synchronized (mProcessLock) {
            Map<String, ProcessRecord> bProcess = mProcessMap.get(buid);
            if (bProcess == null) bProcess = new HashMap<>();
            ProcessRecord existing = bProcess.get(processName);
            if (existing != null && existing.isolated) {
                boolean attachedAlive = existing.bActivityThread != null
                        && existing.bActivityThread.asBinder().isBinderAlive();
                boolean pending = existing.pid <= 0
                        && SystemClock.elapsedRealtime() - existing.startedAtElapsedMs < 60000;
                if (attachedAlive || pending) {
                    EngineDiag.log("process", "stage=isolated_reuse pkg=" + packageName
                            + " process=" + processName + " pid=" + existing.pid
                            + " bpid=" + existing.bpid + " pending=" + pending);
                    return existing;
                }
                stopIfCurrent(existing, "isolated_reuse_rejected");
            } else if (existing != null) {
                stopIfCurrent(existing, "isolated_replaces_stub");
            }
            int bpid = getUsingBPidL();
            if (bpid == -1) return null;
            ProcessRecord app = new ProcessRecord(info, processName);
            app.uid = Process.myUid();
            app.bpid = bpid;
            app.buid = buid;
            app.callingBUid = getBUidByPidOrPackageName(callingPid, packageName);
            app.userId = userId;
            app.isolated = true;
            bProcess.put(processName, app);
            mPidsSelfLocked.add(app);
            mProcessMap.put(buid, bProcess);
            EngineDiag.log("process", "stage=isolated_registered pkg=" + packageName
                    + " process=" + processName + " bpid=" + bpid);
            return app;
        }
    }

    /** Isolated stub process reporting its pid and activity-thread binder. */
    public void attachIsolatedProcess(ProcessRecord record, int pid, IBinder activityThread) {
        synchronized (mProcessLock) {
            record.pid = pid;
            EngineDiag.log("process", "stage=isolated_attached pkg=" + record.getPackageName()
                    + " process=" + record.processName + " pid=" + pid
                    + " bpid=" + record.bpid);
        }
        if (activityThread != null) {
            attachClientL(record, activityThread);
        } else {
            record.initLock.open();
        }
    }

    /**
     * Finds a still-running guest stub left behind by a previous server
     * process, using the persisted proc record. Returns its slot, or -1.
     * Caller must hold mProcessLock.
     */
    private int findOrphanSlot(String packageName, String processName, int userId) {
        Map<Integer, String> running = runningProcessesByPid();
        File[] slots = BEnvironment.getProcDir().listFiles();
        if (slots == null) return -1;
        for (File slotDir : slots) {
            int slot;
            try {
                slot = Integer.parseInt(slotDir.getName());
            } catch (NumberFormatException e) {
                continue;
            }
            Map<String, String> record = readProcRecord(slotDir);
            if (record == null) continue;
            if (!packageName.equals(record.get("pkg"))
                    || !processName.equals(record.get("process"))
                    || !String.valueOf(userId).equals(record.get("userId"))) continue;
            int pid = parseIntOr(record.get("pid"), -1);
            String runningName = running.get(pid);
            boolean slotClaimed = false;
            for (ProcessRecord live : mPidsSelfLocked) {
                if (live.bpid == slot) { slotClaimed = true; break; }
            }
            if (pid > 0 && (BlackBoxCore.getHostPkg() + ":p" + slot).equals(runningName)
                    && !slotClaimed) {
                EngineDiag.log("process", "stage=orphan_found pkg=" + packageName
                        + " process=" + processName + " pid=" + pid + " bpid=" + slot);
                return slot;
            }
            EngineDiag.log("process", "stage=orphan_pruned pkg=" + packageName
                    + " process=" + processName + " pid=" + pid + " bpid=" + slot
                    + " runningName=" + runningName + " slotClaimed=" + slotClaimed);
            FileUtils.deleteDir(slotDir);
        }
        return -1;
    }

    private Map<Integer, String> runningProcessesByPid() {
        Map<Integer, String> running = new HashMap<>();
        ActivityManager manager = (ActivityManager) BlackBoxCore.getContext()
                .getSystemService(Context.ACTIVITY_SERVICE);
        List<ActivityManager.RunningAppProcessInfo> processes = manager.getRunningAppProcesses();
        if (processes != null) {
            for (ActivityManager.RunningAppProcessInfo info : processes) {
                running.put(info.pid, info.processName);
            }
        }
        return running;
    }

    private static int parseIntOr(String value, int fallback) {
        try {
            return value == null ? fallback : Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static Map<String, String> readProcRecord(File slotDir) {
        File file = new File(slotDir, "record");
        if (!file.isFile()) return null;
        try {
            Map<String, String> record = new HashMap<>();
            for (String line : Files.readAllLines(file.toPath(), StandardCharsets.UTF_8)) {
                int eq = line.indexOf('=');
                if (eq > 0) record.put(line.substring(0, eq), line.substring(eq + 1));
            }
            return record.isEmpty() ? null : record;
        } catch (IOException e) {
            return null;
        }
    }

    private int getUsingBPidL() {
        ActivityManager manager = (ActivityManager) BlackBoxCore.getContext().getSystemService(Context.ACTIVITY_SERVICE);
        List<ActivityManager.RunningAppProcessInfo> runningAppProcesses = manager.getRunningAppProcesses();
        Set<Integer> usingPs = new HashSet<>();
        for (ActivityManager.RunningAppProcessInfo runningAppProcess : runningAppProcesses) {
            int i = parseBPid(runningAppProcess.processName);
            usingPs.add(i);
        }
        // Isolated stub processes run as :isoN, invisible to the :pN scan;
        // their slots stay claimed while the record lives.
        for (ProcessRecord record : mPidsSelfLocked) {
            usingPs.add(record.bpid);
        }
        for (int i = 0; i < ProxyManifest.FREE_COUNT; i++) {
            if (usingPs.contains(i)) {
                continue;
            }
            return i;
        }
        return -1;
    }

    public void restartAppProcess(String packageName, String processName, int userId) {
        synchronized (mProcessLock) {
            int callingUid = Binder.getCallingUid();
            int callingPid = Binder.getCallingPid();
            ProcessRecord app = findProcessByPid(callingPid);;
            if (app == null) {
                String stubProcessName = getProcessName(BlackBoxCore.getContext(), callingPid);
                int bpid = parseBPid(stubProcessName);
                automaticRestart.set(Boolean.TRUE);
                try {
                    startProcessLocked(packageName, processName, userId, bpid, callingPid);
                } finally {
                    automaticRestart.remove();
                }
            }
        }
    }

    /** Records the guest's uncaught-exception report and logs circuit state. */
    public void recordGuestCrash(ProcessRecord record, String signature) {
        if (record == null) return;
        GuestCrashCircuitBreaker.Snapshot snapshot = mCrashCircuit.recordCrash(
                record.getPackageName(), signature, SystemClock.elapsedRealtime());
        EngineDiag.log("process", "stage=crash_circuit pkg=" + record.getPackageName()
                + " process=" + record.processName + " count=" + snapshot.count
                + " threshold=" + GuestCrashCircuitBreaker.DEFAULT_THRESHOLD
                + " windowMs=" + snapshot.windowMs + " blocked=" + snapshot.blocked
                + " lastSignature=" + snapshot.lastSignature);
    }

    public boolean isGuestCrashCircuitOpen(String packageName) {
        if (mCrashCircuit.getSnapshot(packageName, SystemClock.elapsedRealtime()).blocked) {
            return true;
        }
        Long until;
        synchronized (mProcessLock) {
            until = crashFuseBlockedUntil.get(packageName);
        }
        return until != null && SystemClock.elapsedRealtime() < until;
    }

    public void resetGuestCrashCircuitForManualLaunch(String packageName) {
        if (packageName != null && mCrashCircuit.reset(packageName)) {
            EngineDiag.log("process", "stage=crash_circuit_reset pkg=" + packageName
                    + " reason=manual_launch");
        }
    }

    private int parseBPid(String stubProcessName) {
        String prefix;
        if (stubProcessName == null) {
            return -1;
        } else {
            prefix = BlackBoxCore.getHostPkg() + ":p";
        }
        if (stubProcessName.startsWith(prefix)) {
            try {
                return Integer.parseInt(stubProcessName.substring(prefix.length()));
            } catch (NumberFormatException e) {
                
            }
        }
        return -1;
    }

    private boolean initAppProcessL(ProcessRecord record) {
        Log.d(TAG, "initProcess: " + record.processName);
        AppConfig appConfig = record.getClientConfig();
        Bundle bundle = new Bundle();
        bundle.putParcelable(AppConfig.KEY, appConfig);
        Bundle init = ProviderCall.callToGuest(record.getProviderAuthority(),
                "_Black_|_init_process_", null, bundle,
                record.callingBUid, record.getPackageName());
        if (init == null) {
            EngineDiag.log("process", "stage=provider_null pkg=" + record.getPackageName()
                    + " authority=" + record.getProviderAuthority() + " bpid=" + record.bpid);
            return false;
        }
        record.pid = init.getInt("guestPid", -1);
        if (record.pid <= 0 || record.pid == Process.myPid()) {
            EngineDiag.log("process", "stage=bad_pid pkg=" + record.getPackageName()
                    + " pid=" + record.pid);
            return false;
        }
        IBinder appThread = BundleCompat.getBinder(init, "_Black_|_client_");
        if (appThread == null || !appThread.isBinderAlive()) {
            EngineDiag.log("process", "stage=binder_dead pkg=" + record.getPackageName());
            return false;
        }
        attachClientL(record, appThread);
        if (record.appThread == null || !appThread.isBinderAlive()) return false;

        createProc(record);
        return true;
    }

    private void attachClientL(final ProcessRecord app, final IBinder appThread) {
        IBActivityThread activityThread = IBActivityThread.Stub.asInterface(appThread);
        if (activityThread == null) {
            app.kill();
            return;
        }
        try {
            appThread.linkToDeath(new IBinder.DeathRecipient() {
                @Override
                public void binderDied() {
                    Log.d(TAG, "App Died: " + app.processName);
                    EngineDiag.log("process", "stage=process_died pkg=" + app.getPackageName()
                            + " process=" + app.processName + " pid=" + app.pid
                            + " bpid=" + app.bpid + " killReason=" + app.killReason
                            + " uptimeMs=" + (SystemClock.elapsedRealtime() - app.startedAtElapsedMs));
                    logExitReasonLater(app);
                    onProcessDie(app);
                }
            }, 0);
        } catch (RemoteException e) {
            e.printStackTrace();
        }
        app.bActivityThread = activityThread;
        try {
            app.appThread = ApplicationThreadCompat.asInterface(activityThread.getActivityThread());
        } catch (RemoteException e) {
            e.printStackTrace();
        }
        app.initLock.open();
    }

    public void onProcessDie(ProcessRecord record) {
        synchronized (mProcessLock) {
            // A late binder callback after an intentional stop must not add a
            // second death to the fuse budget.
            if (!mPidsSelfLocked.remove(record)) return;
            CrashFuse.Gate fuseState = crashFuse.onDeath(
                    new CrashFuse.Key(record.getPackageName(), record.processName, record.userId),
                    SystemClock.elapsedRealtime() - record.startedAtElapsedMs,
                    record.killReason);
            EngineDiag.log("process", "stage=crash_fuse_record pkg=" + record.getPackageName()
                    + " process=" + record.processName + " userId=" + record.userId
                    + " failures=" + fuseState.failures + " state=" + fuseState.reason
                    + " cooldownRemainingMs=" + fuseState.cooldownRemainingMs);
            // A late death notification may arrive after a replacement was bound.
            Map<String, ProcessRecord> process = mProcessMap.get(record.buid);
            if (process == null || process.get(record.processName) != record) return;
            process.remove(record.processName);
            if (process.isEmpty()) mProcessMap.remove(record.buid);
            removeProc(record);
            BNotificationManagerService.get().deletePackageNotification(record.getPackageName(), record.userId);
        }
    }

    public void stopIfCurrent(ProcessRecord record) {
        stopIfCurrent(record, "unspecified");
    }

    public void stopIfCurrent(ProcessRecord record, String reason) {
        synchronized (mProcessLock) {
            Map<String, ProcessRecord> process = mProcessMap.get(record.buid);
            if (process != null && process.get(record.processName) == record) {
                EngineDiag.log("process", "stage=kill pkg=" + record.getPackageName()
                        + " process=" + record.processName + " pid=" + record.pid
                        + " bpid=" + record.bpid + " reason=" + reason);
                record.kill(reason);
                onProcessDie(record);
            }
        }
    }

    public ProcessRecord findProcessRecord(String packageName, String processName, int userId) {
        synchronized (mProcessLock) {
            int appId = BPackageManagerService.get().getAppId(packageName);
            int buid = BUserHandle.getUid(userId, appId);
            Map<String, ProcessRecord> processRecordMap = mProcessMap.get(buid);
            if (processRecordMap == null)
                return null;
            return processRecordMap.get(processName);
        }
    }

    public void killAllByPackageName(String packageName) {
        killAllByPackageName(packageName, "unspecified");
    }

    public void killAllByPackageName(String packageName, String reason) {
        synchronized (mProcessLock) {
            for (ProcessRecord record : mPidsSelfLocked) {
                if (packageName.equals(record.getPackageName())) stopIfCurrent(record, reason);
            }
        }
    }

    public void killPackageAsUser(String packageName, int userId) {
        killPackageAsUser(packageName, userId, "unspecified");
    }

    public void killPackageAsUser(String packageName, int userId, String reason) {
        synchronized (mProcessLock) {
            for (ProcessRecord record : getPackageProcessAsUser(packageName, userId)) {
                if (packageName.equals(record.getPackageName())) stopIfCurrent(record, reason);
            }
        }
    }

    public List<ProcessRecord> getPackageProcessAsUser(String packageName, int userId) {
        synchronized (mProcessLock) {
            int buid = BUserHandle.getUid(userId, BPackageManagerService.get().getAppId(packageName));
            Map<String, ProcessRecord> process = mProcessMap.get(buid);
            if (process == null)
                return new ArrayList<>();
            return new ArrayList<>(process.values());
        }
    }

    public int getBUidByPidOrPackageName(int pid, String packageName) {
        ProcessRecord callingProcess = findProcessByPid(pid);
        if (callingProcess == null) {
            return BPackageManagerService.get().getAppId(packageName);
        }
        return BUserHandle.getAppId(callingProcess.buid);
    }

    public int getUserIdByCallingPid(int callingPid) {
        ProcessRecord callingProcess = findProcessByPid(callingPid);
        if (callingProcess == null) {
            return 0;
        }
        return callingProcess.userId;
    }

    public ProcessRecord findProcessByPid(int pid) {
        // Provider startup can call back while startProcessLocked holds mProcessLock.
        for (ProcessRecord processRecord : mPidsSelfLocked) {
            if (processRecord.pid == pid) return processRecord;
        }
        return null;
    }

    private static String getProcessName(Context context, int pid) {
        String processName = null;
        ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
        for (ActivityManager.RunningAppProcessInfo info : am.getRunningAppProcesses()) {
            if (info.pid == pid) {
                processName = info.processName;
                break;
            }
        }
        if (processName == null) {
            throw new RuntimeException("processName = null");
        }
        return processName;
    }

    private static void createProc(ProcessRecord record) {
        File dir = BEnvironment.getProcDir(record.bpid);
        try {
            FileUtils.writeToFile(record.processName.getBytes(StandardCharsets.UTF_8),
                    new File(dir, "cmdline"));
            String identity = "pkg=" + record.getPackageName() + "\n"
                    + "process=" + record.processName + "\n"
                    + "userId=" + record.userId + "\n"
                    + "buid=" + record.buid + "\n"
                    + "pid=" + record.pid + "\n";
            FileUtils.writeToFile(identity.getBytes(StandardCharsets.UTF_8),
                    new File(dir, "record"));
        } catch (IOException ignored) {
        }
    }

    /**
     * Attributes a guest death via ApplicationExitInfo (API 30+): crash,
     * native crash, ANR, low-memory/system kill, user-requested, signal.
     * Delayed because the exit record may not be visible at binder death.
     */
    private void logExitReasonLater(ProcessRecord record) {
        GuestNativeCrashDiagnostics.logExitLater(record);
    }

    // ApplicationExitInfo reason constants (API 30), spelled out so this
    // class still loads on API 28/29.
    static String exitReasonLabel(int reason) {
        switch (reason) {
            case 0: return "unknown";
            case 1: return "exit_self";
            case 2: return "signaled";
            case 3: return "low_memory";
            case 4: return "crash";
            case 5: return "crash_native";
            case 6: return "anr";
            case 7: return "initialization_failure";
            case 8: return "permission_change";
            case 9: return "excessive_resource_usage";
            case 10: return "user_requested";
            case 11: return "user_stopped";
            case 12: return "dependency_died";
            case 13: return "other";
            case 14: return "freezer";
            case 15: return "package_state_change";
            case 16: return "package_updated";
            default: return "reason_" + reason;
        }
    }

    private static void removeProc(ProcessRecord record) {
        FileUtils.deleteDir(BEnvironment.getProcDir(record.bpid));
    }

    @Override
    public void systemReady() {
        // Do not wipe proc records: after a server (:black) restart they are
        // the only evidence linking a still-running guest stub to its guest,
        // and findOrphanSlot uses them to reattach instead of forking a
        // duplicate. Prune only slots whose stub process is gone.
        synchronized (mProcessLock) {
            Map<Integer, String> running = runningProcessesByPid();
            File[] slots = BEnvironment.getProcDir().listFiles();
            if (slots == null) return;
            for (File slotDir : slots) {
                int slot;
                try {
                    slot = Integer.parseInt(slotDir.getName());
                } catch (NumberFormatException e) {
                    continue;
                }
                Map<String, String> record = readProcRecord(slotDir);
                if (record == null) {
                    FileUtils.deleteDir(slotDir);
                    continue;
                }
                int pid = parseIntOr(record.get("pid"), -1);
                boolean alive = (BlackBoxCore.getHostPkg() + ":p" + slot)
                        .equals(running.get(pid));
                EngineDiag.log("process", "stage=" + (alive ? "orphan_found" : "orphan_pruned")
                        + " pkg=" + record.get("pkg") + " process=" + record.get("process")
                        + " pid=" + pid + " bpid=" + slot + " at=system_ready");
                if (!alive) FileUtils.deleteDir(slotDir);
            }
        }
    }
}
