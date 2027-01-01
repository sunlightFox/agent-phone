// Agent Phone: foreground keep-alive for the :black registry process.
package top.niunaijun.blackbox.core.system;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.SystemClock;
import android.util.Log;

import androidx.core.app.NotificationCompat;

import top.niunaijun.blackbox.EngineDiag;

/**
 * Keeps the :black server process schedulable while the container runs.
 *
 * <p>The server process owns the guest package/process registry and
 * answers synchronous binder calls from guest main and isolated child
 * processes. It hosts no activity and no bound service, so without a
 * foreground component the system classifies it cached-empty and
 * freezes it even while a guest is in the foreground. Frozen-process
 * sync transactions fail with DeadObjectException, which collapses
 * child-process binds (package-info lookup returns null mid-bind) and
 * can crash the guest. A special-use foreground service is the
 * platform-supported way to keep this registry process alive; it is
 * started when the server process initializes and retried (throttled)
 * on later service requests if a background-start restriction denied
 * the first attempt.
 */
public class DaemonService extends Service {
    public static final String TAG = "DaemonService";
    private static final int NOTIFY_ID = 0x41475048; // "AGPH"
    private static final String CHANNEL_ID = "agentphone_container";
    private static final long START_RETRY_INTERVAL_MS = 30_000L;

    private static volatile boolean sRunning;
    private static volatile long sLastStartAttemptMs;

    /** Throttled, best-effort start; safe to call on every server request. */
    public static void ensureStarted(Context context) {
        if (context == null || sRunning) return;
        long now = SystemClock.elapsedRealtime();
        if (now - sLastStartAttemptMs < START_RETRY_INTERVAL_MS) return;
        sLastStartAttemptMs = now;
        try {
            Intent intent = new Intent(context, DaemonService.class);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent);
            } else {
                context.startService(intent);
            }
            EngineDiag.log("daemon", "stage=start_requested");
        } catch (Throwable error) {
            // Background FGS-start restrictions can deny this when the
            // container is woken without a visible activity. The next
            // server request retries after the throttle interval; guest
            // binder calls still work while :black stays unfrozen.
            EngineDiag.log("daemon", "stage=start_denied", error);
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createNotificationChannel();
        try {
            Notification notification = new NotificationCompat.Builder(this, CHANNEL_ID)
                    .setContentTitle("agent-phone")
                    .setContentText("容器运行中")
                    .setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setPriority(NotificationCompat.PRIORITY_LOW)
                    .setOngoing(true)
                    .setAutoCancel(false)
                    .build();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIFY_ID, notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(NOTIFY_ID, notification);
            }
            sRunning = true;
            EngineDiag.log("daemon", "stage=foreground pid=" + android.os.Process.myPid());
        } catch (Throwable error) {
            Log.e(TAG, "startForeground failed", error);
            EngineDiag.log("daemon", "stage=foreground_failed", error);
            stopSelf();
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        sRunning = false;
        EngineDiag.log("daemon", "stage=destroyed");
        super.onDestroy();
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager == null) return;
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID, "agent-phone 容器", NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("容器后台运行时保持注册表进程可用");
        channel.setShowBadge(false);
        channel.setSound(null, null);
        channel.enableVibration(false);
        manager.createNotificationChannel(channel);
    }
}
