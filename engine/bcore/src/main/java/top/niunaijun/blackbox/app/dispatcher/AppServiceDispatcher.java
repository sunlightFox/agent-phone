package top.niunaijun.blackbox.app.dispatcher;

import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.content.res.Configuration;
import android.os.Handler;
import android.os.IBinder;

import java.util.HashMap;
import java.util.Map;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.entity.ServiceRecord;
import top.niunaijun.blackbox.entity.UnbindRecord;
import top.niunaijun.blackbox.proxy.record.ProxyServiceRecord;

import static android.app.Service.START_NOT_STICKY;



public class AppServiceDispatcher {
    public static final String TAG = "AppServiceDispatcher";

    private static final AppServiceDispatcher sServiceDispatcher = new AppServiceDispatcher();

    private Map<Intent.FilterComparison, ServiceRecord> mService = new HashMap<>();

    // Secondary index by guest service component. A stub process hosts
    // one guest process; recreating the same guest service class in the
    // same process is illegal for child-process style services (their
    // onCreate throws on reuse) and wrong in general: native semantics
    // keep one service instance per component per process. If a rebind
    // arrives with a non-identical intent, reuse the live instance.
    private final Map<String, ServiceRecord> mServiceByComponent =
            new HashMap<>();

    // Guest processes already initialized in this (isolated) process;
    // a duplicate bind must not re-run initProcess and reset state.
    private final java.util.Set<String> mInitializedGuests =
            new java.util.HashSet<>();

    public static AppServiceDispatcher get() {
        return sServiceDispatcher;
    }

    private final Handler mHandler = BlackBoxCore.get().getHandler();

    public IBinder onBind(Intent proxyIntent) {
        boolean isolated = proxyIntent != null
                && proxyIntent.getBooleanExtra("_B_|_isolated_", false);
        if (isolated) seedServerBinders(proxyIntent);
        if (isolated && !BlackBoxCore.get().guestHooksReady()) {
            // Hook installation can take longer than the system's service
            // bind ANR window in a freshly forked isolated process under
            // load; blocking onBind on it gets the child process killed
            // before it ever binds. Return a forwarding binder now, install
            // hooks on a background thread, then initialize the guest and
            // create its service on the main thread and publish the real
            // binder through the forwarder. Caller transact() calls block
            // on the forwarder until the delegate is ready.
            ForwardingBinder forwarder = new ForwardingBinder();
            Intent captured = new Intent(proxyIntent);
            Thread init = new Thread(() -> {
              try {
                BlackBoxCore.get().ensureGuestHooks();
                mHandler.post(() -> {
                    forwarder.setDelegate(bindIsolatedWithRetry(captured));
                });
              } catch (Throwable error) {
                top.niunaijun.blackbox.EngineDiag.log("compat",
                        "stage=isolated_hooks_failed pid="
                                + android.os.Process.myPid(), error);
                forwarder.setDelegate(null);
              }
            }, "isolated-guest-init");
            init.setDaemon(true);
            init.start();
            return forwarder;
        }
        if (isolated) return bindIsolatedWithRetry(proxyIntent);
        return onBindInternal(proxyIntent);
    }

