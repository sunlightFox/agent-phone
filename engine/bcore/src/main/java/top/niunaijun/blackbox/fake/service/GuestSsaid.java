package top.niunaijun.blackbox.fake.service;

import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Bundle;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Locale;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.core.env.BEnvironment;
import top.niunaijun.blackbox.utils.Slog;

/**
 * Guest-scoped Settings.Secure.ANDROID_ID (SSAID).
 *
 * <p>Platform semantics (API 26+): the SSAID is unique to the combination of
 * app-signing key, user and device; it survives clear-data and changes when
 * the signing key changes. A guest process runs under the host UID and the
 * settings provider attribution is rewritten to the host package, so without
 * this the guest would read the <em>host app's</em> SSAID: every guest would
 * share one value, equal to the container's own Android ID. That is neither
 * the guest's identity nor a stable per-app identity.
 *
 * <p>This mirrors the platform instead of impersonating another app: one
 * random 64-bit value is generated per (guest package, signing certificate,
 * container user), persisted in the container system directory (outside the
 * guest data dir, so clear-data does not reset it), and served only for
 * {@code android_id} reads in the secure settings table. It never claims to
 * be the value the same app would get natively, a hardware identifier, or
 * another package's identifier. All other settings reads pass through to the
 * real provider unchanged.
 */
public final class GuestSsaid {
    private static final String TAG = "SignalDiag";
    private static final String ANDROID_ID = "android_id";
    private static final Object LOCK = new Object();
    private static String sCachedKey;
    private static String sCachedValue;

    private GuestSsaid() {
    }

