package top.niunaijun.blackbox.fake.delegate;

import android.app.IServiceConnection;
import android.content.ComponentName;
import android.os.IBinder;
import android.os.RemoteException;

import java.util.HashMap;
import java.util.Map;

import black.android.app.BRIServiceConnectionO;
import top.niunaijun.blackbox.EngineDiag;
import top.niunaijun.blackbox.fake.service.ExternalBinderIdentity;
import top.niunaijun.blackbox.utils.compat.BuildCompat;

/**
 * Connection wrapper for binds that pass through to a real external
 * service. The delivered service binder is wrapped with
 * {@link ExternalBinderIdentity} before the guest sees it, so broker
 * transactions after bind present the host package that matches the
 * calling uid instead of the guest package the broker would reject
 * as unknown. One wrapper per guest connection, cached, so system
 * bind deduplication and unbind identity stay stable.
 */
public class ExternalServiceConnectionDelegate extends IServiceConnection.Stub {
    private static final Map<IBinder, ExternalServiceConnectionDelegate> sDelegates =
            new HashMap<>();
    private final IServiceConnection mConn;
    private final String mGuestPkg;
    private final String mHostPkg;

    private ExternalServiceConnectionDelegate(IServiceConnection conn,
                                              String guestPkg, String hostPkg) {
        mConn = conn;
        mGuestPkg = guestPkg;
        mHostPkg = hostPkg;
    }

    public static ExternalServiceConnectionDelegate getDelegate(IBinder binder) {
        synchronized (sDelegates) {
            return sDelegates.get(binder);
        }
    }

    public static IServiceConnection createProxy(IServiceConnection base,
                                                 String guestPkg, String hostPkg) {
        if (base instanceof ExternalServiceConnectionDelegate) return base;
        final IBinder binder = base.asBinder();
        synchronized (sDelegates) {
            ExternalServiceConnectionDelegate delegate = sDelegates.get(binder);
            if (delegate == null) {
                delegate = new ExternalServiceConnectionDelegate(
                        base, guestPkg, hostPkg);
                sDelegates.put(binder, delegate);
                try {
                    binder.linkToDeath(() -> {
                        synchronized (sDelegates) {
                            sDelegates.remove(binder);
                        }
                    }, 0);
                } catch (RemoteException ignored) {
                }
            }
            return delegate;
        }
    }

    @Override
    public void connected(ComponentName name, IBinder service)
            throws RemoteException {
        connected(name, service, false);
    }

    public void connected(ComponentName name, IBinder service, boolean dead)
            throws RemoteException {
        IBinder wrapped = ExternalBinderIdentity.wrapExternal(
                service, mGuestPkg, mHostPkg);
        EngineDiag.log("compat", "stage=external_connected component=" + name
                + " wrapped=" + (wrapped != service) + " dead=" + dead);
        if (BuildCompat.isOreo()) {
            BRIServiceConnectionO.get(mConn).connected(name, wrapped, dead);
        } else {
            mConn.connected(name, wrapped);
        }
    }

    // No @Override: the compile-time IServiceConnection stub lacks this
    // method, but the framework Stub.onTransact dispatches to it
    // virtually at runtime when the signature matches.
    public void disconnected(ComponentName name) throws RemoteException {
        try {
            mConn.getClass()
                    .getMethod("disconnected", ComponentName.class)
                    .invoke(mConn, name);
        } catch (Throwable ignored) {
            // Older IServiceConnection stubs may not implement it.
        }
    }
}