    /**
     * First guest Application creation in a fresh isolated process can
     * fail on system providers that are unpublished to the isolated uid
     * (settings authority / user manager), leaving partial state that
     * makes an immediate second attempt succeed. Returning a null binder
     * instead crashes callers that assume a connected child service, so
     * retry once before giving up.
     */
    private IBinder bindIsolatedWithRetry(Intent proxyIntent) {
        Throwable failure = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                IBinder binder = onBindInternal(proxyIntent);
                if (binder != null) return binder;
            } catch (Throwable error) {
                failure = error;
            }
        }
        top.niunaijun.blackbox.EngineDiag.log("compat",
                "stage=isolated_bind_failed pid=" + android.os.Process.myPid(),
                failure);
        return null;
    }

    private IBinder onBindInternal(Intent proxyIntent) {
        BlackBoxCore.get().ensureGuestHooks();
        initIsolatedGuestIfNeeded(proxyIntent);
        ProxyServiceRecord serviceRecord = ProxyServiceRecord.create(proxyIntent);
        Intent intent = serviceRecord.mServiceIntent;
        ServiceInfo serviceInfo = serviceRecord.mServiceInfo;

        if (intent == null || serviceInfo == null)
            return null;



        Service service = getOrCreateService(serviceRecord);
        if (service == null)
            return null;
        intent.setExtrasClassLoader(service.getClassLoader());

        ServiceRecord record = findRecord(intent);
        record.incrementAndGetBindCount(intent);
        if (record.hasBinder(intent)) {
            if (record.isRebind()) {
                service.onRebind(intent);
                record.setRebind(false);
            }
            return record.getBinder(intent);
        }

        try {
            IBinder iBinder = service.onBind(intent);
            record.addBinder(intent, iBinder);
            return iBinder;
        } catch (Throwable e) {
            e.printStackTrace();
        }
        return null;
    }

    public int onStartCommand(Intent proxyIntent, int flags, int startId) {
        BlackBoxCore.get().ensureGuestHooks();
        initIsolatedGuestIfNeeded(proxyIntent);
        ProxyServiceRecord stubRecord = ProxyServiceRecord.create(proxyIntent);
        if (stubRecord.mServiceIntent == null || stubRecord.mServiceInfo == null) {
            return START_NOT_STICKY;
        }


        Service service = getOrCreateService(stubRecord);
        if (service == null)
            return START_NOT_STICKY;
        stubRecord.mServiceIntent.setExtrasClassLoader(service.getClassLoader());
        ServiceRecord record = findRecord(stubRecord.mServiceIntent);
        record.setStartId(stubRecord.mStartId);
        try {
            int i = service.onStartCommand(stubRecord.mServiceIntent, flags, stubRecord.mStartId);
            BlackBoxCore.getBActivityManager().onStartCommand(proxyIntent, stubRecord.mUserId);
            return i;
        } catch (Throwable e) {
            e.printStackTrace();
        }
        return START_NOT_STICKY;
    }

    public void onDestroy() {
        if (mService.size() > 0) {
            for (ServiceRecord record : mService.values()) {
                try {
                    record.getService().onDestroy();
                } catch (Throwable e) {
                    e.printStackTrace();
                }
            }
        }
        mService.clear();
        mServiceByComponent.clear();

    }

    public void onConfigurationChanged(Configuration newConfig) {
        if (mService.size() > 0) {
            for (ServiceRecord record : mService.values()) {
                try {
                    record.getService().onConfigurationChanged(newConfig);
                } catch (Throwable e) {
                    e.printStackTrace();
                }
            }
        }

    }

    public void onLowMemory() {
        if (mService.size() > 0) {
            for (ServiceRecord record : mService.values()) {
                try {
                    record.getService().onLowMemory();
                } catch (Throwable e) {
                    e.printStackTrace();
                }
            }
        }

    }

    public void onTrimMemory(int level) {
        if (mService.size() > 0) {
            for (ServiceRecord record : mService.values()) {
                try {
                    record.getService().onTrimMemory(level);
                } catch (Throwable e) {
                    e.printStackTrace();
                }
            }
        }
        
    }

    public boolean onUnbind(Intent proxyIntent) {
        ProxyServiceRecord stubRecord = ProxyServiceRecord.create(proxyIntent);
        if (stubRecord.mServiceIntent == null || stubRecord.mServiceInfo == null) {
            return false;
        }
        Intent intent = stubRecord.mServiceIntent;

        try {
            UnbindRecord unbindRecord = BlackBoxCore.getBActivityManager().onServiceUnbind(proxyIntent, BlackBoxCore.getUserId());
            if (unbindRecord == null)
                return false;

            Service service = getOrCreateService(stubRecord);
            if (service == null)
                return false;

            stubRecord.mServiceIntent.setExtrasClassLoader(service.getClassLoader());

            ServiceRecord record = findRecord(intent);

            boolean destroy = unbindRecord.getStartId() == 0;
            if (destroy || record.decreaseConnectionCount(intent)) {
                boolean b = service.onUnbind(intent);
                if (destroy) {
                    service.onDestroy();
                    BlackBoxCore.getBActivityManager().onServiceDestroy(proxyIntent, BlackBoxCore.getUserId());
                    removeRecord(intent);
                }
                record.setRebind(true);

            }
        } catch (Throwable e) {
            e.printStackTrace();
        }
        return false;
    }

    public IBinder peekService(Intent intent) {
        ServiceRecord record = findRecord(intent);
        if (record == null) {
            return null;
        }
        return record.getBinder(intent);
    }

    public void stopService(Intent intent) {
        if (intent == null)
            return;
        ServiceRecord record = findRecord(intent);
        if (record == null)
            return;
        if (record.getService() != null) {
            boolean destroy = record.getStartId() > 0;
            try {
                if (destroy) {
                    mHandler.post(() -> record.getService().onDestroy());
                    BlackBoxCore.getBActivityManager().onServiceDestroy(intent, BlackBoxCore.getUserId());
                    removeRecord(intent);
                }
            } catch (Throwable e) {
                e.printStackTrace();
            }
        }
    }

    /** Binder that forwards transact() to a delegate published later. */
    static final class ForwardingBinder extends android.os.Binder {
        private final java.util.concurrent.CountDownLatch ready =
                new java.util.concurrent.CountDownLatch(1);
        private volatile IBinder delegate;

        void setDelegate(IBinder binder) {
            delegate = binder;
            ready.countDown();
        }

        @Override
        protected boolean onTransact(int code, android.os.Parcel data,
                                     android.os.Parcel reply, int flags)
                throws android.os.RemoteException {
            if (code == IBinder.INTERFACE_TRANSACTION) {
                // Descriptor is the guest service's; unknown until ready.
                // Fall through to the delegate wait below.
            }
            try {
                if (!ready.await(180, java.util.concurrent.TimeUnit.SECONDS)) {
                    return false;
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
            IBinder target = delegate;
            if (target == null) return false;
            return target.transact(code, data, reply, flags);
        }
    }

    private ServiceRecord findRecord(Intent intent) {
        return mService.get(new Intent.FilterComparison(intent));
    }

    private void removeRecord(Intent intent) {
        ServiceRecord removed =
                mService.remove(new Intent.FilterComparison(intent));
        if (removed != null) {
            mServiceByComponent.values().removeIf(r -> r == removed);
        }
    }

    /**
     * Isolated stub processes are forked by the system for the bind itself,
     * so no init_process provider call ever reaches them. The stub intent
     * carries the guest AppConfig; initialize this process as that guest
     * process and report pid/binder back to the server record token.
     */
    private void seedServerBinders(Intent proxyIntent) {
        try {
            android.os.Bundle binders =
                    proxyIntent.getBundleExtra("_B_|_server_binders_");
            if (binders == null) return;
            for (String name : binders.keySet()) {
                BlackBoxCore.get().seedService(name, binders.getBinder(name));
            }
        } catch (Throwable ignored) {
        }
    }

    private void initIsolatedGuestIfNeeded(Intent proxyIntent) {
        if (proxyIntent == null || !proxyIntent.getBooleanExtra("_B_|_isolated_", false)) {
            return;
        }
        try {
            proxyIntent.setExtrasClassLoader(
                    top.niunaijun.blackbox.entity.AppConfig.class.getClassLoader());
            top.niunaijun.blackbox.entity.AppConfig config =
                    proxyIntent.getParcelableExtra("_B_|_app_config_");
            if (config == null) {
                top.niunaijun.blackbox.EngineDiag.log("compat",
                        "stage=isolated_init_no_config pid=" + android.os.Process.myPid());
                return;
            }
            String guestKey = config.packageName + "|" + config.processName
                    + "|" + config.bpid;
            synchronized (mInitializedGuests) {
                if (!mInitializedGuests.add(guestKey)) {
                    // Duplicate bind in the same isolated process: the
                    // guest is already initialized; re-running
                    // initProcess resets state mid-handshake.
                    reportIsolatedAttach(config);
                    return;
                }
            }
            BlackBoxCore.currentActivityThread().initProcess(config);
            top.niunaijun.blackbox.EngineDiag.log("compat",
                    "stage=isolated_init pkg=" + config.packageName
                            + " process=" + config.processName
                            + " pid=" + android.os.Process.myPid()
                            + " uid=" + android.os.Process.myUid()
                            + " bpid=" + config.bpid);
            reportIsolatedAttach(config);
        } catch (Throwable error) {
            top.niunaijun.blackbox.EngineDiag.log("compat",
                    "stage=isolated_init_failed pid=" + android.os.Process.myPid(), error);
        }
    }

    private void reportIsolatedAttach(top.niunaijun.blackbox.entity.AppConfig config) {
        if (config.token == null) return;
        android.os.Parcel data = android.os.Parcel.obtain();
        android.os.Parcel reply = android.os.Parcel.obtain();
        try {
            data.writeInt(android.os.Process.myPid());
            data.writeStrongBinder(BlackBoxCore.currentActivityThread());
            config.token.transact(
                    top.niunaijun.blackbox.core.system.ProcessRecord.ATTACH_ISOLATED,
                    data, reply, 0);
            reply.readException();
        } catch (Throwable ignored) {
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private Service getOrCreateService(ProxyServiceRecord proxyServiceRecord) {
        Intent intent = proxyServiceRecord.mServiceIntent;
        ServiceInfo serviceInfo = proxyServiceRecord.mServiceInfo;
        IBinder token = proxyServiceRecord.mToken;

        ServiceRecord record = findRecord(intent);
        if (record != null && record.getService() != null) {
            return record.getService();
        }
        String componentKey = serviceInfo.packageName + "/" + serviceInfo.name;
        ServiceRecord byComponent = mServiceByComponent.get(componentKey);
        if (byComponent != null && byComponent.getService() != null) {
            // Same guest service already live in this process under a
            // non-identical intent: reuse it instead of recreating
            // (recreation is illegal for child-process services and
            // splits binder state for the rest).
            mService.put(new Intent.FilterComparison(intent), byComponent);
            top.niunaijun.blackbox.EngineDiag.log("compat",
                    "stage=service_reuse_component component=" + componentKey
                            + " pid=" + android.os.Process.myPid());
            return byComponent.getService();
        }
        Service service = BlackBoxCore.currentActivityThread().createService(serviceInfo, token);
        if (service == null)
            return null;
        record = new ServiceRecord();
        record.setService(service);
        mService.put(new Intent.FilterComparison(intent), record);
        mServiceByComponent.put(componentKey, record);
        return service;
    }
}
