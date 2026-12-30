package top.niunaijun.blackbox.core.system.pm;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;

/**
 * AK-1 S1 immutable package facts.
 *
 * <p>Everything the old generative PackageManager path re-derived on every
 * query (host PM reverse lookup, per-Provider ApplicationInfo generation,
 * split/ABI zip scans, shared-library resolution) is resolved once at
 * install time into this value and persisted as {@code package.facts}
 * next to {@code package.conf}. The launch/query hot path only projects
 * fields out of the facts; it performs no host PM query, no zip scan and
 * no per-component regeneration.
 *
 * <p>Integrity: the file carries a magic, a format version, a generation
 * (incremented on every reinstall) and a SHA-256 over the payload.
 * Validation additionally pins the identity (package, versionCode, base
 * path, split set) and the on-disk identity of base/split APKs
 * (length+mtime), so a host-side update that swaps code under a stale
 * guest registration invalidates the facts instead of serving stale
 * splits/ABI. Any mismatch rebuilds the facts; it never serves them.
 *
 * <p>Pure Java (no Android types) so the codec and validation are unit
 * tested on the host JVM.
 */
public final class PackageFacts {
    static final int MAGIC = 0x414B3146; // "AK1F"
    static final int FORMAT_VERSION = 1;

    public final long generation;
    public final long builtAtWallMs;

    public final String packageName;
    public final int versionCode;
    public final String versionName;
    public final String sharedUserId;
    public final int sharedUserLabel;

    public final String baseCodePath;
    public final long baseLength;
    public final long baseMtime;
    /** Parallel arrays; null when the package has no splits. */
    public final String[] splitNames;
    public final String[] splitSourceDirs;
    public final String[] splitPublicSourceDirs;
    public final long[] splitLengths;
    public final long[] splitMtimes;

    public final String nativeLibraryDir;
    public final String[] sharedLibraryFiles;
    public final String primaryCpuAbi;
    public final String secondaryCpuAbi;
    public final String scanSourceDir;
    public final String scanPublicSourceDir;

    public final String[] usesLibraries;
    public final String[] usesOptionalLibraries;
    public final String[] requestedPermissions;

    /** Component names by kind (install-time manifest facts). */
    public final String[] activities;
    public final String[] receivers;
    public final String[] services;
    public final String[] providers;
    /** Parallel to {@link #providers}; empty string when absent. */
    public final String[] providerAuthorities;
    public final String[] providerProcessNames;
    public final String[] instrumentation;
    public final String[] permissions;

    /** True when the package also exists on the host (reference install). */
    public final boolean hostPresent;
    /** Effective signing certificates (host's when hostPresent, else guest's). */
    public final byte[][] signatureBytes;

    private PackageFacts(Builder b) {
        generation = b.generation;
        builtAtWallMs = b.builtAtWallMs;
        packageName = b.packageName;
        versionCode = b.versionCode;
        versionName = b.versionName;
        sharedUserId = b.sharedUserId;
        sharedUserLabel = b.sharedUserLabel;
        baseCodePath = b.baseCodePath;
        baseLength = b.baseLength;
        baseMtime = b.baseMtime;
        splitNames = copy(b.splitNames);
        splitSourceDirs = copy(b.splitSourceDirs);
        splitPublicSourceDirs = copy(b.splitPublicSourceDirs);
        splitLengths = b.splitLengths == null ? null : b.splitLengths.clone();
        splitMtimes = b.splitMtimes == null ? null : b.splitMtimes.clone();
        nativeLibraryDir = b.nativeLibraryDir;
        sharedLibraryFiles = copy(b.sharedLibraryFiles);
        primaryCpuAbi = b.primaryCpuAbi;
        secondaryCpuAbi = b.secondaryCpuAbi;
        scanSourceDir = b.scanSourceDir;
        scanPublicSourceDir = b.scanPublicSourceDir;
        usesLibraries = copy(b.usesLibraries);
        usesOptionalLibraries = copy(b.usesOptionalLibraries);
        requestedPermissions = copy(b.requestedPermissions);
        activities = copy(b.activities);
        receivers = copy(b.receivers);
        services = copy(b.services);
        providers = copy(b.providers);
        providerAuthorities = copy(b.providerAuthorities);
        providerProcessNames = copy(b.providerProcessNames);
        instrumentation = copy(b.instrumentation);
        permissions = copy(b.permissions);
        hostPresent = b.hostPresent;
        if (b.signatureBytes == null) {
            signatureBytes = new byte[0][];
        } else {
            signatureBytes = new byte[b.signatureBytes.length][];
            for (int i = 0; i < b.signatureBytes.length; i++) {
                signatureBytes[i] = b.signatureBytes[i] == null
                        ? new byte[0] : b.signatureBytes[i].clone();
            }
        }
    }

    private static String[] copy(String[] in) {
        return in == null ? null : in.clone();
    }

