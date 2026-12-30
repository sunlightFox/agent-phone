package top.niunaijun.blackbox.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Split/native namespace snapshot with generation consistency checks
 * (P0 slice 2, Java side).
 *
 * <p>{@code splitNames}, {@code splitSourceDirs},
 * {@code splitPublicSourceDirs}, the base source/public dirs and
 * {@code nativeLibraryDir} together form the namespace {@code LoadedApk}
 * builds the dex path and the native library namespace from. They must
 * all come from <b>one generation</b> of one source (install-time facts,
 * a host-PM refresh, or the guest-local install). The old code refreshed
 * each field independently when non-null, so a partial host refresh
 * could pair split names of generation N with source dirs / native dir
 * of generation N-1 - a namespace that never existed on either side.
 *
 * <p>This value type captures the whole namespace at once, stamps it
 * with {@link #generation} and {@link #sourceKind}, validates the
 * parallel-array invariants, and offers an all-or-nothing adoption rule:
 * a candidate namespace replaces the current one only when it is
 * complete and valid; otherwise the current namespace is kept whole.
 *
 * <p>Pure Java, generic mechanism only (no package-name special cases).
 */
public final class PathMappingNamespace {

    /** Where this namespace snapshot was derived from. */
    public enum SourceKind {
        /** Install-time immutable facts (carries the facts generation). */
        FACTS,
        /** Fresh host PackageManager view of a reference install. */
        HOST_REFERENCE,
        /** Guest-local install under the virtual root. */
        GUEST_INSTALL,
        /** Legacy generative derivation, generation unknown (0). */
        LEGACY
    }

    /** 0 = generation unknown (legacy derivation); facts use >= 1. */
    public final long generation;
    public final SourceKind sourceKind;
    public final String baseSourceDir;
    public final String basePublicSourceDir;
    public final String[] splitNames;
    public final String[] splitSourceDirs;
    public final String[] splitPublicSourceDirs;
    public final String nativeLibraryDir;

    public PathMappingNamespace(long generation, SourceKind sourceKind,
                                String baseSourceDir, String basePublicSourceDir,
                                String[] splitNames, String[] splitSourceDirs,
                                String[] splitPublicSourceDirs,
                                String nativeLibraryDir) {
        if (generation < 0) {
            throw new IllegalArgumentException("generation must be >= 0");
        }
        this.generation = generation;
        this.sourceKind = sourceKind == null ? SourceKind.LEGACY : sourceKind;
        this.baseSourceDir = emptyToNull(baseSourceDir);
        this.basePublicSourceDir = emptyToNull(basePublicSourceDir);
        this.splitNames = copy(splitNames);
        this.splitSourceDirs = copy(splitSourceDirs);
        this.splitPublicSourceDirs = copy(splitPublicSourceDirs);
        this.nativeLibraryDir = emptyToNull(nativeLibraryDir);
    }

    private static String emptyToNull(String s) {
        return s == null || s.isEmpty() ? null : s;
    }

    private static String[] copy(String[] in) {
        return in == null ? null : in.clone();
    }

    private static int length(String[] a) {
        return a == null ? 0 : a.length;
    }

    /**
     * Structural/generation invariants. Returns every problem found
     * (empty list = consistent namespace):
     * parallel split arrays equal length, no null/empty/duplicate split
     * names, no null/empty split paths, base source/public agree when
     * both present, and a facts-stamped namespace must carry a real
     * generation.
     */
    public List<String> validate() {
        List<String> problems = new ArrayList<>();
        if (sourceKind == SourceKind.FACTS && generation < 1) {
            problems.add("facts namespace without generation");
        }
        int names = length(splitNames);
        int sources = length(splitSourceDirs);
        int publics = length(splitPublicSourceDirs);
        if (names != sources || sources != publics) {
            problems.add("split array length mismatch names=" + names
                    + " sourceDirs=" + sources + " publicSourceDirs=" + publics);
        }
        Set<String> seenNames = new HashSet<>();
        for (int i = 0; i < names; i++) {
            String name = splitNames[i];
            if (name == null || name.isEmpty()) {
                problems.add("empty split name at " + i);
            } else if (!seenNames.add(name)) {
                problems.add("duplicate split name " + name);
            }
        }
        checkPaths(splitSourceDirs, "splitSourceDirs", problems);
        checkPaths(splitPublicSourceDirs, "splitPublicSourceDirs", problems);
        if (baseSourceDir != null && basePublicSourceDir != null
                && !baseSourceDir.equals(basePublicSourceDir)) {
            problems.add("base source/public mismatch " + baseSourceDir
                    + " vs " + basePublicSourceDir);
        }
        return problems;
    }

    private static void checkPaths(String[] paths, String field,
                                   List<String> problems) {
        if (paths == null) return;
        for (int i = 0; i < paths.length; i++) {
            if (paths[i] == null || paths[i].isEmpty()) {
                problems.add("empty " + field + " entry at " + i);
            } else if (!paths[i].startsWith("/")) {
                problems.add("relative " + field + " entry at " + i
                        + ": " + paths[i]);
            }
        }
    }

    public boolean isValid() {
        return validate().isEmpty();
    }

    /**
     * True when both namespaces are stamped with the same known
     * generation. Unknown (0) never proves sameness.
     */
    public boolean sameGenerationAs(PathMappingNamespace other) {
        return other != null && generation >= 1
                && generation == other.generation;
    }

    /**
     * All-or-nothing adoption: {@code candidate} replaces {@code current}
     * only when the candidate is valid <b>and</b> complete relative to
     * the current namespace (it must not silently drop splits or the
     * native dir the current namespace has - that is exactly the partial
     * refresh that mixed generations). A candidate stamped with an older
     * known generation than the current one is stale and rejected.
     * Returns the namespace to use (never a field-wise mix).
     */
    public static PathMappingNamespace adopt(PathMappingNamespace current,
                                             PathMappingNamespace candidate) {
        if (candidate == null || !candidate.isValid()) return current;
        if (current == null) return candidate;
        if (current.generation >= 1 && candidate.generation >= 1
                && candidate.generation < current.generation) {
            return current;
        }
        if (length(current.splitSourceDirs) > 0
                && length(candidate.splitSourceDirs) == 0) {
            return current;
        }
        if (current.nativeLibraryDir != null
                && candidate.nativeLibraryDir == null) {
            return current;
        }
        return candidate;
    }

    /**
     * Deterministic generic repair of a legacy namespace whose parallel
     * arrays disagree: split source dirs are the ground truth (they are
     * what gets loaded); names are re-derived from source file names and
     * public dirs fall back to the source dirs when their length
     * disagrees. Already-valid namespaces are returned unchanged.
     */
    public PathMappingNamespace repaired() {
        if (isValid()) return this;
        int sources = length(splitSourceDirs);
        String[] names = splitNames;
        if (length(names) != sources) {
            names = sources == 0 ? null : new String[sources];
            for (int i = 0; i < sources; i++) {
                String existing = splitNames != null && i < splitNames.length
                        ? splitNames[i] : null;
                names[i] = existing != null && !existing.isEmpty()
                        ? existing : deriveSplitName(splitSourceDirs[i], i);
            }
        }
        String[] publics = splitPublicSourceDirs;
        if (length(publics) != sources) {
            publics = sources == 0 ? null : splitSourceDirs.clone();
        }
        String publicBase = basePublicSourceDir;
        if (baseSourceDir != null && publicBase != null
                && !baseSourceDir.equals(publicBase)) {
            publicBase = baseSourceDir;
        }
        return new PathMappingNamespace(generation, sourceKind,
                baseSourceDir, publicBase, names, splitSourceDirs, publics,
                nativeLibraryDir);
    }

    /** {@code split_config.arm64_v8a.apk} -&gt; {@code config.arm64_v8a}. */
    static String deriveSplitName(String sourceDir, int index) {
        if (sourceDir == null || sourceDir.isEmpty()) return "split_" + index;
        String name = sourceDir.substring(sourceDir.lastIndexOf('/') + 1);
        if (name.endsWith(".apk")) name = name.substring(0, name.length() - 4);
        if (name.startsWith("split_")) name = name.substring("split_".length());
        return name.isEmpty() ? "split_" + index : name;
    }

    public List<String> splitNameList() {
        return splitNames == null ? Collections.emptyList()
                : Collections.unmodifiableList(Arrays.asList(splitNames.clone()));
    }

    @Override
    public String toString() {
        return sourceKind + " gen=" + generation
                + " splits=" + length(splitSourceDirs)
                + " native=" + nativeLibraryDir
                + " base=" + baseSourceDir;
    }
}
