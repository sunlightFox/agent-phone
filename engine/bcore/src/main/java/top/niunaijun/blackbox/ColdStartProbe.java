package top.niunaijun.blackbox;

import android.content.Context;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;

import java.io.File;
import java.io.FileWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;

/**
 * AK-1 S0 cold-start segment probe.
 *
 * <p>Every line carries {@code t=} (elapsedRealtime / CLOCK_BOOTTIME ms),
 * which is comparable across the host, server and guest processes, so one
 * launch can be reconstructed segment by segment from logs/coldstart.log:
 * bridge entry -> process pull-up -> hook init -> bind PM query -> context
 * -> native/IO -> makeApplication -> providers -> Application.onCreate ->
 * activity resumed -> first draw -> content-ready -> session READY
 * (the last three host-side segments land in offscreen.log with the same
 * boottime stamps).
 *
 * <p>Tax ledger (AK-1 v1.1 §7): every line carries {@code tax=} —
 * eliminable (our overhead, removable by engineering), structural
 * (stub-model cost), guest_own (third-party init we cannot compress),
 * or unmeasured (composite/wait segments). Aggregating lines by
 * seg+tax over repeated paired runs yields the p50/p95 ledger; the
 * first line per process is {@code seg=probe_env} with device/SDK/host
 * version so samples are attributable. No fixed performance gate is
 * baked in: report the noise baseline first, then set numbers.
 *
 * <p>Overhead contract: {@link #mark}/{@link #span} only read the clock,
 * format one short line and {@code offer} it to a bounded queue. No file
 * IO, no lock shared with the launch path, never blocks the caller; a
 * single daemon writer appends batches. Queue overflow drops lines and
 * reports the dropped count on the next drain instead of slowing launch.
 */
public final class ColdStartProbe {
    private static final String TAG = "AgentPhoneColdStart";
    private static final int QUEUE_CAPACITY = 512;
    private static final long MAX_FILE_BYTES = 262144L;

    private static final ArrayBlockingQueue<String> QUEUE =
            new ArrayBlockingQueue<>(QUEUE_CAPACITY);
    private static volatile boolean writerStarted;
    private static volatile boolean envEmitted;
    private static volatile long dropped;

    private ColdStartProbe() {
    }

    /** Instant segment boundary (no duration). */
    public static void mark(String pkg, String segment, String detail) {
        emit(pkg, segment, -1L, detail);
    }

    /** Segment that started at {@code startElapsedMs} (elapsedRealtime). */
    public static void span(String pkg, String segment, long startElapsedMs, String detail) {
        long ms = startElapsedMs < 0 ? -1L
                : Math.max(0L, SystemClock.elapsedRealtime() - startElapsedMs);
        emit(pkg, segment, ms, detail);
    }

    public static long now() {
        return SystemClock.elapsedRealtime();
    }

    /** AK-1 v1.1 tax-ledger class per segment. */
    static String taxClass(String segment) {
        if (segment == null) return "unmeasured";
        switch (segment) {
            case "bridge_ready_join":
            case "bridge_evidence_query":
            case "bridge_pre_launch":
            case "pm_generate":
            case "facts_load":
            case "facts_build":
            case "facts_backfill":
            case "facts_write_install":
            case "hook_init":
            case "bind_pm_query":
            case "bind_context":
            case "bind_native_io":
                return "eliminable";
            case "process_pullup":
            case "process_start":
                return "structural";
            case "bind_make_app":
            case "bind_providers":
            case "bind_app_oncreate":
                return "guest_own";
            default:
                return "unmeasured";
        }
    }

    static String formatLine(long t, String pkg, String segment, long ms,
                             int pid, String detail) {
        StringBuilder sb = new StringBuilder(128);
        sb.append("t=").append(t)
                .append(" pkg=").append(pkg == null ? "-" : pkg)
                .append(" seg=").append(segment)
                .append(" tax=").append(taxClass(segment));
        if (ms >= 0) sb.append(" ms=").append(ms);
        sb.append(" pid=").append(pid);
        if (detail != null && !detail.isEmpty()) sb.append(' ').append(detail);
        return sb.toString();
    }

    private static void emit(String pkg, String segment, long ms, String detail) {
        try {
            if (!envEmitted) {
                envEmitted = true;
                emitEnv();
            }
            String line = formatLine(SystemClock.elapsedRealtime(), pkg, segment, ms,
                    Process.myPid(), detail);
            Log.i(TAG, line);
            ensureWriter();
            if (!QUEUE.offer(line)) {
                dropped++;
            }
        } catch (Throwable ignored) {
            // Diagnostics must never break a launch.
        }
    }

    private static void emitEnv() {
        try {
            String hostVersion = "-";
            Context ctx = BlackBoxCore.getContext();
            if (ctx != null) {
                try {
                    hostVersion = ctx.getPackageManager()
                            .getPackageInfo(ctx.getPackageName(), 0).versionName;
                } catch (Throwable ignored) {
                }
            }
            String line = formatLine(SystemClock.elapsedRealtime(), "-", "probe_env",
                    -1L, Process.myPid(),
                    "device=" + android.os.Build.MANUFACTURER + "/" + android.os.Build.MODEL
                            + " sdk=" + android.os.Build.VERSION.SDK_INT
                            + " hostVersion=" + hostVersion);
            Log.i(TAG, line);
            ensureWriter();
            if (!QUEUE.offer(line)) dropped++;
        } catch (Throwable ignored) {
        }
    }

    public static long droppedCount() {
        return dropped;
    }

    private static void ensureWriter() {
        if (writerStarted) return;
        synchronized (ColdStartProbe.class) {
            if (writerStarted) return;
            writerStarted = true;
            Thread writer = new Thread(ColdStartProbe::writeLoop, "agentphone-coldstart-probe");
            writer.setDaemon(true);
            writer.start();
        }
    }

    private static void writeLoop() {
        List<String> batch = new ArrayList<>(64);
        while (!Thread.currentThread().isInterrupted()) {
            String first;
            try {
                first = QUEUE.take();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            batch.clear();
            batch.add(first);
            QUEUE.drainTo(batch, 63);
            try {
                Context ctx = BlackBoxCore.getContext();
                if (ctx == null) continue;
                File dir = new File(ctx.getFilesDir(), "logs");
                if (!dir.exists()) dir.mkdirs();
                File file = new File(dir, "coldstart.log");
                if (file.length() > MAX_FILE_BYTES) {
                    File previous = new File(dir, "coldstart.log.1");
                    if (previous.exists()) previous.delete();
                    file.renameTo(previous);
                }
                long lost = dropped;
                if (lost > 0) dropped = 0;
                try (FileWriter w = new FileWriter(file, true)) {
                    if (lost > 0) {
                        w.write("t=" + SystemClock.elapsedRealtime()
                                + " pkg=- seg=probe_dropped count=" + lost
                                + " pid=" + Process.myPid() + "\n");
                    }
                    for (String line : batch) {
                        w.write(line);
                        w.write('\n');
                    }
                }
            } catch (Throwable ignored) {
                // Next batch retries; launch path is unaffected either way.
            }
        }
    }
}
