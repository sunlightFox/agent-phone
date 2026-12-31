package top.niunaijun.blackbox.core.env;

import java.io.File;
import java.util.Locale;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.utils.FileUtils;


/**
 * Canonical virtual directory layout. Every getter here is the single
 * target spelling for its alias group in the path-mapping table
 * (data / user-de / external-data / external-obb / profiles), so the
 * ApplicationInfo projection, the installer and IOCore redirection can
 * never disagree about where a guest directory lives.
 */
public class BEnvironment {
    private static final File sVirtualRoot = virtualRoot();
    private static final File sExternalVirtualRoot = externalVirtualRoot();

    // Static init must not fail in an isolated stub process, where the
    // storage service is unpublished and getExternalFilesDir() NPEs;
    // a failed clinit poisons every later BEnvironment reference and the
    // guest child service can never bind. Paths are still spelled the
    // same; isolated processes simply cannot create them.
    private static File virtualRoot() {
        try {
            return new File(BlackBoxCore.getContext().getCacheDir().getParent(), "blackbox");
        } catch (Throwable ignored) {
            return new File("/data/user/0/" + BlackBoxCore.getHostPkg() + "/blackbox");
        }
    }

    private static File externalVirtualRoot() {
        try {
            File dir = BlackBoxCore.getContext().getExternalFilesDir("blackbox");
            if (dir != null) return dir;
        } catch (Throwable ignored) {
        }
        return new File(sVirtualRoot, "external");
    }

    public static File JUNIT_JAR = new File(getCacheDir(), "junit.apk");
    public static File EMPTY_JAR = new File(getCacheDir(), "empty.apk");

    public static void load() {
        FileUtils.mkdirs(sVirtualRoot);
        FileUtils.mkdirs(sExternalVirtualRoot);
        FileUtils.mkdirs(getSystemDir());
        FileUtils.mkdirs(getCacheDir());
        FileUtils.mkdirs(getProcDir());
    }

    public static File getVirtualRoot() {
        return sVirtualRoot;
    }

    public static File getExternalVirtualRoot() {
        return sExternalVirtualRoot;
    }

    public static File getSystemDir() {
        return new File(sVirtualRoot, "system");
    }

    public static File getProcDir() {
        return new File(sVirtualRoot, "proc");
    }

    public static File getCacheDir() {
        return new File(sVirtualRoot, "cache");
    }

    public static File getUserInfoConf() {
        return new File(getSystemDir(), "user.conf");
    }

    public static File getAccountsConf() {
        return new File(getSystemDir(), "accounts.conf");
    }

    public static File getUidConf() {
        return new File(getSystemDir(), "uid.conf");
    }

    public static File getSharedUserConf() {
        return new File(getSystemDir(), "shared-user.conf");
    }

    public static File getXPModuleConf() {
        return new File(getSystemDir(), "xposed-module.conf");
    }

    public static File getFakeLocationConf() {
        return new File(getSystemDir(), "fake-location.conf");
    }

    public static File getPackageConf(String packageName) {
        return new File(getAppDir(packageName), "package.conf");
    }

    public static File getExternalUserDir(int userId) {
        // No trailing slash: this path is a mapping-rule target prefix and
        // must compare equal to the canonical (normalised) spelling.
        return new File(sExternalVirtualRoot, String.format(Locale.CHINA, "storage/emulated/%d", userId));
    }

    /** ART profile root; cur/ref per-package dirs live under it. */
    public static File getProfilesDir() {
        return new File(sVirtualRoot, "profiles");
    }

    public static File getProfilesCurDir(String packageName, int userId) {
        requirePackageName(packageName);
        return new File(getProfilesDir(),
                String.format(Locale.CHINA, "cur/%d/%s", userId, packageName));
    }

    public static File getProfilesRefDir(String packageName, int userId) {
        requirePackageName(packageName);
        return new File(getProfilesDir(),
                String.format(Locale.CHINA, "ref/%d/%s", userId, packageName));
    }

    /**
     * Generic guard for per-package directory getters: a package name is
     * one path segment. Anything else would let a crafted name escape
     * its alias-group target tree (and break boundary matching).
     */
    private static void requirePackageName(String packageName) {
        if (packageName == null || packageName.isEmpty()
                || packageName.contains("/") || packageName.contains("..")) {
            throw new IllegalArgumentException("invalid packageName: " + packageName);
        }
    }

    public static File getUserDir(int userId) {
        return new File(sVirtualRoot, String.format(Locale.CHINA, "data/user/%d", userId));
    }

    public static File getExternalObbDir(String packageName, int userId) {
        requirePackageName(packageName);
        return new File(getExternalUserDir(userId), String.format(Locale.CHINA, "Android/obb/%s", packageName));
    }


    public static File getDeDataDir(String packageName, int userId) {
        requirePackageName(packageName);
        return new File(sVirtualRoot, String.format(Locale.CHINA, "data/user_de/%d/%s", userId, packageName));
    }

    public static File getExternalDataDir(String packageName, int userId) {
        requirePackageName(packageName);
        return new File(getExternalUserDir(userId), String.format(Locale.CHINA, "Android/data/%s", packageName));
    }


    public static File getDataDir(String packageName, int userId) {
        requirePackageName(packageName);
        return new File(sVirtualRoot, String.format(Locale.CHINA, "data/user/%d/%s", userId, packageName));
    }

    public static File getProcDir(int pid) {
        File file = new File(getProcDir(), String.format(Locale.CHINA, "%d", pid));
        FileUtils.mkdirs(file);
        return file;
    }

    public static File getExternalDataFilesDir(String packageName, int userId) {
        return new File(getExternalDataDir(packageName, userId), "files");
    }

    public static File getDataFilesDir(String packageName, int userId) {
        return new File(getDataDir(packageName, userId), "files");
    }

    public static File getExternalDataCacheDir(String packageName, int userId) {
        return new File(getExternalDataDir(packageName, userId), "cache");
    }

    public static File getDataCacheDir(String packageName, int userId) {
        return new File(getDataDir(packageName, userId), "cache");
    }

    public static File getDataLibDir(String packageName, int userId) {
        return new File(getDataDir(packageName, userId), "lib");
    }

    public static File getDataDatabasesDir(String packageName, int userId) {
        return new File(getDataDir(packageName, userId), "databases");
    }

    public static File getAppRootDir() {
        return getAppDir("");
    }

    public static File getAppDir(String packageName) {
        return new File(sVirtualRoot, "data/app/" + packageName);
    }

    public static File getBaseApkDir(String packageName) {
        return new File(sVirtualRoot, "data/app/" + packageName + "/base.apk");
    }

    public static File getAppLibDir(String packageName) {
        return new File(getAppDir(packageName), "lib");
    }

    public static File getXSharedPreferences(String packageName, String prefFileName) {
       return new File(BEnvironment.getDataDir(packageName, BlackBoxCore.getUserId()), "shared_prefs/" + prefFileName + ".xml");
    }
}
