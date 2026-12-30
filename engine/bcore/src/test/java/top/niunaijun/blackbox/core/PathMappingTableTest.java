package top.niunaijun.blackbox.core;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** P0 slice 1: mapping table semantics (longest prefix, boundary, alias). */
public class PathMappingTableTest {

    private static final String PKG = "com.example.guest";
    private static final String VROOT = "/data/user/0/host.pkg/blackbox";

    private static PathMappingTable guestTable(long generation) {
        return PathMappingTable.forGuest(PKG, 0, 0,
                VROOT + "/data/user/0/" + PKG,
                VROOT + "/data/user_de/0/" + PKG,
                VROOT + "/data/app/" + PKG + "/lib/arm64",
                VROOT + "/storage/emulated/0",
                VROOT + "/storage/emulated/0/Android/data/" + PKG,
                VROOT + "/storage/emulated/0/Android/obb/" + PKG,
                VROOT + "/profiles",
                generation);
    }

    @Test
    public void dataAliasesResolveToOneTarget() {
        PathMappingTable table = guestTable(7);
        String expected = VROOT + "/data/user/0/" + PKG + "/files/a.db";
        assertEquals(expected, table.redirect("/data/data/" + PKG + "/files/a.db"));
        assertEquals(expected, table.redirect("/data/user/0/" + PKG + "/files/a.db"));
        assertEquals(VROOT + "/data/user/0/" + PKG,
                table.redirect("/data/data/" + PKG));
        for (PathMappingRule rule : table.rules()) {
            assertEquals(7L, rule.generation);
        }
        assertEquals(7L, table.generation());
    }

    @Test
    public void userDeIsIndependentFromData() {
        PathMappingTable table = guestTable(1);
        assertEquals(VROOT + "/data/user_de/0/" + PKG + "/no_backup/x",
                table.redirect("/data/user_de/0/" + PKG + "/no_backup/x"));
        // user_de must not fall into the credential data dir or vice versa.
        assertEquals(PathMappingRule.SourceKind.USER_DE,
                table.match("/data/user_de/0/" + PKG).sourceKind);
    }

    @Test
    public void libRuleBeatsDataRuleByLongestPrefix() {
        PathMappingTable table = guestTable(1);
        assertEquals(VROOT + "/data/app/" + PKG + "/lib/arm64/libx.so",
                table.redirect("/data/data/" + PKG + "/lib/libx.so"));
        assertEquals(VROOT + "/data/app/" + PKG + "/lib/arm64/libx.so",
                table.redirect("/data/user/0/" + PKG + "/lib/libx.so"));
    }

    @Test
    public void externalDataAndObbBeatExternalRoot() {
        PathMappingTable table = guestTable(3);
        assertEquals(VROOT + "/storage/emulated/0/Android/data/" + PKG + "/files/f",
                table.redirect("/sdcard/Android/data/" + PKG + "/files/f"));
        assertEquals(VROOT + "/storage/emulated/0/Android/data/" + PKG + "/files/f",
                table.redirect("/storage/emulated/0/Android/data/" + PKG + "/files/f"));
        assertEquals(VROOT + "/storage/emulated/0/Android/obb/" + PKG + "/main.obb",
                table.redirect("/sdcard/Android/obb/" + PKG + "/main.obb"));
        assertEquals(PathMappingRule.SourceKind.EXTERNAL_DATA,
                table.match("/sdcard/Android/data/" + PKG).sourceKind);
        assertEquals(PathMappingRule.SourceKind.EXTERNAL_OBB,
                table.match("/sdcard/Android/obb/" + PKG).sourceKind);
        // Generic external content still goes through the root rule.
        assertEquals(VROOT + "/storage/emulated/0/Download/f",
                table.redirect("/sdcard/Download/f"));
    }

    @Test
    public void pkgPrefixNeverRewritesPkg2() {
        PathMappingTable table = guestTable(1);
        // Boundary check: <pkg>2 is a different package everywhere.
        assertEquals("/data/data/" + PKG + "2/files",
                table.redirect("/data/data/" + PKG + "2/files"));
        assertEquals("/data/user_de/0/" + PKG + "2/files",
                table.redirect("/data/user_de/0/" + PKG + "2/files"));
        // External: falls back to the generic root rule, never into the
        // guest's own Android/data dir.
        assertEquals(VROOT + "/storage/emulated/0/Android/data/" + PKG + "2/files",
                table.redirect("/sdcard/Android/data/" + PKG + "2/files"));
        assertEquals(VROOT + "/storage/emulated/0/Android/obb/" + PKG + "2/f",
                table.redirect("/sdcard/Android/obb/" + PKG + "2/f"));
        assertNull(table.match("/data/data/" + PKG + "2"));
    }

    @Test
    public void hostAndGuestUserSpellingsAreOneAliasGroup() {
        PathMappingTable table = PathMappingTable.forGuest(PKG, 0, 10,
                VROOT + "/data/user/10/" + PKG,
                VROOT + "/data/user_de/10/" + PKG,
                null,
                VROOT + "/storage/emulated/10",
                VROOT + "/storage/emulated/10/Android/data/" + PKG,
                null, null, 5);
        String data = VROOT + "/data/user/10/" + PKG + "/files";
        assertEquals(data, table.redirect("/data/user/0/" + PKG + "/files"));
        assertEquals(data, table.redirect("/data/user/10/" + PKG + "/files"));
        assertEquals(data, table.redirect("/data/data/" + PKG + "/files"));
        String de = VROOT + "/data/user_de/10/" + PKG + "/files";
        assertEquals(de, table.redirect("/data/user_de/0/" + PKG + "/files"));
        assertEquals(de, table.redirect("/data/user_de/10/" + PKG + "/files"));
        String ext = VROOT + "/storage/emulated/10/Android/data/" + PKG + "/f";
        assertEquals(ext, table.redirect("/storage/emulated/0/Android/data/" + PKG + "/f"));
        assertEquals(ext, table.redirect("/storage/emulated/10/Android/data/" + PKG + "/f"));
    }

