package top.niunaijun.blackbox.fake.service;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.util.LinkedHashMap;
import java.util.Map;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.EngineDiag;

/**
 * Offscreen window redirect config (ported from the old container,
 * v0.4.72/v0.4.74 route). The host creates a VirtualDisplay and writes
 * one line per guest to files/offscreen_display.txt:
 *   pkg displayId epoch sessionId appId
 * The guest is launched on the DEFAULT display (launchDisplayId to an
 * untrusted VirtualDisplay is rejected with SecurityException on real
 * devices and must never be retried); IWindowSessionProxy rewrites the
 * window add/relayout in the guest process so the window lands on the
 * VirtualDisplay surface instead of the physical screen.
 * Exact per-package hit only; a stale config (host process died, VD
 * gone) is cleared by the host main process on attach so guest windows
 * never add to a dead display.
 */
public final class OffscreenDisplay {
    public static final String FILE_NAME = "offscreen_display.txt";

    public static final class Entry {
        public final String pkg;
        public final int displayId;
        public final long epoch;
        public final String sessionId;
        public final String appId;
        Entry(String pkg, int displayId, long epoch, String sessionId, String appId) {
            this.pkg = pkg; this.displayId = displayId; this.epoch = epoch;
            this.sessionId = sessionId; this.appId = appId;
        }
    }

    private static volatile Map<String, Entry> cached = new LinkedHashMap<>();
    private static volatile String cachedText = null;
    // final14 G2: versioned cache key (inode+mtime+size); stable generation
    // skips file IO on every relayout. Atomic rename changes inode, so
    // same-length same-tick epoch writes are still detected.
    private static volatile String cachedVersion = null;

    // Last main-window redirect actually applied in this guest process;
    // host-side proof that the window went to the VD (decor display may
    // still report the default display ATMS launched on).
    public static volatile int lastAppliedDisplay = -1;
    public static volatile String lastAppliedPkg = "";
    public static volatile long lastAppliedAtMs = 0;
    public static volatile long lastAppliedEpoch = 0;
    public static volatile String lastAppliedSessionId = "";

    private OffscreenDisplay() {}

    // Window kinds (old container OffscreenLogic.windowKind).
    public static final int KIND_NONE = 0;
    public static final int KIND_MAIN = 1;
    public static final int KIND_SUB = 2;
    public static final int KIND_FOLLOW = 3;

    public static int kindOf(int type) {
        if (type >= 1 && type <= 3) return KIND_MAIN;
        if (type >= 1000 && type <= 1999) return KIND_SUB;
        switch (type) {
            // Toast/IME/IME-dialog/overlay/phone/system-alert/
            // system-overlay/priority-phone/system-dialog/system-error:
            // follow the main window's display, keep type/token.
            case 2002: case 2003: case 2005: case 2006: case 2007:
            case 2008: case 2010: case 2011: case 2012: case 2038:
                return KIND_FOLLOW;
            default:
                return KIND_NONE;
        }
    }

    /** This process's guest package; host process returns the host pkg (no config hit). */
    public static String guestPkg() {
        try {
            String pkg = top.niunaijun.blackbox.app.BActivityThread.getAppPackageName();
            if (pkg != null && !pkg.isEmpty()) return pkg;
        } catch (Throwable ignored) {}
        try {
            Context ctx = BlackBoxCore.getContext();
            if (ctx != null) return ctx.getPackageName();
        } catch (Throwable ignored) {}
        return "";
    }

    private static synchronized Map<String, Entry> refresh() {
        File configFile = null;
        try {
            Context ctx = BlackBoxCore.getContext();
            if (ctx != null) {
                configFile = new File(ctx.getFilesDir(), FILE_NAME);
            }
        } catch (Throwable ignored) {}
        String version = null;
        try {
            if (configFile != null && configFile.exists()) {
                java.nio.file.attribute.BasicFileAttributes attrs = java.nio.file.Files.readAttributes(
                        configFile.toPath(), java.nio.file.attribute.BasicFileAttributes.class);
                version = String.valueOf(attrs.fileKey()) + "|" + attrs.lastModifiedTime().toMillis()
                        + "|" + attrs.size();
                if (version.equals(cachedVersion) && cachedText != null) return cached;
            } else if (cachedVersion == null && cachedText != null && cachedText.isEmpty()) {
                return cached;
            }
        } catch (Throwable ignored) { version = null; }
        StringBuilder text = new StringBuilder();
        try {
            if (configFile != null) {
                if (configFile.exists()) {
                    try (BufferedReader r = new BufferedReader(new FileReader(configFile))) {
                        String line;
                        while ((line = r.readLine()) != null) text.append(line).append('\n');
                    }
                }
            }
        } catch (Throwable t) {
            EngineDiag.log("offscreen", "stage=config_read_failed", t);
        }
        String t = text.toString();
        cachedVersion = version;
        if (t.equals(cachedText)) return cached;
        cachedText = t;
        cached = parse(t);
        EngineDiag.log("offscreen", "stage=config_loaded pkgs=" + cached.keySet()
                + " pid=" + android.os.Process.myPid());
        return cached;
    }

