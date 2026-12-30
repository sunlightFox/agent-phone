package top.niunaijun.blackbox.core;

import java.util.Objects;

/**
 * One immutable path-redirection rule (P0 slice 1+2, Java side).
 *
 * <p>Every rule carries the {@link #generation} of the mapping table it was
 * built for and a {@link SourceKind} describing what the source prefix
 * denotes, so a stale table from a previous install/launch generation can
 * never silently mix with rules of the current generation. Rules that are
 * different spellings of the same directory (data aliases such as
 * {@code /data/data/<pkg>} and {@code /data/user/<id>/<pkg>}) share an
 * {@link #aliasGroup}; {@link PathMappingTable} validates that one alias
 * group always resolves to one target at one generation.
 *
 * <p>Pure Java (no Android types) so the matching/validation rules are unit
 * tested on the host JVM. Generic mechanism only: no package-name special
 * cases anywhere in this type.
 */
public final class PathMappingRule {

    /** What the source prefix denotes / where the mapping came from. */
    public enum SourceKind {
        /** Credential-encrypted guest data dir aliases. */
        DATA,
        /** {@code <data>/lib} aliases pointing at the native library dir. */
        DATA_LIB,
        /** Device-encrypted guest data dir ({@code /data/user_de/...}). */
        USER_DE,
        /** External {@code Android/data/<pkg>} (independent rule). */
        EXTERNAL_DATA,
        /** External {@code Android/obb/<pkg>} (independent rule). */
        EXTERNAL_OBB,
        /** Whole external storage root ({@code /sdcard}, emulated root). */
        EXTERNAL_ROOT,
        /** ART profile dirs ({@code /data/misc/profiles...}). */
        PROFILES,
        /** Synthesised {@code /proc} entries (cmdline). */
        PROC,
        /** Root-hiding fake paths. */
        HIDE_ROOT,
        /** Identity rule: matched paths are never redirected further. */
        BLACK,
        /** Caller-supplied rule without a more specific kind. */
        GENERIC
    }

    public final String sourcePrefix;
    public final String targetPrefix;
    public final long generation;
    public final SourceKind sourceKind;
    /** Alias group name, or null when the rule has no alias spellings. */
    public final String aliasGroup;

    public PathMappingRule(String sourcePrefix, String targetPrefix,
                           long generation, SourceKind sourceKind,
                           String aliasGroup) {
        this.sourcePrefix = normalize(sourcePrefix, "sourcePrefix");
        this.targetPrefix = normalize(targetPrefix, "targetPrefix");
        if (generation < 0) {
            throw new IllegalArgumentException("generation must be >= 0");
        }
        this.generation = generation;
        this.sourceKind = sourceKind == null ? SourceKind.GENERIC : sourceKind;
        this.aliasGroup = aliasGroup == null || aliasGroup.isEmpty()
                ? null : aliasGroup;
    }

    public PathMappingRule(String sourcePrefix, String targetPrefix,
                           long generation, SourceKind sourceKind) {
        this(sourcePrefix, targetPrefix, generation, sourceKind, null);
    }

    /**
     * Canonical prefix form: absolute, no trailing slash (except the root
     * itself), no empty segments. Rejecting relative or dot-segment
     * prefixes here keeps boundary matching in {@link PathMappingTable}
     * a pure string operation with no hidden normalisation surprises.
     */
    public static String normalize(String prefix, String field) {
        if (prefix == null || prefix.isEmpty()) {
            throw new IllegalArgumentException(field + " required");
        }
        if (!prefix.startsWith("/")) {
            throw new IllegalArgumentException(field + " must be absolute: " + prefix);
        }
        StringBuilder out = new StringBuilder(prefix.length());
        for (String segment : prefix.split("/")) {
            if (segment.isEmpty()) continue;
            if (segment.equals(".") || segment.equals("..")) {
                throw new IllegalArgumentException(
                        field + " must not contain dot segments: " + prefix);
            }
            out.append('/').append(segment);
        }
        return out.length() == 0 ? "/" : out.toString();
    }

    /**
     * Boundary-aware prefix test: {@code /data/data/com.example} matches
     * itself and {@code /data/data/com.example/files} but never
     * {@code /data/data/com.example2/...}. This is the guard against the
     * classic pkg/pkg2 mis-replacement of plain prefix substitution.
     */
    public boolean matches(String path) {
        return isBoundaryPrefix(sourcePrefix, path);
    }

    public static boolean isBoundaryPrefix(String prefix, String path) {
        if (prefix == null || path == null) return false;
        if (path.equals(prefix)) return true;
        if (prefix.equals("/")) return path.startsWith("/");
        return path.length() > prefix.length()
                && path.startsWith(prefix)
                && path.charAt(prefix.length()) == '/';
    }

    /** Applies this rule; caller must have checked {@link #matches}. */
    public String apply(String path) {
        if (sourcePrefix.equals("/")) {
            return targetPrefix.equals("/") ? path : targetPrefix + path;
        }
        return targetPrefix + path.substring(sourcePrefix.length());
    }

    public boolean isIdentity() {
        return sourcePrefix.equals(targetPrefix);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof PathMappingRule)) return false;
        PathMappingRule other = (PathMappingRule) o;
        return generation == other.generation
                && sourcePrefix.equals(other.sourcePrefix)
                && targetPrefix.equals(other.targetPrefix)
                && sourceKind == other.sourceKind
                && Objects.equals(aliasGroup, other.aliasGroup);
    }

    @Override
    public int hashCode() {
        return Objects.hash(sourcePrefix, targetPrefix, generation,
                sourceKind, aliasGroup);
    }

    @Override
    public String toString() {
        return sourceKind + " gen=" + generation
                + (aliasGroup == null ? "" : " alias=" + aliasGroup)
                + " " + sourcePrefix + " -> " + targetPrefix;
    }
}
