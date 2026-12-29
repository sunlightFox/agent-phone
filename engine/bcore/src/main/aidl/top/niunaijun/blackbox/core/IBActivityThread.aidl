// Agent Phone: query current guest Activity through the existing private Binder.
// IBActivityThread.aidl
package top.niunaijun.blackbox.core;

// Declare any non-default types here with import statements

import android.os.IBinder;
import android.content.ComponentName;
import android.content.Intent;
import java.util.List;
import android.content.pm.ResolveInfo;
import android.content.pm.ActivityInfo;
import top.niunaijun.blackbox.entity.am.ReceiverData;

interface IBActivityThread {
    IBinder getActivityThread();
    void bindApplication();
    void restartJobService(String selfId);
    IBinder acquireContentProviderClient(in ProviderInfo providerInfo);

    IBinder peekService(in Intent intent);
    void stopService(in Intent componentName);

    void finishActivity(IBinder token);
    void handleNewIntent(IBinder token, in Intent intent);

    void scheduleReceiver(in ReceiverData data);
    android.os.Bundle guestActivity();
    // Read-only environment signal snapshot collected in the guest process.
    android.os.Bundle guestSignalSnapshot(String endpointUrls);
    // Offscreen control channel + window migration (old container route).
    IBinder guestUiBinder();
    boolean recreateTopActivity();
    boolean moveTopTaskToBack();
}