    public static final class Builder {
        public long generation;
        public long builtAtWallMs;
        public String packageName;
        public int versionCode;
        public String versionName;
        public String sharedUserId;
        public int sharedUserLabel;
        public String baseCodePath;
        public long baseLength = -1;
        public long baseMtime = -1;
        public String[] splitNames;
        public String[] splitSourceDirs;
        public String[] splitPublicSourceDirs;
        public long[] splitLengths;
        public long[] splitMtimes;
        public String nativeLibraryDir;
        public String[] sharedLibraryFiles;
        public String primaryCpuAbi;
        public String secondaryCpuAbi;
        public String scanSourceDir;
        public String scanPublicSourceDir;
        public String[] usesLibraries;
        public String[] usesOptionalLibraries;
        public String[] requestedPermissions;
        public String[] activities;
        public String[] receivers;
        public String[] services;
        public String[] providers;
        public String[] providerAuthorities;
        public String[] providerProcessNames;
        public String[] instrumentation;
        public String[] permissions;
        public boolean hostPresent;
        public byte[][] signatureBytes;

        public PackageFacts build() {
            if (packageName == null || packageName.isEmpty()) {
                throw new IllegalArgumentException("packageName required");
            }
            if (generation < 1) {
                throw new IllegalArgumentException("generation must be >= 1");
            }
            return new PackageFacts(this);
        }
    }

    /** SHA-256 hex per effective signature, for diagnostics/diffing. */
    public String[] signatureDigests() {
        String[] out = new String[signatureBytes.length];
        for (int i = 0; i < signatureBytes.length; i++) {
            out[i] = sha256Hex(signatureBytes[i]);
        }
        return out;
    }