    static Map<String, Entry> parse(String text) {
        Map<String, Entry> out = new LinkedHashMap<>();
        for (String raw : text.split("\n")) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            String[] p = line.split("\\s+");
            if (p.length < 5) continue;
            try {
                int id = Integer.parseInt(p[1]);
                long epoch = Long.parseLong(p[2]);
                if (id <= 0 || epoch <= 0 || p[3].isEmpty() || p[4].isEmpty()) continue;
                // One VD belongs to one guest; duplicate display/pkg rows
                // are stale crosstalk, first row wins.
                boolean dup = false;
                for (Entry e : out.values()) if (e.displayId == id) dup = true;
                if (!dup && !out.containsKey(p[0]))
                    out.put(p[0], new Entry(p[0], id, epoch, p[3], p[4]));
            } catch (NumberFormatException ignored) {}
        }
        return out;
    }

    public static Entry entry() {
        String pkg = guestPkg();
        if (pkg == null || pkg.isEmpty()) return null;
        Entry entry = refresh().get(pkg);
        // A binder from an older lease cannot keep forcing its former
        // display into relayout attrs after the config advances or clears.
        IWindowSessionProxy.pruneApplied(pkg, entry);
        return entry;
    }

    public static Entry entryFor(String pkg) {
        return pkg == null ? null : refresh().get(pkg);
    }

    public static int targetDisplayId() {
        Entry e = entry();
        return e == null ? -1 : e.displayId;
    }

    // ---- host-side config writes (atomic tmp+rename) ----

    public static synchronized boolean writeConfig(Context ctx, String pkg, int displayId,
            long epoch, String sessionId, String appId) {
        Map<String, Entry> map = new LinkedHashMap<>(readAll(ctx));
        map.values().removeIf(e -> e.displayId == displayId && !e.pkg.equals(pkg));
        map.put(pkg, new Entry(pkg, displayId, epoch, sessionId, appId));
        boolean ok = writeAll(ctx, map);
        invalidateCache();
        EngineDiag.log("offscreen", "stage=config_write pkg=" + pkg + " display=" + displayId
                + " epoch=" + epoch + " ok=" + ok);
        return ok;
    }

    public static synchronized boolean clearConfig(Context ctx, String pkg) {
        Map<String, Entry> map = new LinkedHashMap<>(readAll(ctx));
        if (map.remove(pkg) == null) {
            invalidateCache();
            return true;
        }
        boolean ok = writeAll(ctx, map);
        invalidateCache();
        EngineDiag.log("offscreen", "stage=config_clear pkg=" + pkg + " ok=" + ok);
        return ok;
    }

    /** Host main process start: previous VD died with the old process. */
    public static synchronized void clearStaleConfig(Context ctx) {
        try {
            File f = new File(ctx.getFilesDir(), FILE_NAME);
            if (f.exists() && f.delete())
                EngineDiag.log("offscreen", "stage=config_stale_cleared");
        } catch (Throwable ignored) {}
        invalidateCache();
    }

    private static synchronized void invalidateCache() {
        cachedVersion = null;
        cachedText = null;
        cached = new LinkedHashMap<>();
    }

    static void recordApplied(String pkg, Entry entry, int displayId) {
        lastAppliedDisplay = displayId;
        lastAppliedPkg = pkg == null ? "" : pkg;
        lastAppliedEpoch = entry == null ? 0 : entry.epoch;
        lastAppliedSessionId = entry == null ? "" : entry.sessionId;
        lastAppliedAtMs = System.currentTimeMillis();
    }

    static void clearLastApplied(String pkg, int displayId, long epoch, String sessionId) {
        if (!lastAppliedPkg.equals(pkg) || lastAppliedDisplay != displayId
                || lastAppliedEpoch != epoch || !lastAppliedSessionId.equals(sessionId)) return;
        lastAppliedDisplay = -1;
        lastAppliedPkg = "";
        lastAppliedEpoch = 0;
        lastAppliedSessionId = "";
        lastAppliedAtMs = 0;
    }

    private static Map<String, Entry> readAll(Context ctx) {
        try {
            File f = new File(ctx.getFilesDir(), FILE_NAME);
            if (!f.exists()) return new LinkedHashMap<>();
            StringBuilder text = new StringBuilder();
            try (BufferedReader r = new BufferedReader(new FileReader(f))) {
                String line;
                while ((line = r.readLine()) != null) text.append(line).append('\n');
            }
            return parse(text.toString());
        } catch (Throwable t) {
            return new LinkedHashMap<>();
        }
    }

    private static boolean writeAll(Context ctx, Map<String, Entry> map) {
        try {
            File f = new File(ctx.getFilesDir(), FILE_NAME);
            if (map.isEmpty()) return !f.exists() || f.delete();
            StringBuilder text = new StringBuilder();
            for (Entry e : map.values()) {
                text.append(e.pkg).append(' ').append(e.displayId).append(' ')
                        .append(e.epoch).append(' ').append(e.sessionId).append(' ')
                        .append(e.appId).append('\n');
            }
            File tmp = new File(ctx.getFilesDir(), FILE_NAME + ".tmp");
            try (FileWriter w = new FileWriter(tmp)) { w.write(text.toString()); }
            if (!tmp.renameTo(f)) {
                try (FileWriter w = new FileWriter(f)) { w.write(text.toString()); }
                tmp.delete();
            }
            return true;
        } catch (Throwable t) {
            EngineDiag.log("offscreen", "stage=config_write_failed", t);
            return false;
        }
    }
}
