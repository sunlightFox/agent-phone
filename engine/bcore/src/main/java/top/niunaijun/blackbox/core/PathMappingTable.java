package top.niunaijun.blackbox.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Immutable, validated path-mapping table (P0 slice 1+2, Java side).
 *
 * <p>Matching semantics, replacing the old shortest-prefix trie +
 * {@code String.replace} behaviour:
 * <ul>
 *   <li><b>Longest prefix wins</b> - {@code Android/data/<pkg>} beats the
 *       whole-{@code /sdcard} root rule, {@code <data>/lib} beats
 *       {@code <data>}, profile {@code cur/ref} beats the profiles root.</li>
 *   <li><b>Boundary checked</b> - a prefix only matches the path itself or
 *       a {@code /}-separated descendant, so {@code .../com.example} never
 *       rewrites {@code .../com.example2/...} (pkg/pkg2).</li>
 *   <li><b>Prefix replaced once</b> - only the matched head is substituted,
 *       never every occurrence in the string.</li>
 *   <li><b>Idempotent</b> - a path already under some rule's target is
 *       returned unchanged, so double redirection (Java stub + native
 *       callback) cannot nest virtual roots.</li>
 *   <li><b>Generation consistent</b> - merging a rule for an existing
 *       source from a newer generation replaces it; a stale (older)
 *       generation is rejected instead of mixing generations. Alias
 *       groups must share one target and one generation.</li>
 * </ul>
 *
 * <p>Pure Java, generic mechanism only (no package-name special cases).
 */
public final class PathMappingTable {

    /** Rules sorted longest-source-first; unmodifiable. */
    private final List<PathMappingRule> rules;
    private final long generation;

    private PathMappingTable(List<PathMappingRule> sorted, long generation) {
        this.rules = Collections.unmodifiableList(sorted);
        this.generation = generation;
    }

    public static PathMappingTable empty() {
        return new PathMappingTable(new ArrayList<>(), 0L);
    }

    /**
     * Builds and validates a table. Duplicate sources resolve to the
     * highest generation; equal-generation duplicates must agree on the
     * target. Alias groups must agree on target + generation.
     *
     * @throws IllegalArgumentException on any inconsistency
     */
    public static PathMappingTable of(List<PathMappingRule> input) {
        Map<String, PathMappingRule> bySource = new LinkedHashMap<>();
        if (input != null) {
            for (PathMappingRule rule : input) {
                if (rule == null) continue;
                PathMappingRule existing = bySource.get(rule.sourcePrefix);
                if (existing == null) {
                    bySource.put(rule.sourcePrefix, rule);
                } else if (rule.generation > existing.generation) {
                    bySource.put(rule.sourcePrefix, rule);
                } else if (rule.generation == existing.generation
                        && !rule.targetPrefix.equals(existing.targetPrefix)) {
                    throw new IllegalArgumentException(
                            "conflicting targets at generation "
                                    + rule.generation + " for "
                                    + rule.sourcePrefix + ": "
                                    + existing.targetPrefix + " vs "
                                    + rule.targetPrefix);
                }
                // Older generation for a known source: stale, dropped.
            }
        }
        List<PathMappingRule> sorted = new ArrayList<>(bySource.values());
        validateAliases(sorted);
        sorted.sort(Comparator
                .comparingInt((PathMappingRule r) -> r.sourcePrefix.length())
                .reversed()
                .thenComparing(r -> r.sourcePrefix));
        long gen = 0L;
        for (PathMappingRule rule : sorted) gen = Math.max(gen, rule.generation);
        return new PathMappingTable(sorted, gen);
    }

    private static void validateAliases(List<PathMappingRule> rules) {
        Map<String, PathMappingRule> aliasHead = new LinkedHashMap<>();
        for (PathMappingRule rule : rules) {
            if (rule.aliasGroup == null) continue;
            PathMappingRule head = aliasHead.get(rule.aliasGroup);
            if (head == null) {
                aliasHead.put(rule.aliasGroup, rule);
            } else if (!head.targetPrefix.equals(rule.targetPrefix)
                    || head.generation != rule.generation
                    || head.sourceKind != rule.sourceKind) {
                throw new IllegalArgumentException(
                        "alias group '" + rule.aliasGroup
                                + "' is inconsistent: " + head + " vs " + rule);
            }
        }
    }

    /**
     * Returns a new table with {@code rule} merged in. A rule from an
     * older generation than the table's current rule for the same source
     * is ignored (stale generation never overwrites current mappings).
     * Upgrading one member of an alias group alone is rejected by alias
     * validation: generation upgrades replace the whole table.
     */
    public PathMappingTable withRule(PathMappingRule rule) {
        if (rule == null) return this;
        List<PathMappingRule> merged = new ArrayList<>(rules);
        merged.add(rule);
        return of(merged);
    }

    public List<PathMappingRule> rules() {
        return rules;
    }

    /** Highest rule generation in the table (0 when empty). */
    public long generation() {
        return generation;
    }

    public boolean isEmpty() {
        return rules.isEmpty();
    }

    /** The winning rule for {@code path}, or null when nothing matches. */
    public PathMappingRule match(String path) {
        if (path == null || path.isEmpty()) return null;
        for (PathMappingRule rule : rules) {
            if (rule.matches(path)) return rule;
        }
        return null;
    }