    /** Guest package for this process, or null when not a guest process. */
    private static String guestPackage() {
        try {
            if (!BlackBoxCore.get().isBlackProcess()) return null;
            String pkg = BActivityThread.getAppPackageName();
            if (pkg == null || pkg.equals(BlackBoxCore.getHostPkg())) return null;
            return pkg;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * Intercept a settings-provider {@code call} for GET_secure/android_id.
     * Returns the result Bundle, or null to pass through to the real provider.
     */
    public static Object interceptCall(Object[] args) {
        if (args == null) return null;
        String pkg = guestPackage();
        if (pkg == null) return null;
        for (int i = 0; i + 1 < args.length; i++) {
            if ("GET_secure".equals(args[i]) && ANDROID_ID.equals(args[i + 1])) {
                String value = ssaidFor(pkg);
                if (value == null) return null;
                Bundle bundle = new Bundle();
                bundle.putString("value", value);
                Slog.d(TAG, "android_id call guest=" + pkg + " scoped=guest hash=" + shortHash(value));
                return bundle;
            }
        }
        return null;
    }

    /**
     * Intercept a settings-provider {@code query} that asks only for
     * android_id. Returns a cursor, or null to pass through (the caller then
     * post-processes the real cursor via {@link #rewriteCursor}).
     */
    public static Object interceptQuery(Object[] args) {
        if (args == null) return null;
        String pkg = guestPackage();
        if (pkg == null) return null;
        Uri uri = findUri(args);
        if (!isSecureSettingsUri(uri)) return null;
        String[] selectionArgs = findSelectionArgs(args);
        boolean onlyAndroidId = selectionArgs != null && selectionArgs.length == 1
                && ANDROID_ID.equals(selectionArgs[0]);
        boolean pathAndroidId = uri.getPathSegments().contains(ANDROID_ID);
        if (!onlyAndroidId && !pathAndroidId) return null;
        String value = ssaidFor(pkg);
        if (value == null) return null;
        String[] columns = findProjection(args);
        MatrixCursor cursor = new MatrixCursor(columns);
        Object[] row = new Object[columns.length];
        for (int i = 0; i < columns.length; i++) {
            row[i] = "name".equals(columns[i]) ? ANDROID_ID : value;
        }
        cursor.addRow(row);
        Slog.d(TAG, "android_id query guest=" + pkg + " scoped=guest hash=" + shortHash(value));
        return cursor;
    }

    /**
     * Post-process a real secure-settings cursor: if it contains an
     * android_id row (that row carries the host SSAID), return a copy with
     * the guest-scoped value. Otherwise return the cursor unchanged.
     */
    public static Object rewriteCursor(Object[] args, Object result) {
        if (!(result instanceof Cursor)) return result;
        String pkg = guestPackage();
        if (pkg == null) return result;
        if (!isSecureSettingsUri(findUri(args))) return result;
        Cursor cursor = (Cursor) result;
        try {
            int nameIdx = cursor.getColumnIndex("name");
            int valueIdx = cursor.getColumnIndex("value");
            if (nameIdx < 0 || valueIdx < 0) return result;
            boolean found = false;
            for (cursor.moveToFirst(); !cursor.isAfterLast(); cursor.moveToNext()) {
                if (ANDROID_ID.equals(cursor.getString(nameIdx))) {
                    found = true;
                    break;
                }
            }
            if (!found) {
                cursor.moveToFirst();
                return result;
            }
            String value = ssaidFor(pkg);
            if (value == null) {
                cursor.moveToFirst();
                return result;
            }
            String[] columns = cursor.getColumnNames();
            MatrixCursor copy = new MatrixCursor(columns);
            for (cursor.moveToFirst(); !cursor.isAfterLast(); cursor.moveToNext()) {
                Object[] row = new Object[columns.length];
                for (int i = 0; i < columns.length; i++) {
                    row[i] = cursor.getString(i);
                }
                if (ANDROID_ID.equals(cursor.getString(nameIdx))) {
                    row[valueIdx] = value;
                }
                copy.addRow(row);
            }
            cursor.close();
            Slog.d(TAG, "android_id cursor-rewrite guest=" + pkg + " hash=" + shortHash(value));
            return copy;
        } catch (Throwable t) {
            Slog.w(TAG, "android_id cursor rewrite failed: " + t);
            return result;
        }
    }

    private static boolean isSecureSettingsUri(Uri uri) {
        return uri != null && "settings".equals(uri.getAuthority())
                && uri.getPathSegments().contains("secure");
    }

    private static Uri findUri(Object[] args) {
        if (args == null) return null;
        for (Object arg : args) {
            if (arg instanceof Uri) return (Uri) arg;
        }
        return null;
    }

    private static String[] findSelectionArgs(Object[] args) {
        for (Object arg : args) {
            if (arg instanceof Bundle) {
                String[] selectionArgs =
                        ((Bundle) arg).getStringArray("android:query-arg-sql-selection-args");
                if (selectionArgs != null) return selectionArgs;
            }
        }
        // Legacy query(String, Uri, String[], String, String[], String).
        for (int i = 0; i + 1 < args.length; i++) {
            if (args[i] instanceof String && args[i + 1] instanceof String[]) {
                return (String[]) args[i + 1];
            }
        }
        return null;
    }

    private static String[] findProjection(Object[] args) {
        for (Object arg : args) {
            if (arg instanceof String[]) {
                String[] projection = (String[]) arg;
                for (String column : projection) {
                    if ("value".equals(column)) return projection;
                }
            }
        }
        return new String[]{"name", "value"};
    }

    /** Stable guest SSAID, or null if it cannot be established. */
    static String ssaidFor(String pkg) {
        int userId = BActivityThread.getUserId();
        String signingDigest = signingDigest(pkg, userId);
        String key = userId + "/" + pkg + "/" + signingDigest;
        synchronized (LOCK) {
            if (key.equals(sCachedKey) && sCachedValue != null) return sCachedValue;
            try {
                File dir = new File(BEnvironment.getSystemDir(), "ssaid/" + userId);
                if (!dir.exists() && !dir.mkdirs()) return null;
                File file = new File(dir, pkg);
                String stored = readFile(file);
                if (stored != null) {
                    String[] parts = stored.trim().split("\\s+");
                    if (parts.length == 2 && parts[0].equals(signingDigest)
                            && parts[1].matches("[0-9a-f]{16}")) {
                        sCachedKey = key;
                        sCachedValue = parts[1];
                        return parts[1];
                    }
                }
                // First sight of this (package, signing key, user), or the
                // signing key changed: generate a fresh value, as the
                // platform does. Never derived from a hardware identifier.
                String value = String.format(Locale.US, "%016x",
                        new SecureRandom().nextLong());
                writeFile(file, signingDigest + " " + value + "\n");
                sCachedKey = key;
                sCachedValue = value;
                return value;
            } catch (Throwable t) {
                Slog.w(TAG, "ssaidFor failed guest=" + pkg + ": " + t);
                return null;
            }
        }
    }

    private static String signingDigest(String pkg, int userId) {
        try {
            PackageInfo info = BlackBoxCore.getBPackageManager().getPackageInfo(
                    pkg, PackageManager.GET_SIGNING_CERTIFICATES | PackageManager.GET_SIGNATURES, userId);
            Signature[] signatures = null;
            if (info != null && info.signingInfo != null) {
                signatures = info.signingInfo.getApkContentsSigners();
            }
            if ((signatures == null || signatures.length == 0) && info != null) {
                signatures = info.signatures;
            }
            if (signatures == null || signatures.length == 0) return "unsigned";
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (Signature signature : signatures) {
                digest.update(signature.toByteArray());
            }
            return hex(digest.digest());
        } catch (Throwable t) {
            return "unsigned";
        }
    }

    private static String readFile(File file) {
        if (!file.isFile()) return null;
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] buffer = new byte[(int) Math.min(file.length(), 4096)];
            int read = in.read(buffer);
            return read > 0 ? new String(buffer, 0, read, StandardCharsets.UTF_8) : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static void writeFile(File file, String content) throws Exception {
        File tmp = new File(file.getParentFile(), file.getName() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(content.getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        }
        if (!tmp.renameTo(file)) {
            try (FileOutputStream out = new FileOutputStream(file)) {
                out.write(content.getBytes(StandardCharsets.UTF_8));
            }
            tmp.delete();
        }
    }

    /** Short hash for diagnostics; never log identifier values themselves. */
    public static String shortHash(String value) {
        if (value == null) return "null";
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            return hex(digest).substring(0, 12);
        } catch (Throwable t) {
            return "unhashable";
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) sb.append(String.format(Locale.US, "%02x", b));
        return sb.toString();
    }
}
