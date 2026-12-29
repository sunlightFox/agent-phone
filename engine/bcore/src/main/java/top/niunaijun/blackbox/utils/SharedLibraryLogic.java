package top.niunaijun.blackbox.utils;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.io.File;

/**
 * guest 共享库注入纯逻辑（集成修复，vc33 美团 NoClassDefFound
 * org.apache.http.*）：guest manifest 的 uses-library
 * org.apache.http.legacy 在虚拟 PM 下不会被系统解析进
 * sharedLibraryFiles，引擎须通用补入（与 trichrome 等宿主共享库
 * 同机制：保留已有、只补不换）。
 *
 * 旧 fixJar 二选一：Q+ 且 legacy.jar 存在才加它，否则加
 * legacy.boot.jar。Q+ 设备上 boot.jar 多已不存在——存在性检查
 * 一旦误判（IO 重定向/ROM 路径差异），注入的就是不存在的路径，
 * 类加载器静默跳过 → NoClassDefFound。本类改为：候选按 SDK
 * 偏好排序、把所有实际存在的候选都补入（多一个存在的 jar 无害，
 * 缺了正确的才致命）；一个都不存在时仍补偏好首选并由调用方告警，
 * 不假装已解决。已有列表含错误变体（如持久化的 boot.jar）时
 * 仍补正确变体，不因「已有 apache」跳过。
 */
public final class SharedLibraryLogic {
    private SharedLibraryLogic() {}

    public static final String APACHE_LEGACY_JAR =
            "/system/framework/org.apache.http.legacy.jar";
    public static final String APACHE_LEGACY_BOOT_JAR =
            "/system/framework/org.apache.http.legacy.boot.jar";
    public static final String APACHE_LIBRARY_NAME = "org.apache.http.legacy";

    /** 存在性判定（调用方传 File::exists，单测可注入）。 */
    public interface Exists {
        boolean exists(String path);
    }

    /** apache legacy 候选路径（SDK 偏好序：Q+ 先 legacy.jar，旧版先 boot.jar）。 */
    public static List<String> apacheCandidates(int sdkInt) {
        List<String> out = new ArrayList<>();
        if (sdkInt >= 29) {
            out.add(APACHE_LEGACY_JAR);
            out.add(APACHE_LEGACY_BOOT_JAR);
        } else {
            out.add(APACHE_LEGACY_BOOT_JAR);
            out.add(APACHE_LEGACY_JAR);
        }
        return out;
    }

    /**
     * 实际要补入的 apache 路径：所有存在的候选（偏好序）；
     * 都不存在时返回偏好首选单元素（调用方据此告警归因保留）。
     */
    public static List<String> resolvedApachePaths(int sdkInt, Exists exists) {
        List<String> candidates = apacheCandidates(sdkInt);
        List<String> out = new ArrayList<>();
        for (String c : candidates) {
            if (exists != null && exists.exists(c)) out.add(c);
        }
        if (out.isEmpty()) out.add(candidates.get(0));
        return out;
    }

    /** 是否一个候选都不存在（补入的只是偏好路径，归因须保留）。 */
    public static boolean noneExists(int sdkInt, Exists exists) {
        for (String c : apacheCandidates(sdkInt)) {
            if (exists != null && exists.exists(c)) return false;
        }
        return true;
    }

    /**
     * 通用 uses-library 解析（v526 美团后台仍缺 org.apache.http）：
     * guest manifest 声明的 uses-library/uses-optional-library 名称
     * 按系统共享库表（名称→实际路径，调用方从真实 PM
     * getSharedLibraries 取得）解析为路径，只补实际存在的；
     * org.apache.http.legacy 特殊处理为全部存在的候选变体
     * （系统表路径可能指向 boot.jar 而设备实际只有 legacy.jar）。
     * 未声明 apache 时调用方仍无条件补 apache（部分 guest 反射/
     * 动态加载 org.apache.http 而未声明，见 fixJar）。
     */
    public static List<String> resolveUsesLibraries(int sdkInt,
            List<String> libraryNames, Map<String, String> systemLibPaths,
            Exists exists) {
        Set<String> out = new LinkedHashSet<>();
        if (libraryNames != null) {
            for (String name : libraryNames) {
                if (name == null || name.trim().isEmpty()) continue;
                String n = name.trim();
                if (APACHE_LIBRARY_NAME.equals(n)) {
                    for (String c : apacheCandidates(sdkInt))
                        if (exists != null && exists.exists(c)) out.add(c);
                    continue;
                }
                String path = systemLibPaths == null ? null : systemLibPaths.get(n);
                if (path != null && !path.trim().isEmpty()
                        && exists != null && exists.exists(path.trim()))
                    out.add(path.trim());
            }
        }
        return new ArrayList<>(out);
    }

