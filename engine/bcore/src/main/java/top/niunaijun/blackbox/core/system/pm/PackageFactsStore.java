package top.niunaijun.blackbox.core.system.pm;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.Files;
import java.util.concurrent.ConcurrentHashMap;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.ColdStartProbe;
import top.niunaijun.blackbox.EngineDiag;
import top.niunaijun.blackbox.core.env.BEnvironment;

/**
 * AK-1 S1 facts persistence + in-process cache.
 *
 * <p>One {@code package.facts} per guest package, written atomically
 * (tmp + rename) at install time. Queries hit the in-memory cache first
 * (identity-checked against the registered package), then the file
 * (checksum + identity + base/split length/mtime checked), and only
 * rebuild — the old generative derivation, once — when the facts are
 * missing or stale. A rebuild also rewrites the file with the next
 * generation, so the following launch reads facts again.
 *
 * <p>Fallback switch: creating {@code <filesDir>/ak1_facts_off} (or
 * setting system property {@code agentphone.ak1.facts=0}) disables the
 * facts path and restores the legacy generative PM wholesale. The flag
 * is re-checked at most every 2s. Facts failures never fail a launch:
 * any error returns null and the caller uses the legacy path for that
 * call.
 */
public final class PackageFactsStore {
    public static final String FACTS_FILE_NAME = "package.facts";
    public static final String FALLBACK_FLAG_NAME = "ak1_facts_off";

    private static final ConcurrentHashMap<String, PackageFacts> CACHE =
            new ConcurrentHashMap<>();
    private static volatile long enabledCheckedAtMs;
    private static volatile boolean enabledCache = true;

    private PackageFactsStore() {
    }

    public static boolean isEnabled() {
        long now = System.currentTimeMillis();
        if (now - enabledCheckedAtMs < 2000L) return enabledCache;
        boolean enabled = true;
        try {
            if ("0".equals(System.getProperty("agentphone.ak1.facts"))) {
                enabled = false;
            } else if (BlackBoxCore.getContext() != null
                    && new File(BlackBoxCore.getContext().getFilesDir(),
                    FALLBACK_FLAG_NAME).exists()) {
                enabled = false;
            }
        } catch (Throwable ignored) {
        }
        enabledCache = enabled;
        enabledCheckedAtMs = now;
        return enabled;
    }

    public static File factsFile(String packageName) {
        return new File(BEnvironment.getAppDir(packageName), FACTS_FILE_NAME);
    }

