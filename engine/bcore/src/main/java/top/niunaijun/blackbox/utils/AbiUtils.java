package top.niunaijun.blackbox.utils;

import java.io.File;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import top.niunaijun.blackbox.BlackBoxCore;
import android.os.Build;


public class AbiUtils {
    private final Set<String> mLibs = new HashSet<>();
    private static final Map<File, AbiUtils> sAbiUtilsMap = new HashMap<>();
    // final14 C2: static-fact cache keyed by path+length+mtime (install generation)
    private static final java.util.concurrent.ConcurrentHashMap<String, String> sBestAbiCache =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final String NO_ABI = "";

    public static boolean isSupport(File apkFile) {
        AbiUtils abiUtils = sAbiUtilsMap.get(apkFile);
        if (abiUtils == null) {
            abiUtils = new AbiUtils(apkFile);
            sAbiUtilsMap.put(apkFile, abiUtils);
        }
        if (abiUtils.isEmptyAib()) {
            return true;
        }

        if (BlackBoxCore.is64Bit()) {
            return abiUtils.is64Bit();
        } else {
            return abiUtils.is32Bit();
        }
    }

    /** Best ABI found in an APK, ordered by the current process ABI preference. */
    public static String bestAbi(File apkFile) {
        if (apkFile == null) return null;
        String cacheKey = apkFile.getAbsolutePath() + "|" + apkFile.length() + "|" + apkFile.lastModified();
        String cachedAbi = sBestAbiCache.get(cacheKey);
        if (cachedAbi != null) return cachedAbi.isEmpty() ? null : cachedAbi;
        String result = bestAbiUncached(apkFile);
        sBestAbiCache.put(cacheKey, result == null ? NO_ABI : result);
        return result;
    }

    private static String bestAbiUncached(File apkFile) {
        Set<String> found = new LinkedHashSet<>();
        ZipFile zipFile = null;
        try {
            zipFile = new ZipFile(apkFile);
            Enumeration<? extends ZipEntry> entries = zipFile.entries();
            while (entries.hasMoreElements()) {
                String name = entries.nextElement().getName();
                if (!name.startsWith("lib/") || !name.endsWith(".so")) continue;
                int slash = name.indexOf('/', 4);
                if (slash <= 4) continue;
                String abi = name.substring(4, slash);
                if (isKnownAbi(abi)) found.add(abi);
            }
        } catch (Exception ignored) {
            return null;
        } finally {
            CloseUtils.close(zipFile);
        }
        if (found.isEmpty()) return null;
        if (Build.SUPPORTED_ABIS != null) {
            for (String supported : Build.SUPPORTED_ABIS) {
                if (found.contains(supported)) return supported;
            }
        }
        return found.iterator().next();
    }

    private static boolean isKnownAbi(String abi) {
        return "arm64-v8a".equals(abi) || "armeabi-v7a".equals(abi)
                || "armeabi".equals(abi) || "x86_64".equals(abi)
                || "x86".equals(abi) || "riscv64".equals(abi);
    }

    public AbiUtils(File apkFile) {
        ZipFile zipFile = null;
        try {
            zipFile = new ZipFile(apkFile);
            Enumeration<? extends ZipEntry> entries = zipFile.entries();
            while (entries.hasMoreElements()) {
                ZipEntry zipEntry = entries.nextElement();
                String name = zipEntry.getName();
                if (!name.startsWith("lib/") || !name.endsWith(".so")) continue;
                int slash = name.indexOf('/', 4);
                if (slash <= 4) continue;
                String abi = name.substring(4, slash);
                if (isKnownAbi(abi)) mLibs.add(abi);
            }
        } catch (Exception e) {
            e.printStackTrace();
        } finally {
            CloseUtils.close(zipFile);
        }
    }

    public boolean is64Bit() {
        return mLibs.contains("arm64-v8a") || mLibs.contains("x86_64")
                || mLibs.contains("riscv64");
    }

    public boolean is32Bit() {
        return mLibs.contains("armeabi") || mLibs.contains("armeabi-v7a")
                || mLibs.contains("x86");
    }

    public boolean isEmptyAib() {
        return mLibs.isEmpty();
    }
}
