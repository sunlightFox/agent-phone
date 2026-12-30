package top.niunaijun.blackbox.core;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.text.TextUtils;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.core.env.BEnvironment;
import top.niunaijun.blackbox.utils.FileUtils;

/**
 * Guest path redirection (P0 slice 1+2, Java side).
 *
 * <p>All rules live in one immutable {@link PathMappingTable}: longest
 * boundary-checked prefix wins, every rule carries the table generation
 * and its {@link PathMappingRule.SourceKind}, and alias spellings of one
 * directory (data, user_de, external Android/data, Android/obb, ...)
 * are validated to resolve to a single target. This replaces the old
 * shortest-prefix trie + {@code String.replace}, which let the
 * whole-{@code /sdcard} rule shadow the per-package external rules, let
 * {@code <data>} shadow {@code <data>/lib} and profile cur/ref, and
 * rewrote {@code .../<pkg>2/...} when redirecting {@code .../<pkg>}.
 */
@SuppressLint("SdCardPath")
public class IOCore {
    public static final String TAG = "IOCore";

    private static final IOCore sIOCore = new IOCore();

    private final AtomicLong mGeneration = new AtomicLong(0L);
    private volatile PathMappingTable mTable = PathMappingTable.empty();

    public static IOCore get() {
        return sIOCore;
    }

    /** Current validated mapping table (diagnostics/tests). */
    public PathMappingTable mappingTable() {
        return mTable;
    }

    public long generation() {
        return mTable.generation();
    }

    public synchronized void addRedirect(String origPath, String redirectPath) {
        addRedirect(origPath, redirectPath, currentGeneration(),
                PathMappingRule.SourceKind.GENERIC, null);
    }

    public synchronized void addRedirect(String origPath, String redirectPath,
                                         long generation,
                                         PathMappingRule.SourceKind sourceKind,
                                         String aliasGroup) {
        if (TextUtils.isEmpty(origPath) || TextUtils.isEmpty(redirectPath))
            return;
        PathMappingRule rule = new PathMappingRule(origPath, redirectPath,
                generation, sourceKind, aliasGroup);
        PathMappingTable merged = mTable.withRule(rule);
        if (merged == mTable) return;
        mTable = merged;
        File redirectFile = new File(rule.targetPrefix);
        if (!redirectFile.exists()) {
            FileUtils.mkdirs(rule.targetPrefix);
        }
        NativeCore.addIORule(rule.sourcePrefix, rule.targetPrefix);
    }

    public synchronized void addBlackRedirect(String path) {
        if (TextUtils.isEmpty(path))
            return;
        // Identity rule: longest-prefix matching makes it shadow the
        // broader redirect (e.g. /sdcard) without any special case.
        mTable = mTable.withRule(new PathMappingRule(path, path,
                currentGeneration(), PathMappingRule.SourceKind.BLACK, null));
    }

    private long currentGeneration() {
        long gen = mGeneration.get();
        return gen < 1 ? mGeneration.incrementAndGet() : gen;
    }

    public String redirectPath(String path) {
        if (TextUtils.isEmpty(path))
            return path;
        if (path.contains("/blackbox/")) {
            return path;
        }
        return mTable.redirect(path);
    }

    public File redirectPath(File path) {
        if (path == null)
            return null;
        return new File(redirectPath(path.getAbsolutePath()));
    }

    public String redirectPath(String path, Map<String, String> rule) {
        if (TextUtils.isEmpty(path) || rule == null || rule.isEmpty())
            return path;
        List<PathMappingRule> rules = new ArrayList<>(rule.size());
        for (Map.Entry<String, String> e : rule.entrySet()) {
            if (TextUtils.isEmpty(e.getKey()) || TextUtils.isEmpty(e.getValue()))
                continue;
            rules.add(new PathMappingRule(e.getKey(), e.getValue(),
                    currentGeneration(), PathMappingRule.SourceKind.GENERIC));
        }
        return PathMappingTable.of(rules).redirect(path);
    }

    public File redirectPath(File path, Map<String, String> rule) {
        if (path == null)
            return null;
        return new File(redirectPath(path.getAbsolutePath(), rule));
    }