    /**
     * bind 时要补进 guest 类加载器 dex 路径的共享库（v526 实证：
     * 美团主进程 DexPathList 只有 base.apk，ai.sharedLibraryFiles
     * 未进入类加载器——LoadedApk 缓存/classloader-context 均可能
     * 丢弃，单靠 ai 注入不可靠）：取 ai.sharedLibraryFiles 中实际
     * 存在且为 jar/apk 的路径，保序去重；类加载器已有则调用方
     * 按 dexPath 字符串跳过，重复 addDexPath 无害但避免无谓膨胀。
     */
    public static List<String> dexPathsToAdd(String[] sharedLibraryFiles,
                                             Exists exists) {
        Set<String> out = new LinkedHashSet<>();
        if (sharedLibraryFiles != null) {
            for (String path : sharedLibraryFiles) {
                if (path == null || path.trim().isEmpty()) continue;
                String p = path.trim();
                String low = p.toLowerCase(java.util.Locale.ROOT);
                if (!low.endsWith(".jar") && !low.endsWith(".apk")) continue;
                if (exists != null && !exists.exists(p)) continue;
                out.add(p);
            }
        }
        return new ArrayList<>(out);
    }

    /**
     * Native search directories that must accompany shared-library dex paths.
     * Android's PathClassLoader does not reliably add native directories when
     * an APK is appended with addDexPath.  Keep the calculation pure so the
     * bind-time reflection can be tested without an Android runtime.
     */
    public static List<String> nativeLibraryPaths(String nativeLibraryDir,
            String[] sharedLibraryFiles, String abi, Exists exists) {
        Set<String> out = new LinkedHashSet<>();
        addNativePath(out, nativeLibraryDir, exists);
        if (sharedLibraryFiles == null || abi == null || abi.trim().isEmpty()) {
            return new ArrayList<>(out);
        }
        String normalizedAbi = abi.trim();
        for (String shared : sharedLibraryFiles) {
            if (shared == null || shared.trim().isEmpty()) continue;
            String path = shared.trim();
            String lower = path.toLowerCase(java.util.Locale.ROOT);
            if (!lower.endsWith(".apk")) continue;
            File apk = new File(path);
            File parent = apk.getParentFile();
            if (parent == null) continue;
            // Extracted APKs use the install-directory lib layout. Keep the
            // APK itself as a last candidate for zip-backed native elements.
            addNativePath(out, new File(parent, "lib/" + normalizedAbi).getPath(), exists);
            addNativePath(out, new File(parent, normalizedAbi).getPath(), exists);
            addNativePath(out, path, exists);
        }
        return new ArrayList<>(out);
    }

    private static void addNativePath(Set<String> out, String path, Exists exists) {
        if (path == null || path.trim().isEmpty()) return;
        String normalized = path.trim();
        if (exists == null || exists.exists(normalized)) out.add(normalized);
    }

    /**
     * 合并 sharedLibraryFiles：保留已有（trichrome 等，保序去重、
     * 去 null/空），再补入 resolvedApachePaths 中未包含的路径。
     */
    public static String[] merge(String[] existing, List<String> apachePaths) {
        Set<String> out = new LinkedHashSet<>();
        if (existing != null) {
            for (String s : existing) {
                if (s != null && !s.trim().isEmpty()) out.add(s);
            }
        }
        if (apachePaths != null) {
            for (String s : apachePaths) {
                if (s != null && !s.trim().isEmpty()) out.add(s);
            }
        }
        return out.toArray(new String[0]);
    }
}
