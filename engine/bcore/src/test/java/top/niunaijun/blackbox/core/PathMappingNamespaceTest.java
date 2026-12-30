package top.niunaijun.blackbox.core;

import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/** P0 slice 2: split/native namespace generation consistency. */
public class PathMappingNamespaceTest {

    private static PathMappingNamespace ns(long generation,
            PathMappingNamespace.SourceKind kind,
            String[] names, String[] sources, String[] publics,
            String nativeDir) {
        return new PathMappingNamespace(generation, kind,
                "/data/app/com.example.guest/base.apk",
                "/data/app/com.example.guest/base.apk",
                names, sources, publics, nativeDir);
    }

    private static PathMappingNamespace valid(long generation,
            PathMappingNamespace.SourceKind kind) {
        String[] sources = {
                "/data/app/com.example.guest/split_config.arm64_v8a.apk",
                "/data/app/com.example.guest/split_config.zh.apk"};
        return ns(generation, kind,
                new String[]{"config.arm64_v8a", "config.zh"},
                sources, sources.clone(),
                "/data/app/com.example.guest/lib/arm64");
    }

    @Test
    public void consistentNamespaceValidates() {
        PathMappingNamespace facts = valid(4, PathMappingNamespace.SourceKind.FACTS);
        assertTrue(facts.isValid());
        assertEquals(4L, facts.generation);
        assertTrue(facts.sameGenerationAs(
                valid(4, PathMappingNamespace.SourceKind.FACTS)));
        assertFalse(facts.sameGenerationAs(
                valid(5, PathMappingNamespace.SourceKind.FACTS)));
        // Unknown generation never proves sameness.
        assertFalse(valid(0, PathMappingNamespace.SourceKind.LEGACY)
                .sameGenerationAs(valid(0, PathMappingNamespace.SourceKind.LEGACY)));
        // No splits + no native dir is a consistent namespace.
        assertTrue(ns(1, PathMappingNamespace.SourceKind.FACTS,
                null, null, null, null).isValid());
    }

    @Test
    public void mixedLengthArraysAreInvalid() {
        // Names of one generation, source dirs of another.
        PathMappingNamespace mixed = ns(4, PathMappingNamespace.SourceKind.FACTS,
                new String[]{"config.arm64_v8a"},
                new String[]{"/a/split_config.arm64_v8a.apk",
                        "/a/split_config.zh.apk"},
                new String[]{"/a/split_config.arm64_v8a.apk",
                        "/a/split_config.zh.apk"},
                "/a/lib/arm64");
        assertFalse(mixed.isValid());
        assertTrue(mixed.validate().toString().contains("length mismatch"));
        // Public dirs lagging the source dirs is equally invalid.
        PathMappingNamespace laggingPublic = ns(4,
                PathMappingNamespace.SourceKind.FACTS,
                new String[]{"config.arm64_v8a", "config.zh"},
                new String[]{"/a/split_config.arm64_v8a.apk",
                        "/a/split_config.zh.apk"},
                new String[]{"/a/split_config.arm64_v8a.apk"},
                "/a/lib/arm64");
        assertFalse(laggingPublic.isValid());
    }

    @Test
    public void duplicateAndEmptyEntriesAreInvalid() {
        assertFalse(ns(1, PathMappingNamespace.SourceKind.FACTS,
                new String[]{"config.zh", "config.zh"},
                new String[]{"/a/split_config.zh.apk", "/a/split_config.zh.apk"},
                new String[]{"/a/split_config.zh.apk", "/a/split_config.zh.apk"},
                "/a/lib").isValid());
        assertFalse(ns(1, PathMappingNamespace.SourceKind.FACTS,
                new String[]{""},
                new String[]{"/a/split_x.apk"},
                new String[]{"/a/split_x.apk"}, "/a/lib").isValid());
        assertFalse(ns(1, PathMappingNamespace.SourceKind.FACTS,
                new String[]{"x"}, new String[]{"relative.apk"},
                new String[]{"relative.apk"}, "/a/lib").isValid());
        // Facts namespace without a generation is not trustworthy.
        assertFalse(valid(0, PathMappingNamespace.SourceKind.FACTS).isValid());
        // Base source/public disagreement.
        assertFalse(new PathMappingNamespace(1,
                PathMappingNamespace.SourceKind.FACTS,
                "/a/base.apk", "/b/base.apk", null, null, null, null)
                .isValid());
    }

    @Test
    public void adoptIsAllOrNothing() {
        PathMappingNamespace current = valid(0,
                PathMappingNamespace.SourceKind.GUEST_INSTALL);
        // Complete host candidate replaces the whole namespace.
        PathMappingNamespace host = valid(0,
                PathMappingNamespace.SourceKind.HOST_REFERENCE);
        assertSame(host, PathMappingNamespace.adopt(current, host));
        // Partial candidate (splits dropped) keeps current whole.
        PathMappingNamespace noSplits = ns(0,
                PathMappingNamespace.SourceKind.HOST_REFERENCE,
                null, null, null, "/data/app/com.example.guest/lib/arm64");
        assertSame(current, PathMappingNamespace.adopt(current, noSplits));
        // Partial candidate (native dir dropped) keeps current whole,
        // including its split arrays: no field-wise mixing.
        String[] sources = {"/h/split_config.arm64_v8a.apk"};
        PathMappingNamespace noNative = ns(0,
                PathMappingNamespace.SourceKind.HOST_REFERENCE,
                new String[]{"config.arm64_v8a"}, sources, sources.clone(),
                null);
        assertSame(current, PathMappingNamespace.adopt(current, noNative));
        // Invalid candidate keeps current.
        PathMappingNamespace invalid = ns(0,
                PathMappingNamespace.SourceKind.HOST_REFERENCE,
                new String[]{"a", "b"}, sources, sources.clone(), "/h/lib");
        assertSame(current, PathMappingNamespace.adopt(current, invalid));
        assertSame(current, PathMappingNamespace.adopt(current, null));
        assertSame(host, PathMappingNamespace.adopt(null, host));
    }

    @Test
    public void adoptRejectsStaleGeneration() {
        PathMappingNamespace current = valid(6,
                PathMappingNamespace.SourceKind.FACTS);
        PathMappingNamespace stale = valid(5,
                PathMappingNamespace.SourceKind.FACTS);
        assertSame(current, PathMappingNamespace.adopt(current, stale));
        PathMappingNamespace newer = valid(7,
                PathMappingNamespace.SourceKind.FACTS);
        assertSame(newer, PathMappingNamespace.adopt(current, newer));
    }

    @Test
    public void repairedDerivesNamesAndPublicFromSourceDirs() {
        String[] sources = {
                "/data/app/com.example.guest/split_config.arm64_v8a.apk",
                "/data/app/com.example.guest/split_config.zh.apk"};
        PathMappingNamespace broken = ns(2,
                PathMappingNamespace.SourceKind.LEGACY,
                null, sources, null, "/data/app/com.example.guest/lib/arm64");
        PathMappingNamespace repaired = broken.repaired();
        assertTrue(repaired.isValid());
        assertArrayEquals(new String[]{"config.arm64_v8a", "config.zh"},
                repaired.splitNames);
        assertArrayEquals(sources, repaired.splitPublicSourceDirs);
        assertEquals(2L, repaired.generation);
        // Already-valid namespaces pass through unchanged.
        PathMappingNamespace ok = valid(3, PathMappingNamespace.SourceKind.FACTS);
        assertSame(ok, ok.repaired());
    }
}