    public synchronized void enableRedirect(Context context) {
        String packageName = context.getPackageName();
        long generation = mGeneration.incrementAndGet();
        List<PathMappingRule> extra = new ArrayList<>();
        PathMappingTable guestTable = null;
        try {
            ApplicationInfo packageInfo = BlackBoxCore.getBPackageManager()
                    .getApplicationInfo(packageName,
                            PackageManager.GET_META_DATA,
                            BlackBoxCore.getUserId());
            int hostUserId = BlackBoxCore.getHostUserId();
            int guestUserId = BlackBoxCore.getUserId();

            // Canonical targets come from BEnvironment (single spelling
            // per alias group); dataDir from the projection must agree
            // with it, otherwise the alias group would split.
            String dataDir = BEnvironment.getDataDir(packageName, guestUserId)
                    .getAbsolutePath();
            if (packageInfo != null && packageInfo.dataDir != null
                    && !packageInfo.dataDir.equals(dataDir)) {
                top.niunaijun.blackbox.EngineDiag.log("iocore",
                        "stage=data_alias_mismatch pkg=" + packageName
                                + " projected=" + packageInfo.dataDir
                                + " canonical=" + dataDir);
            }
            String deDataDir = BEnvironment.getDeDataDir(packageName, guestUserId)
                    .getAbsolutePath();
            FileUtils.mkdirs(deDataDir);
            String nativeLibraryDir = packageInfo == null
                    ? null : packageInfo.nativeLibraryDir;

            String externalRoot = null;
            String externalData = null;
            String externalObb = null;
            if (BlackBoxCore.getContext().getExternalCacheDir() != null
                    && context.getExternalCacheDir() != null) {
                externalRoot = BEnvironment.getExternalUserDir(guestUserId)
                        .getAbsolutePath();
                externalData = BEnvironment
                        .getExternalDataDir(packageName, guestUserId)
                        .getAbsolutePath();
                externalObb = BEnvironment
                        .getExternalObbDir(packageName, guestUserId)
                        .getAbsolutePath();
                FileUtils.mkdirs(externalData);
                FileUtils.mkdirs(externalObb);
                // Identity (black) rules shadow the external-root rule
                // by longest prefix; host and guest spellings alike.
                extra.add(black("/sdcard/Pictures", generation));
                extra.add(black("/storage/emulated/" + hostUserId + "/Pictures",
                        generation));
                if (guestUserId != hostUserId) {
                    extra.add(black("/storage/emulated/" + guestUserId
                            + "/Pictures", generation));
                }
            }

            File profilesRoot = BEnvironment.getProfilesDir();
            FileUtils.mkdirs(profilesRoot.getAbsolutePath());
            FileUtils.mkdirs(BEnvironment
                    .getProfilesCurDir(packageName, guestUserId)
                    .getAbsolutePath());
            FileUtils.mkdirs(BEnvironment
                    .getProfilesRefDir(packageName, guestUserId)
                    .getAbsolutePath());

            guestTable = PathMappingTable.forGuest(packageName, hostUserId,
                    guestUserId, dataDir, deDataDir, nativeLibraryDir,
                    externalRoot, externalData, externalObb,
                    profilesRoot.getAbsolutePath(), generation);

            if (BlackBoxCore.get().isHideRoot()) {
                hideRoot(extra, generation);
            }
            proc(extra, generation, packageName);
        } catch (Exception e) {
            e.printStackTrace();
        }
        List<PathMappingRule> all = guestTable == null
                ? new ArrayList<>() : new ArrayList<>(guestTable.rules());
        all.addAll(extra);
        // Throws on alias/generation inconsistency: a split alias group
        // must surface here, not as two directories in the guest.
        PathMappingTable table = PathMappingTable.of(all);
        mTable = table;
        // Register longest-first so a first-match native matcher also
        // sees the most specific rule first. Identity rules stay
        // Java-side only, as before.
        for (PathMappingRule rule : table.rules()) {
            if (rule.isIdentity()) continue;
            File target = new File(rule.targetPrefix);
            if (!target.exists()) {
                FileUtils.mkdirs(rule.targetPrefix);
            }
            NativeCore.addIORule(rule.sourcePrefix, rule.targetPrefix);
        }
        NativeCore.enableIO();
    }

    private static PathMappingRule black(String path, long generation) {
        return new PathMappingRule(path, path, generation,
                PathMappingRule.SourceKind.BLACK);
    }

    private void hideRoot(List<PathMappingRule> rules, long generation) {
        String[] suPaths = {
                "/system/app/Superuser.apk", "/sbin/su", "/system/bin/su",
                "/system/xbin/su", "/data/local/xbin/su", "/data/local/bin/su",
                "/system/sd/xbin/su", "/system/bin/failsafe/su",
                "/data/local/su", "/su/bin/su",
        };
        for (String su : suPaths) {
            rules.add(new PathMappingRule(su, su + "-fake", generation,
                    PathMappingRule.SourceKind.HIDE_ROOT));
        }
    }