    @Test
    public void profilesCurRefBeatProfilesRoot() {
        PathMappingTable table = guestTable(1);
        assertEquals(VROOT + "/profiles/cur/0/" + PKG + "/primary.prof",
                table.redirect("/data/misc/profiles/cur/0/" + PKG + "/primary.prof"));
        assertEquals(VROOT + "/profiles/ref/0/" + PKG + "/primary.prof",
                table.redirect("/data/misc/profiles/ref/0/" + PKG + "/primary.prof"));
        assertEquals(VROOT + "/profiles/other",
                table.redirect("/data/misc/profiles/other"));
    }

    @Test
    public void blackIdentityShadowsBroaderRule() {
        PathMappingTable table = guestTable(1).withRule(new PathMappingRule(
                "/sdcard/Pictures", "/sdcard/Pictures", 1,
                PathMappingRule.SourceKind.BLACK));
        assertEquals("/sdcard/Pictures/a.jpg",
                table.redirect("/sdcard/Pictures/a.jpg"));
        // Boundary: Pictures2 is not blacklisted.
        assertEquals(VROOT + "/storage/emulated/0/Pictures2/a.jpg",
                table.redirect("/sdcard/Pictures2/a.jpg"));
    }

    @Test
    public void redirectIsIdempotentAndReplacesPrefixOnce() {
        PathMappingTable table = guestTable(1);
        String once = table.redirect("/data/data/" + PKG + "/files");
        assertEquals(once, table.redirect(once));
        // Only the head prefix is substituted, not later occurrences.
        assertEquals(VROOT + "/data/user/0/" + PKG + "/data/data/" + PKG,
                table.redirect("/data/data/" + PKG + "/data/data/" + PKG));
        assertEquals("/system/lib/libc.so", table.redirect("/system/lib/libc.so"));
        assertNull(table.redirect(null));
        assertEquals("", table.redirect(""));
    }

    @Test
    public void staleGenerationNeverOverwritesCurrent() {
        PathMappingTable table = guestTable(9);
        PathMappingTable merged = table.withRule(new PathMappingRule(
                "/data/data/" + PKG, "/somewhere/else", 8,
                PathMappingRule.SourceKind.DATA, "data"));
        assertEquals(VROOT + "/data/user/0/" + PKG,
                merged.redirect("/data/data/" + PKG));
        // A single newer alias rule must not split the alias group:
        // generation upgrades replace the whole table, not one spelling.
        try {
            table.withRule(new PathMappingRule(
                    "/data/data/" + PKG, "/new/home", 10,
                    PathMappingRule.SourceKind.DATA, "data"));
            fail("single-alias generation upgrade must be rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("alias"));
        }
        // Whole-table upgrade at the newer generation works.
        PathMappingTable newer = guestTable(10);
        assertEquals(10L, newer.generation());
        assertEquals(VROOT + "/data/user/0/" + PKG,
                newer.redirect("/data/data/" + PKG));
    }

    @Test
    public void aliasInconsistencyIsRejected() {
        try {
            PathMappingTable.of(Arrays.asList(
                    new PathMappingRule("/data/data/" + PKG, "/a", 1,
                            PathMappingRule.SourceKind.DATA, "data"),
                    new PathMappingRule("/data/user/0/" + PKG, "/b", 1,
                            PathMappingRule.SourceKind.DATA, "data")));
            fail("alias group with two targets must be rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("alias"));
        }
        try {
            PathMappingTable.of(Arrays.asList(
                    new PathMappingRule("/data/data/" + PKG, "/a", 1,
                            PathMappingRule.SourceKind.DATA, "data"),
                    new PathMappingRule("/data/user/0/" + PKG, "/a", 2,
                            PathMappingRule.SourceKind.DATA, "data")));
            fail("alias group across generations must be rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("alias"));
        }
    }

    @Test
    public void equalGenerationConflictIsRejected() {
        try {
            PathMappingTable.of(Arrays.asList(
                    new PathMappingRule("/x", "/a", 1,
                            PathMappingRule.SourceKind.GENERIC),
                    new PathMappingRule("/x", "/b", 1,
                            PathMappingRule.SourceKind.GENERIC)));
            fail("conflicting equal-generation targets must be rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("conflicting"));
        }
    }

    @Test
    public void ruleNormalisationAndValidation() {
        PathMappingRule rule = new PathMappingRule("/sdcard//Android/data/",
                "/target/", 1, PathMappingRule.SourceKind.EXTERNAL_DATA);
        assertEquals("/sdcard/Android/data", rule.sourcePrefix);
        assertEquals("/target", rule.targetPrefix);
        assertTrue(rule.matches("/sdcard/Android/data"));
        assertTrue(rule.matches("/sdcard/Android/data/x"));
        assertTrue(!rule.matches("/sdcard/Android/data2/x"));
        try {
            new PathMappingRule("relative/path", "/t", 1,
                    PathMappingRule.SourceKind.GENERIC);
            fail("relative prefix must be rejected");
        } catch (IllegalArgumentException expected) {
            // expected
        }
        try {
            PathMappingTable.forGuest("bad/pkg", 0, 0, "/d", null, null,
                    null, null, null, null, 1);
            fail("package name with slash must be rejected");
        } catch (IllegalArgumentException expected) {
            // expected
        }
        assertEquals(0L, PathMappingTable.empty().generation());
        assertEquals("/unchanged",
                PathMappingTable.of(Collections.emptyList()).redirect("/unchanged"));
    }
}