    /**
     * Redirects {@code path} by the longest boundary-matching rule.
     * Unmatched paths, identity (black) matches and paths already under a
     * rule target are returned unchanged.
     */
    public String redirect(String path) {
        if (path == null || path.isEmpty()) return path;
        PathMappingRule winner = match(path);
        if (winner == null || winner.isIdentity()) return path;
        // Idempotence: already redirected into a target tree. Only when
        // the target match is at least as specific as the source match,
        // so a target nested under another rule's source still resolves
        // by longest prefix.
        for (PathMappingRule rule : rules) {
            if (!rule.isIdentity()
                    && rule.targetPrefix.length() >= winner.sourcePrefix.length()
                    && PathMappingRule.isBoundaryPrefix(rule.targetPrefix, path)) {
                return path;
            }
        }
        return winner.apply(path);
    }

    /**
     * Canonical guest mapping table: data aliases, {@code user_de},
     * independent external {@code Android/data} + {@code Android/obb}
     * rules, external root and ART profiles - all stamped with one
     * {@code generation}. Both host-user and guest-user spellings of each
     * per-user path are registered as one alias group (deduplicated when
     * the ids coincide), because guests construct paths from both the
     * host user id they observe and their virtual user id.
     *
     * <p>Null/empty targets skip that rule family (e.g. no external
     * storage), matching the previous conditional registration.
     */
    public static PathMappingTable forGuest(
            String packageName, int hostUserId, int guestUserId,
            String dataDir, String deDataDir, String nativeLibraryDir,
            String externalRootDir, String externalDataDir,
            String externalObbDir, String profilesRootDir,
            long generation) {
        if (packageName == null || packageName.isEmpty()
                || packageName.contains("/") || packageName.contains("..")) {
            throw new IllegalArgumentException("invalid packageName: " + packageName);
        }
        List<PathMappingRule> out = new ArrayList<>();
        int[] userIds = hostUserId == guestUserId
                ? new int[]{hostUserId}
                : new int[]{hostUserId, guestUserId};

        if (notEmpty(nativeLibraryDir)) {
            addAlias(out, "/data/data/" + packageName + "/lib",
                    nativeLibraryDir, generation,
                    PathMappingRule.SourceKind.DATA_LIB, "data-lib");
            for (int uid : userIds) {
                addAlias(out, "/data/user/" + uid + "/" + packageName + "/lib",
                        nativeLibraryDir, generation,
                        PathMappingRule.SourceKind.DATA_LIB, "data-lib");
            }
        }
        if (notEmpty(dataDir)) {
            addAlias(out, "/data/data/" + packageName, dataDir, generation,
                    PathMappingRule.SourceKind.DATA, "data");
            for (int uid : userIds) {
                addAlias(out, "/data/user/" + uid + "/" + packageName,
                        dataDir, generation,
                        PathMappingRule.SourceKind.DATA, "data");
            }
        }
        if (notEmpty(deDataDir)) {
            for (int uid : userIds) {
                addAlias(out, "/data/user_de/" + uid + "/" + packageName,
                        deDataDir, generation,
                        PathMappingRule.SourceKind.USER_DE, "user-de");
            }
        }
        if (notEmpty(externalDataDir)) {
            addAlias(out, "/sdcard/Android/data/" + packageName,
                    externalDataDir, generation,
                    PathMappingRule.SourceKind.EXTERNAL_DATA, "external-data");
            for (int uid : userIds) {
                addAlias(out, "/storage/emulated/" + uid
                                + "/Android/data/" + packageName,
                        externalDataDir, generation,
                        PathMappingRule.SourceKind.EXTERNAL_DATA, "external-data");
            }
        }
        if (notEmpty(externalObbDir)) {
            addAlias(out, "/sdcard/Android/obb/" + packageName,
                    externalObbDir, generation,
                    PathMappingRule.SourceKind.EXTERNAL_OBB, "external-obb");
            for (int uid : userIds) {
                addAlias(out, "/storage/emulated/" + uid
                                + "/Android/obb/" + packageName,
                        externalObbDir, generation,
                        PathMappingRule.SourceKind.EXTERNAL_OBB, "external-obb");
            }
        }
        if (notEmpty(externalRootDir)) {
            addAlias(out, "/sdcard", externalRootDir, generation,
                    PathMappingRule.SourceKind.EXTERNAL_ROOT, "external-root");
            for (int uid : userIds) {
                addAlias(out, "/storage/emulated/" + uid, externalRootDir,
                        generation, PathMappingRule.SourceKind.EXTERNAL_ROOT,
                        "external-root");
            }
        }
        if (notEmpty(profilesRootDir)) {
            String root = PathMappingRule.normalize(profilesRootDir, "profilesRootDir");
            for (int uid : userIds) {
                addAlias(out, "/data/misc/profiles/cur/" + uid + "/" + packageName,
                        root + "/cur/" + guestUserId + "/" + packageName,
                        generation, PathMappingRule.SourceKind.PROFILES,
                        "profiles-cur");
                addAlias(out, "/data/misc/profiles/ref/" + uid + "/" + packageName,
                        root + "/ref/" + guestUserId + "/" + packageName,
                        generation, PathMappingRule.SourceKind.PROFILES,
                        "profiles-ref");
            }
            out.add(new PathMappingRule("/data/misc/profiles", root,
                    generation, PathMappingRule.SourceKind.PROFILES));
        }
        return of(out);
    }

    private static boolean notEmpty(String s) {
        return s != null && !s.isEmpty();
    }

    private static void addAlias(List<PathMappingRule> out, String source,
                                 String target, long generation,
                                 PathMappingRule.SourceKind kind, String group) {
        out.add(new PathMappingRule(source, target, generation, kind, group));
    }
}