    /**
     * /proc real-consistency (P0 slice 4): only cmdline and status.
     *
     * <p>cmdline is the guest process name, NUL-terminated exactly as the
     * kernel formats it (the slot record written by the process manager
     * has no trailing NUL; it is normalised here before the rule goes
     * live). status is a snapshot of this process's real
     * {@code /proc/self/status} taken before any rule is registered, with
     * only the {@code Name:} line rewritten to the guest process name
     * (kernel-truncated to 15 chars): Pid/PPid/Uid/Gid/Vm* stay the real
     * stub values, consistent with {@code Process.myPid()} and
     * {@code getuid()} instead of inventing a virtual identity. The
     * volatile fields (VmRSS, Threads, State, ...) are frozen at bind
     * time; that staleness is a documented residual.
     *
     * <p>maps/smaps/stat/exe/fd are deliberately NOT redirected or
     * fabricated: they keep showing the real stub process. If the status
     * snapshot cannot be taken, no status rule is registered and the
     * real file (with the stub's Name) remains visible.
     */
    private void proc(List<PathMappingRule> rules, long generation,
                      String packageName) {
        int appPid = BlackBoxCore.getAppPid();
        int pid = android.os.Process.myPid();
        File procDir = BEnvironment.getProcDir(appPid);
        String processName = BlackBoxCore.getAppProcessName();
        if (TextUtils.isEmpty(processName)) {
            processName = packageName;
        }

        File cmdlineFile = new File(procDir, "cmdline");
        ensureCmdline(cmdlineFile, processName);
        String cmdline = cmdlineFile.getAbsolutePath();
        rules.add(new PathMappingRule("/proc/" + pid + "/cmdline", cmdline,
                generation, PathMappingRule.SourceKind.PROC));
        rules.add(new PathMappingRule("/proc/self/cmdline", cmdline,
                generation, PathMappingRule.SourceKind.PROC));

        File statusFile = new File(procDir, "status");
        if (writeStatusSnapshot(statusFile, processName)) {
            String status = statusFile.getAbsolutePath();
            rules.add(new PathMappingRule("/proc/" + pid + "/status", status,
                    generation, PathMappingRule.SourceKind.PROC));
            rules.add(new PathMappingRule("/proc/self/status", status,
                    generation, PathMappingRule.SourceKind.PROC));
        }
    }

    /** Writes {@code processName + '\0'} unless already exactly that. */
    private static void ensureCmdline(File cmdlineFile, String processName) {
        byte[] expected = (processName + "\0")
                .getBytes(StandardCharsets.UTF_8);
        try {
            if (cmdlineFile.isFile()) {
                byte[] existing = readAll(cmdlineFile);
                if (java.util.Arrays.equals(existing, expected)) {
                    return;
                }
            }
            writeAll(cmdlineFile, expected);
        } catch (IOException ignored) {
            // Rule still registered; a missing/stale cmdline file fails
            // with its real error instead of fabricated content.
        }
    }

    /**
     * Copies the real /proc/self/status, rewriting only Name:. Must run
     * before the status rule is registered natively/Java-side, otherwise
     * the read would hit the snapshot itself. Returns false (no rule)
     * when the real file cannot be read.
     */
    private static boolean writeStatusSnapshot(File statusFile,
                                               String processName) {
        try {
            String real = new String(readAll(new File("/proc/self/status")),
                    StandardCharsets.UTF_8);
            // Kernel comm is truncated to TASK_COMM_LEN-1 = 15 chars.
            String name = processName.length() > 15
                    ? processName.substring(0, 15) : processName;
            StringBuilder out = new StringBuilder(real.length());
            boolean replaced = false;
            for (String line : real.split("\n", -1)) {
                if (!replaced && line.startsWith("Name:")) {
                    out.append("Name:\t").append(name);
                    replaced = true;
                } else {
                    out.append(line);
                }
                out.append('\n');
            }
            if (!replaced) {
                return false;
            }
            // split(-1) + rejoin adds one trailing newline beyond the
            // original when it already ended with one; trim to match.
            String content = out.toString();
            if (!real.endsWith("\n\n") && content.endsWith("\n\n")) {
                content = content.substring(0, content.length() - 1);
            }
            writeAll(statusFile, content.getBytes(StandardCharsets.UTF_8));
            return true;
        } catch (IOException ignored) {
            return false;
        }
    }

    private static byte[] readAll(File file) throws IOException {
        try (FileInputStream in = new FileInputStream(file)) {
            java.io.ByteArrayOutputStream out =
                    new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }

    private static void writeAll(File file, byte[] content)
            throws IOException {
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(content);
        }
    }
}
