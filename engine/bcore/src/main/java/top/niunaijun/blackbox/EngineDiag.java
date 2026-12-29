package top.niunaijun.blackbox;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Engine stage diagnostics in container-readable files/logs/engine.log (fs_read). */
public final class EngineDiag {
    private static final String TAG = "AgentPhoneBcore";
    private EngineDiag() {}

    public static synchronized void log(String stage, String detail) {
        String line = new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(new Date())
                + " [" + stage + "] " + detail;
        Log.i(TAG, line);
        try {
            Context ctx = BlackBoxCore.getContext();
            if (ctx == null) return;
            File dir = new File(ctx.getFilesDir(), "logs");
            if (!dir.exists()) dir.mkdirs();
            File file = new File(dir, "engine.log");
            if (file.length() > 262144) file.renameTo(new File(dir, "engine.log.1"));
            try (FileWriter w = new FileWriter(file, true)) {
                w.write(line + "\n");
            }
        } catch (Throwable ignored) {
        }
    }

    public static void log(String stage, String detail, Throwable error) {
        log(stage, detail + " cause=" + BcoreDiagnostics.causeChain(error));
    }
}
