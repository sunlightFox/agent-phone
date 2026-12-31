package top.niunaijun.blackbox.fake.service;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ParcelIdentityScannerTest {
    private static final String GUEST = "com.example.guest";
    private static final String HOST = "dev.agentphone";

    private static byte[] parcelLike(Object... fields) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (Object field : fields) {
            if (field instanceof Integer) {
                writeInt32Le(out, (Integer) field);
            } else if (field instanceof String) {
                writeString16(out, (String) field);
            } else if (field instanceof byte[]) {
                out.write((byte[]) field);
            }
        }
        return out.toByteArray();
    }

    private static void writeInt32Le(ByteArrayOutputStream out, int value) {
        out.write(value & 0xff);
        out.write((value >> 8) & 0xff);
        out.write((value >> 16) & 0xff);
        out.write((value >> 24) & 0xff);
    }

    private static void writeString16(ByteArrayOutputStream out, String value) {
        writeInt32Le(out, value.length());
        for (int i = 0; i < value.length(); i++) {
            out.write(value.charAt(i) & 0xff);
            out.write((value.charAt(i) >> 8) & 0xff);
        }
        out.write(0);
        out.write(0);
        while (out.size() % 4 != 0) out.write(0);
    }

    private static void writeString8(ByteArrayOutputStream out, String value) {
        writeInt32Le(out, value.length());
        for (int i = 0; i < value.length(); i++) out.write(value.charAt(i));
        out.write(0);
        while (out.size() % 4 != 0) out.write(0);
    }

    @Test
    public void findsUtf16PackageField() throws Exception {
        byte[] data = parcelLike(7, GUEST, 42);
        List<ParcelIdentityScanner.Occurrence> found =
                ParcelIdentityScanner.find(data, GUEST);
        assertEquals(1, found.size());
        assertEquals(4, found.get(0).start);
        assertFalse(found.get(0).utf8);
        // Field is length prefix + padded UTF-16 + terminator.
        assertEquals(4 + 4 + ParcelIdentityScanner.align4((GUEST.length() + 1) * 2),
                found.get(0).end);
    }

    @Test
    public void findsUtf8PackageField() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeInt32Le(out, 1);
        writeString8(out, GUEST);
        writeInt32Le(out, 2);
        List<ParcelIdentityScanner.Occurrence> found =
                ParcelIdentityScanner.find(out.toByteArray(), GUEST);
        assertEquals(1, found.size());
        assertTrue(found.get(0).utf8);
        assertEquals(4, found.get(0).start);
    }

    @Test
    public void findsMultipleOccurrences() throws Exception {
        byte[] data = parcelLike(GUEST, "other", GUEST);
        assertEquals(2, ParcelIdentityScanner.find(data, GUEST).size());
    }

    @Test
    public void ignoresSubstringAndLongerStrings() throws Exception {
        byte[] data = parcelLike(GUEST + ".suffix", "prefix." + GUEST, HOST);
        assertTrue(ParcelIdentityScanner.find(data, GUEST).isEmpty());
    }

    @Test
    public void ignoresRawBytesWithoutLengthPrefix() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeInt32Le(out, 99);
        for (int i = 0; i < GUEST.length(); i++) {
            out.write(GUEST.charAt(i));
            out.write(0);
        }
        out.write(0);
        out.write(0);
        assertTrue(ParcelIdentityScanner.find(out.toByteArray(), GUEST).isEmpty());
    }

    @Test
    public void emptyAndNullInputs() {
        assertTrue(ParcelIdentityScanner.find(null, GUEST).isEmpty());
        assertTrue(ParcelIdentityScanner.find(new byte[0], GUEST).isEmpty());
        assertTrue(ParcelIdentityScanner.find(new byte[16], null).isEmpty());
        assertTrue(ParcelIdentityScanner.find(new byte[16], "").isEmpty());
    }
}
