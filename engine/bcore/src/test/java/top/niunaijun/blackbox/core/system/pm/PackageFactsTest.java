package top.niunaijun.blackbox.core.system.pm;

import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** AK-1 S1: immutable package facts codec + validation. */
public class PackageFactsTest {

    private static PackageFacts sample(long generation) {
        PackageFacts.Builder b = new PackageFacts.Builder();
        b.generation = generation;
        b.builtAtWallMs = 1700000000000L;
        b.packageName = "com.example.guest";
        b.versionCode = 42;
        b.versionName = "4.2";
        b.sharedUserId = null;
        b.baseCodePath = "/data/app/com.example.guest/base.apk";
        b.baseLength = 123456L;
        b.baseMtime = 1700000001000L;
        b.splitNames = new String[]{"config.arm64_v8a", "config.zh"};
        b.splitSourceDirs = new String[]{
                "/data/app/com.example.guest/split_config.arm64_v8a.apk",
                "/data/app/com.example.guest/split_config.zh.apk"};
        b.splitPublicSourceDirs = b.splitSourceDirs.clone();
        b.splitLengths = new long[]{1000L, 2000L};
        b.splitMtimes = new long[]{1700000001000L, 1700000001000L};
        b.nativeLibraryDir = "/data/app/com.example.guest/lib/arm64";
        b.sharedLibraryFiles = new String[]{"/system/framework/org.apache.http.legacy.jar"};
        b.primaryCpuAbi = "arm64-v8a";
        b.secondaryCpuAbi = null;
        b.scanSourceDir = "/data/app/com.example.guest";
        b.scanPublicSourceDir = "/data/app/com.example.guest";
        b.usesLibraries = new String[]{"org.apache.http.legacy"};
        b.requestedPermissions = new String[]{"android.permission.INTERNET"};
        b.activities = new String[]{"com.example.guest.MainActivity"};
        b.providers = new String[]{"com.example.guest.P1", "com.example.guest.P2"};
        b.providerAuthorities = new String[]{"com.example.guest.p1", ""};
        b.providerProcessNames = new String[]{"com.example.guest", "com.example.guest:push"};
        b.permissions = new String[]{"com.example.guest.permission.X"};
        b.hostPresent = true;
        b.signatureBytes = new byte[][]{{1, 2, 3, 4}, {5, 6, 7}};
        return b.build();
    }

    @Test
    public void roundTripPreservesAllFacts() throws Exception {
        PackageFacts facts = sample(3);
        PackageFacts decoded = PackageFacts.decode(facts.encode());
        assertEquals(3L, decoded.generation);
        assertEquals("com.example.guest", decoded.packageName);
        assertEquals(42, decoded.versionCode);
        assertEquals("4.2", decoded.versionName);
        assertNull(decoded.sharedUserId);
        assertArrayEquals(facts.splitSourceDirs, decoded.splitSourceDirs);
        assertArrayEquals(facts.splitLengths, decoded.splitLengths);
        assertArrayEquals(facts.providers, decoded.providers);
        assertArrayEquals(facts.providerAuthorities, decoded.providerAuthorities);
        assertArrayEquals(facts.requestedPermissions, decoded.requestedPermissions);
        assertEquals("arm64-v8a", decoded.primaryCpuAbi);
        assertNull(decoded.secondaryCpuAbi);
        assertTrue(decoded.hostPresent);
        assertEquals(2, decoded.signatureBytes.length);
        assertArrayEquals(new byte[]{1, 2, 3, 4}, decoded.signatureBytes[0]);
        assertEquals(facts.signatureDigests()[0], decoded.signatureDigests()[0]);
        assertEquals(64, decoded.signatureDigests()[0].length());
    }

    @Test
    public void corruptOrTruncatedFactsAreRejected() throws Exception {
        byte[] encoded = sample(1).encode();
        byte[] flipped = encoded.clone();
        flipped[20] ^= 0x01;
        assertNull(PackageFacts.decode(flipped));
        assertNull(PackageFacts.decode(new byte[]{1, 2, 3}));
        assertNull(PackageFacts.decode(null));
        byte[] truncated = new byte[encoded.length - 10];
        System.arraycopy(encoded, 0, truncated, 0, truncated.length);
        assertNull(PackageFacts.decode(truncated));
    }

    @Test
    public void identityValidationPinsPackageVersionBaseAndSplits() {
        PackageFacts facts = sample(2);
        String[] splits = facts.splitSourceDirs.clone();
        assertTrue(facts.matchesIdentity("com.example.guest", 42,
                facts.baseCodePath, splits));
        // Split order does not matter; the set does.
        assertTrue(facts.matchesIdentity("com.example.guest", 42,
                facts.baseCodePath, new String[]{splits[1], splits[0]}));
        assertFalse(facts.matchesIdentity("com.example.other", 42,
                facts.baseCodePath, splits));
        assertFalse(facts.matchesIdentity("com.example.guest", 43,
                facts.baseCodePath, splits));
        assertFalse(facts.matchesIdentity("com.example.guest", 42,
                "/data/app/elsewhere/base.apk", splits));
        assertFalse(facts.matchesIdentity("com.example.guest", 42,
                facts.baseCodePath, new String[]{splits[0]}));
        assertFalse(facts.matchesIdentity("com.example.guest", 42,
                facts.baseCodePath, null));
    }

    @Test
    public void fileIdentityDetectsHostSideCodeSwap() {
        PackageFacts facts = sample(2);
        PackageFacts.FileStat unchanged = path -> {
            if (path.equals(facts.baseCodePath)) {
                return new long[]{facts.baseLength, facts.baseMtime};
            }
            for (int i = 0; i < facts.splitSourceDirs.length; i++) {
                if (path.equals(facts.splitSourceDirs[i])) {
                    return new long[]{facts.splitLengths[i], facts.splitMtimes[i]};
                }
            }
            return null;
        };
        assertTrue(facts.filesUnchanged(unchanged));
        // Same path, new bytes (host updated the app under the guest).
        assertFalse(facts.filesUnchanged(path ->
                path.equals(facts.baseCodePath)
                        ? new long[]{facts.baseLength + 1, facts.baseMtime}
                        : unchanged.stat(path)));
        // Split deleted.
        assertFalse(facts.filesUnchanged(path ->
                path.equals(facts.splitSourceDirs[0]) ? null : unchanged.stat(path)));
    }

    @Test
    public void generationPeekAndMonotonicRebuild() throws Exception {
        assertEquals(7L, PackageFacts.peekGeneration(sample(7).encode()));
        assertEquals(0L, PackageFacts.peekGeneration(new byte[]{9, 9, 9}));
        assertEquals(0L, PackageFacts.peekGeneration(null));
    }

    @Test
    public void builderRejectsMissingIdentity() {
        PackageFacts.Builder b = new PackageFacts.Builder();
        b.generation = 1;
        try {
            b.build();
            throw new AssertionError("expected IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
        }
        b.packageName = "com.example.guest";
        b.generation = 0;
        try {
            b.build();
            throw new AssertionError("expected IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
        }
    }
}
