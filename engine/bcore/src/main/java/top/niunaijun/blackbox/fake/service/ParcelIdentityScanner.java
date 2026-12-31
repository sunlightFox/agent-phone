package top.niunaijun.blackbox.fake.service;

import java.util.ArrayList;
import java.util.List;

/**
 * Scanner for package-name strings inside a Parcel. External service
 * brokers validate the client package carried inside request
 * parcelables (constructed by the guest client library from
 * Context.getPackageName() at call time), not just the bind intent,
 * so identity absorption has to happen at transaction level: find
 * every exact Parcel.writeString / writeString8 encoding of the
 * guest package so the caller can rebuild the parcel with the host
 * package substituted. Only exact, length-prefixed, null-terminated,
 * 4-byte-aligned encodings match; unrelated payload bytes that merely
 * contain the package as a substring are left alone.
 *
 * Scanning reads int32s at aligned offsets instead of marshalling:
 * Parcel.marshall() refuses parcels that contain binder objects,
 * which is exactly the broker-request shape (callback binder inside).
 */
public final class ParcelIdentityScanner {
    private ParcelIdentityScanner() {
    }

    /** Reads the little-endian int32 at a 4-byte-aligned offset. */
    public interface IntReader {
        int readIntAt(int offset);
    }

    public static final class Occurrence {
        /** Offset of the int32 length prefix. */
        public final int start;
        /** Offset just past the padded string field. */
        public final int end;
        /** True for writeString8, false for writeString (UTF-16). */
        public final boolean utf8;

        Occurrence(int start, int end, boolean utf8) {
            this.start = start;
            this.end = end;
            this.utf8 = utf8;
        }
    }

    public static List<Occurrence> find(byte[] data, String needle) {
        if (data == null) return new ArrayList<>();
        return find(offset -> readInt32Le(data, offset), data.length, needle);
    }

    public static List<Occurrence> find(IntReader reader, int dataSize,
                                        String needle) {
        List<Occurrence> out = new ArrayList<>();
        if (reader == null || needle == null || needle.isEmpty()) return out;
        int n = needle.length();
        boolean ascii = true;
        for (int i = 0; i < n; i++) {
            if (needle.charAt(i) > 0x7f) {
                ascii = false;
                break;
            }
        }
        int offset = 0;
        while (offset + 4 <= dataSize) {
            if (reader.readIntAt(offset) == n) {
                int utf16End = matchUtf16(reader, dataSize, offset, needle);
                if (utf16End > 0) {
                    out.add(new Occurrence(offset, utf16End, false));
                    offset = utf16End;
                    continue;
                }
                if (ascii) {
                    int utf8End = matchUtf8(reader, dataSize, offset, needle);
                    if (utf8End > 0) {
                        out.add(new Occurrence(offset, utf8End, true));
                        offset = utf8End;
                        continue;
                    }
                }
            }
            offset += 4;
        }
        return out;
    }

    private static int matchUtf16(IntReader reader, int dataSize,
                                  int offset, String needle) {
        int n = needle.length();
        int fieldBytes = 4 + align4((n + 1) * 2);
        if (offset + fieldBytes > dataSize) return -1;
        for (int i = 0; i < n; i++) {
            int word = reader.readIntAt(offset + 4 + (i / 2) * 4);
            int ch = (i % 2 == 0) ? (word & 0xffff) : ((word >> 16) & 0xffff);
            if (ch != needle.charAt(i)) return -1;
        }
        int termWord = reader.readIntAt(offset + 4 + (n / 2) * 4);
        int term = (n % 2 == 0) ? (termWord & 0xffff) : ((termWord >> 16) & 0xffff);
        if (term != 0) return -1;
        return offset + fieldBytes;
    }

    private static int matchUtf8(IntReader reader, int dataSize,
                                 int offset, String needle) {
        int n = needle.length();
        int fieldBytes = 4 + align4(n + 1);
        if (offset + fieldBytes > dataSize) return -1;
        for (int i = 0; i < n; i++) {
            int word = reader.readIntAt(offset + 4 + (i / 4) * 4);
            int b = (word >> ((i % 4) * 8)) & 0xff;
            if (b != needle.charAt(i)) return -1;
        }
        int termWord = reader.readIntAt(offset + 4 + (n / 4) * 4);
        int term = (termWord >> ((n % 4) * 8)) & 0xff;
        if (term != 0) return -1;
        return offset + fieldBytes;
    }

    static int align4(int value) {
        return (value + 3) & ~3;
    }

    static int readInt32Le(byte[] data, int offset) {
        return (data[offset] & 0xff)
                | ((data[offset + 1] & 0xff) << 8)
                | ((data[offset + 2] & 0xff) << 16)
                | ((data[offset + 3] & 0xff) << 24);
    }
}