    public static boolean factsFileExists(String packageName) {
        try {
            return factsFile(packageName).isFile();
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Facts for {@code pkg}, building (and persisting) them via
     * {@code builder} only when missing/stale. The builder receives the
     * generation to stamp. Returns null when facts are unavailable and
     * the caller must use the legacy path.
     */
    public static PackageFacts getOrBuild(BPackage pkg,
                                          java.util.function.LongFunction<PackageFacts> builder) {
        if (pkg == null || pkg.packageName == null) return null;
        String name = pkg.packageName;
        String[] currentSplits = pkg.applicationInfo == null
                ? null : pkg.applicationInfo.splitSourceDirs;
        PackageFacts cached = CACHE.get(name);
        if (cached != null
                && cached.matchesIdentity(name, pkg.mVersionCode, pkg.baseCodePath, currentSplits)) {
            return cached;
        }
        long start = ColdStartProbe.now();
        PackageFacts fromDisk = readValid(pkg, currentSplits);
        if (fromDisk != null) {
            CACHE.put(name, fromDisk);
            ColdStartProbe.span(name, "facts_load", start,
                    "gen=" + fromDisk.generation + " providers="
                            + (fromDisk.providers == null ? 0 : fromDisk.providers.length));
            return fromDisk;
        }
        long previousGeneration = peekGeneration(factsFile(name));
        PackageFacts built = buildAndWrite(pkg, builder, previousGeneration + 1, "rebuild");
        if (built != null) {
            ColdStartProbe.span(name, "facts_build", start,
                    "gen=" + built.generation + " providers="
                            + (built.providers == null ? 0 : built.providers.length));
        }
        return built;
    }

    /**
     * Install-time write: always rebuild with the next generation.
     * {@code previousFactsFile} is where the previous generation lives
     * during publish staging (the renamed-aside app dir), or null.
     * Failure is logged, never fatal to the install.
     */
    public static PackageFacts writeForInstall(BPackage pkg, File previousFactsFile,
                                               java.util.function.LongFunction<PackageFacts> builder) {
        if (pkg == null || pkg.packageName == null) return null;
        long start = ColdStartProbe.now();
        long previous = previousFactsFile == null ? 0L : peekGeneration(previousFactsFile);
        if (previous == 0L) previous = peekGeneration(factsFile(pkg.packageName));
        PackageFacts built = buildAndWrite(pkg, builder, previous + 1, "install");
        if (built != null) {
            ColdStartProbe.span(pkg.packageName, "facts_write_install", start,
                    "gen=" + built.generation + " providers="
                            + (built.providers == null ? 0 : built.providers.length)
                            + " splits=" + (built.splitSourceDirs == null
                            ? 0 : built.splitSourceDirs.length));
        }
        return built;
    }

    public static void evict(String packageName) {
        if (packageName != null) CACHE.remove(packageName);
    }

    private static PackageFacts buildAndWrite(BPackage pkg,
                                              java.util.function.LongFunction<PackageFacts> builder,
                                              long generation, String reason) {
        try {
            PackageFacts built = builder.apply(generation);
            if (built == null) return null;
            writeAtomically(factsFile(pkg.packageName), built.encode());
            CACHE.put(pkg.packageName, built);
            EngineDiag.log("facts", "stage=facts_written pkg=" + pkg.packageName
                    + " gen=" + built.generation + " reason=" + reason
                    + " hostPresent=" + built.hostPresent);
            return built;
        } catch (Throwable t) {
            EngineDiag.log("facts", "stage=facts_write_failed pkg=" + pkg.packageName
                    + " reason=" + reason, t);
            return null;
        }
    }

    private static PackageFacts readValid(BPackage pkg, String[] currentSplits) {
        try {
            File file = factsFile(pkg.packageName);
            if (!file.isFile()) return null;
            PackageFacts facts = PackageFacts.decode(Files.readAllBytes(file.toPath()));
            if (facts == null) {
                EngineDiag.log("facts", "stage=facts_corrupt pkg=" + pkg.packageName);
                return null;
            }
            if (!facts.matchesIdentity(pkg.packageName, pkg.mVersionCode,
                    pkg.baseCodePath, currentSplits)) {
                EngineDiag.log("facts", "stage=facts_stale_identity pkg=" + pkg.packageName
                        + " gen=" + facts.generation);
                return null;
            }
            if (!facts.filesUnchanged(PackageFactsStore::stat)) {
                EngineDiag.log("facts", "stage=facts_stale_files pkg=" + pkg.packageName
                        + " gen=" + facts.generation);
                return null;
            }
            return facts;
        } catch (Throwable t) {
            return null;
        }
    }

    private static long[] stat(String path) {
        if (path == null) return null;
        File file = new File(path);
        if (!file.isFile()) return null;
        return new long[]{file.length(), file.lastModified()};
    }

    static long peekGeneration(File file) {
        try {
            if (file == null || !file.isFile()) return 0L;
            return PackageFacts.peekGeneration(Files.readAllBytes(file.toPath()));
        } catch (Throwable t) {
            return 0L;
        }
    }

    private static void writeAtomically(File target, byte[] data) throws Exception {
        File parent = target.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        File tmp = new File(parent, target.getName() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(data);
            out.getFD().sync();
        }
        if (!tmp.renameTo(target)) {
            Files.write(target.toPath(), data);
            tmp.delete();
        }
    }
}