    static String sha256Hex(byte[] data) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(data);
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte v : digest) sb.append(String.format("%02x", v & 0xff));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * Identity check against the currently registered package. Split dirs
     * are compared as sets via sorted copies; null and empty are equal
     * only when both sides have no splits recorded in the facts.
     */
    public boolean matchesIdentity(String pkg, int vc, String basePath,
                                   String[] currentSplitSourceDirs) {
        if (!packageName.equals(pkg)) return false;
        if (versionCode != vc) return false;
        if (baseCodePath == null ? basePath != null : !baseCodePath.equals(basePath)) {
            return false;
        }
        return sameStringSet(splitSourceDirs, currentSplitSourceDirs);
    }

    static boolean sameStringSet(String[] a, String[] b) {
        int na = a == null ? 0 : a.length;
        int nb = b == null ? 0 : b.length;
        if (na != nb) return false;
        if (na == 0) return true;
        String[] sa = a.clone();
        String[] sb = b.clone();
        Arrays.sort(sa);
        Arrays.sort(sb);
        return Arrays.equals(sa, sb);
    }

    /** Supplies {length, mtime} for a path, or null when missing. */
    public interface FileStat {
        long[] stat(String path);
    }

    /**
     * On-disk identity check: base and every split must still exist with
     * the recorded length+mtime. A recorded length of -1 (file was
     * unreadable at build time) skips that entry rather than pinning a
     * guess.
     */
    public boolean filesUnchanged(FileStat stat) {
        if (baseLength >= 0 && baseCodePath != null) {
            long[] s = stat.stat(baseCodePath);
            if (s == null || s[0] != baseLength || s[1] != baseMtime) return false;
        }
        if (splitSourceDirs != null && splitLengths != null) {
            for (int i = 0; i < splitSourceDirs.length; i++) {
                if (i >= splitLengths.length || splitLengths[i] < 0) continue;
                long[] s = stat.stat(splitSourceDirs[i]);
                if (s == null || s[0] != splitLengths[i]
                        || (splitMtimes != null && i < splitMtimes.length
                        && s[1] != splitMtimes[i])) {
                    return false;
                }
            }
        }
        return true;
    }

    // ---- codec ----

    public byte[] encode() throws IOException {
        ByteArrayOutputStream payloadBuf = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(payloadBuf);
        out.writeLong(generation);
        out.writeLong(builtAtWallMs);
        writeString(out, packageName);
        out.writeInt(versionCode);
        writeString(out, versionName);
        writeString(out, sharedUserId);
        out.writeInt(sharedUserLabel);
        writeString(out, baseCodePath);
        out.writeLong(baseLength);
        out.writeLong(baseMtime);
        writeStrings(out, splitNames);
        writeStrings(out, splitSourceDirs);
        writeStrings(out, splitPublicSourceDirs);
        writeLongs(out, splitLengths);
        writeLongs(out, splitMtimes);
        writeString(out, nativeLibraryDir);
        writeStrings(out, sharedLibraryFiles);
        writeString(out, primaryCpuAbi);
        writeString(out, secondaryCpuAbi);
        writeString(out, scanSourceDir);
        writeString(out, scanPublicSourceDir);
        writeStrings(out, usesLibraries);
        writeStrings(out, usesOptionalLibraries);
        writeStrings(out, requestedPermissions);
        writeStrings(out, activities);
        writeStrings(out, receivers);
        writeStrings(out, services);
        writeStrings(out, providers);
        writeStrings(out, providerAuthorities);
        writeStrings(out, providerProcessNames);
        writeStrings(out, instrumentation);
        writeStrings(out, permissions);
        out.writeBoolean(hostPresent);
        out.writeInt(signatureBytes.length);
        for (byte[] sig : signatureBytes) {
            out.writeInt(sig.length);
            out.write(sig);
        }
        out.flush();
        byte[] payload = payloadBuf.toByteArray();

        ByteArrayOutputStream fileBuf = new ByteArrayOutputStream(payload.length + 48);
        DataOutputStream file = new DataOutputStream(fileBuf);
        file.writeInt(MAGIC);
        file.writeInt(FORMAT_VERSION);
        file.writeInt(payload.length);
        file.write(payload);
        file.write(sha256(payload));
        file.flush();
        return fileBuf.toByteArray();
    }

    /** Returns null on any corruption/version/checksum problem. */
    public static PackageFacts decode(byte[] data) {
        try {
            if (data == null || data.length < 12 + 32) return null;
            DataInputStream head = new DataInputStream(new ByteArrayInputStream(data));
            if (head.readInt() != MAGIC) return null;
            if (head.readInt() != FORMAT_VERSION) return null;
            int payloadLength = head.readInt();
            if (payloadLength < 0 || data.length != 12 + payloadLength + 32) return null;
            byte[] payload = Arrays.copyOfRange(data, 12, 12 + payloadLength);
            byte[] expected = Arrays.copyOfRange(data, 12 + payloadLength, data.length);
            if (!MessageDigest.isEqual(sha256(payload), expected)) return null;

            DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload));
            Builder b = new Builder();
            b.generation = in.readLong();
            b.builtAtWallMs = in.readLong();
            b.packageName = readString(in);
            b.versionCode = in.readInt();
            b.versionName = readString(in);
            b.sharedUserId = readString(in);
            b.sharedUserLabel = in.readInt();
            b.baseCodePath = readString(in);
            b.baseLength = in.readLong();
            b.baseMtime = in.readLong();
            b.splitNames = readStrings(in);
            b.splitSourceDirs = readStrings(in);
            b.splitPublicSourceDirs = readStrings(in);
            b.splitLengths = readLongs(in);
            b.splitMtimes = readLongs(in);
            b.nativeLibraryDir = readString(in);
            b.sharedLibraryFiles = readStrings(in);
            b.primaryCpuAbi = readString(in);
            b.secondaryCpuAbi = readString(in);
            b.scanSourceDir = readString(in);
            b.scanPublicSourceDir = readString(in);
            b.usesLibraries = readStrings(in);
            b.usesOptionalLibraries = readStrings(in);
            b.requestedPermissions = readStrings(in);
            b.activities = readStrings(in);
            b.receivers = readStrings(in);
            b.services = readStrings(in);
            b.providers = readStrings(in);
            b.providerAuthorities = readStrings(in);
            b.providerProcessNames = readStrings(in);
            b.instrumentation = readStrings(in);
            b.permissions = readStrings(in);
            b.hostPresent = in.readBoolean();
            int sigCount = in.readInt();
            if (sigCount < 0 || sigCount > 64) return null;
            b.signatureBytes = new byte[sigCount][];
            for (int i = 0; i < sigCount; i++) {
                int len = in.readInt();
                if (len < 0 || len > 1024 * 1024) return null;
                b.signatureBytes[i] = new byte[len];
                in.readFully(b.signatureBytes[i]);
            }
            if (in.available() != 0) return null;
            return b.build();
        } catch (Throwable t) {
            return null;
        }
    }

    /** Generation from a facts file header payload, or 0 when unreadable. */
    public static long peekGeneration(byte[] data) {
        PackageFacts facts = decode(data);
        return facts == null ? 0L : facts.generation;
    }

    private static byte[] sha256(byte[] data) throws IOException {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (Exception e) {
            throw new IOException(e);
        }
    }

    private static void writeString(DataOutputStream out, String value) throws IOException {
        if (value == null) {
            out.writeInt(-1);
            return;
        }
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        out.writeInt(bytes.length);
        out.write(bytes);
    }

    private static String readString(DataInputStream in) throws IOException {
        int len = in.readInt();
        if (len < 0) return null;
        if (len > 1024 * 1024) throw new IOException("string too long");
        byte[] bytes = new byte[len];
        in.readFully(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static void writeStrings(DataOutputStream out, String[] values) throws IOException {
        if (values == null) {
            out.writeInt(-1);
            return;
        }
        out.writeInt(values.length);
        for (String v : values) writeString(out, v);
    }

    private static String[] readStrings(DataInputStream in) throws IOException {
        int n = in.readInt();
        if (n < 0) return null;
        if (n > 100000) throw new IOException("array too long");
        String[] out = new String[n];
        for (int i = 0; i < n; i++) out[i] = readString(in);
        return out;
    }

    private static void writeLongs(DataOutputStream out, long[] values) throws IOException {
        if (values == null) {
            out.writeInt(-1);
            return;
        }
        out.writeInt(values.length);
        for (long v : values) out.writeLong(v);
    }

    private static long[] readLongs(DataInputStream in) throws IOException {
        int n = in.readInt();
        if (n < 0) return null;
        if (n > 100000) throw new IOException("array too long");
        long[] out = new long[n];
        for (int i = 0; i < n; i++) out[i] = in.readLong();
        return out;
    }
}
