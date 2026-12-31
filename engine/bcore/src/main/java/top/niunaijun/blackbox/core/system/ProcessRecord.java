package top.niunaijun.blackbox.core.system;

import android.content.pm.ApplicationInfo;
import android.os.Binder;
import android.os.ConditionVariable;
import android.os.IBinder;
import android.os.IInterface;
import android.os.Parcel;
import android.os.Process;
import android.os.RemoteException;
import android.os.SystemClock;

import java.util.Arrays;

import top.niunaijun.blackbox.core.IBActivityThread;
import top.niunaijun.blackbox.entity.AppConfig;
import top.niunaijun.blackbox.proxy.ProxyManifest;

public class ProcessRecord extends Binder {
    public final ApplicationInfo info;
    final public String processName;
    public IBActivityThread bActivityThread;
    public IInterface appThread;
    public int uid;
    public int pid;
    public int buid;
    public int bpid;
    public int callingBUid;
    public int userId;
    /** Guest process runs in a system-forked isolated stub process. */
    public boolean isolated;
    /** Custom transact: isolated stub reports pid + activity-thread binder. */
    public static final int ATTACH_ISOLATED = IBinder.FIRST_CALL_TRANSACTION + 0x49534f;

    public ConditionVariable initLock = new ConditionVariable();
    /** Server-side creation time, for uptime in death attribution. */
    public final long startedAtElapsedMs = SystemClock.elapsedRealtime();
    /** Set before an intentional kill so binder death is not misread as a crash. */
    public volatile String killReason;

    public ProcessRecord(ApplicationInfo info, String processName) {
        this.info = info;
        this.processName = processName;
    }

    public int getCallingBUid() {
        return callingBUid;
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(new Object[]{processName, pid, buid, bpid, uid, pid, userId});
    }

    public String getProviderAuthority() {
        return ProxyManifest.getProxyAuthorities(bpid);
    }

    public AppConfig getClientConfig() {
        AppConfig config = new AppConfig();
        config.packageName = info.packageName;
        config.processName = processName;
        config.bpid = bpid;
        config.buid = buid;
        config.uid = uid;
        config.callingBUid = callingBUid;
        config.userId = userId;
        config.token = this;
        return config;
    }

    public void kill() {
        kill(killReason != null ? killReason : "unspecified");
    }

    public void kill(String reason) {
        if (killReason == null) killReason = reason;
        if (pid > 0) {
            try {
                Process.killProcess(pid);
            } catch (Throwable e) {
                e.printStackTrace();
            }
        }
    }

    public String getPackageName() {
        return info.packageName;
    }

    @Override
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
            throws RemoteException {
        if (code == ATTACH_ISOLATED) {
            int isolatedPid = data.readInt();
            IBinder activityThread = data.readStrongBinder();
            BProcessManagerService.get().attachIsolatedProcess(this, isolatedPid, activityThread);
            if (reply != null) reply.writeNoException();
            return true;
        }
        return super.onTransact(code, data, reply, flags);
    }
}
