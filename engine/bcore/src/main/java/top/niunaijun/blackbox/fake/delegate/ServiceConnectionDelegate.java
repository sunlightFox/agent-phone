package top.niunaijun.blackbox.fake.delegate;

import android.app.IServiceConnection;
import android.content.ComponentName;
import android.content.Intent;
import android.os.IBinder;
import android.os.RemoteException;

import java.util.HashMap;
import java.util.Map;

import black.android.app.BRIServiceConnectionO;
import top.niunaijun.blackbox.utils.compat.BuildCompat;


public class ServiceConnectionDelegate extends IServiceConnection.Stub {
    private static final Map<IBinder, ServiceConnectionDelegate> sServiceConnectDelegate = new HashMap<>();
    private final IServiceConnection mConn;
    private final ComponentName mComponentName;
    private final ConnectedStateTracker mConnectedState =
            new ConnectedStateTracker();

    private ServiceConnectionDelegate(IServiceConnection mConn, ComponentName targetComponent) {
        this.mConn = mConn;
        this.mComponentName = targetComponent;
    }

    public static ServiceConnectionDelegate getDelegate(IBinder iBinder) {
        return sServiceConnectDelegate.get(iBinder);
    }

    public static IServiceConnection createProxy(IServiceConnection base, Intent intent) {
        final IBinder iBinder = base.asBinder();
        ServiceConnectionDelegate delegate = sServiceConnectDelegate.get(iBinder);
        if (delegate == null) {
            try {
                iBinder.linkToDeath(new IBinder.DeathRecipient() {
                    @Override
                    public void binderDied() {
                        sServiceConnectDelegate.remove(iBinder);
                        iBinder.unlinkToDeath(this, 0);
                    }
                }, 0);
            } catch (RemoteException e) {
                e.printStackTrace();
            }
            delegate = new ServiceConnectionDelegate(base, intent.getComponent());
            sServiceConnectDelegate.put(iBinder, delegate);
        }
        return delegate;
    }

    @Override
    public void connected(ComponentName name, IBinder service) throws RemoteException {
        connected(name, service, false);
    }

    public void connected(ComponentName name, IBinder service, boolean dead) throws RemoteException {
        // Native dedup delivers connected once per connection+service;
        // drop duplicates so strict guests do not tear the connection
        // down as an error (which unbinds every binding and destroys
        // the service). Re-armed by disconnected/death/unbind.
        String key = mComponentName == null ? null
                : mComponentName.flattenToString();
        if (service != null && !mConnectedState.onConnected(key, dead)) {
            top.niunaijun.blackbox.EngineDiag.log("compat",
                    "stage=connected_duplicate_dropped component=" + key);
            return;
        }
        if (BuildCompat.isOreo()) {
            BRIServiceConnectionO.get(mConn).connected(mComponentName, service, dead);
        } else {
            mConn.connected(name, service);
        }
    }

    // No @Override: the compile-time IServiceConnection stub lacks this
    // method, but the framework Stub.onTransact dispatches to it
    // virtually at runtime when the signature matches.
    public void disconnected(ComponentName name) throws RemoteException {
        String key = mComponentName == null ? null
                : mComponentName.flattenToString();
        mConnectedState.onDisconnected(key);
        try {
            mConn.getClass()
                    .getMethod("disconnected", ComponentName.class)
                    .invoke(mConn, mComponentName);
        } catch (Throwable ignored) {
            // Older IServiceConnection stubs may not implement it.
        }
    }

    /** Guest unbound this connection: allow a future connected again. */
    public void resetConnectedState() {
        mConnectedState.reset();
    }
}
