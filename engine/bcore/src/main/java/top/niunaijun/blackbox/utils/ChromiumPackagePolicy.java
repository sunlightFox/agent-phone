package top.niunaijun.blackbox.utils;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/** Pure split and ABI metadata rules used when cloning a Chromium package. */
public final class ChromiumPackagePolicy {
    private ChromiumPackagePolicy() {}

    public static String[] splitNames(String[] sourceDirs, String[] existingNames) {
        if (sourceDirs == null || sourceDirs.length == 0) return existingNames;
        String[] names = new String[sourceDirs.length];
        for (int i = 0; i < sourceDirs.length; i++) {
            String name = existingNames != null && existingNames.length == sourceDirs.length
                    ? existingNames[i] : null;
            if (name == null || name.isEmpty()) {
                name = sourceDirs[i] == null ? "split_" + i
                        : new File(sourceDirs[i]).getName();
            }
            if (name.endsWith(".apk")) name = name.substring(0, name.length() - 4);
            if (name.startsWith("split_")) name = name.substring("split_".length());
            names[i] = name;
        }
        return names;
    }

    /**
     * Keep the host ABI for clone references. File installs choose the first
     * ABI present in base/split APKs that is supported by this process.
     */
    public static String choosePrimaryAbi(boolean cloneReference, String hostAbi,
            List<String> apkAbis, String[] supportedAbis, String fallbackAbi) {
        if (cloneReference && hostAbi != null && !hostAbi.isEmpty()) return hostAbi;
        if (apkAbis != null && supportedAbis != null) {
            for (String supported : supportedAbis) {
                if (supported != null && apkAbis.contains(supported)) return supported;
            }
        }
        if (apkAbis != null) {
            for (String abi : apkAbis) {
                if (abi != null && !abi.isEmpty()) return abi;
            }
        }
        return fallbackAbi;
    }

    public static String compatibleSecondaryAbi(String primary, String secondary) {
        if (secondary == null || secondary.equals(primary)) return null;
        boolean primary64 = is64(primary);
        boolean secondary64 = is64(secondary);
        return primary64 == secondary64 ? secondary : null;
    }

    public static List<String> appendUnique(List<String> values, String value) {
        if (values == null) values = new ArrayList<>();
        if (value != null && !value.isEmpty() && !values.contains(value)) values.add(value);
        return values;
    }

    private static boolean is64(String abi) {
        return "arm64-v8a".equals(abi) || "x86_64".equals(abi)
                || "riscv64".equals(abi);
    }
}
