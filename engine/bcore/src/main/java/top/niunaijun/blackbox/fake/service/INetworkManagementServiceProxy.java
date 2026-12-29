package top.niunaijun.blackbox.fake.service;

import android.os.IBinder;

import black.android.os.BRINetworkManagementServiceStub;

/** Guest-local proxy for the privileged network_management Binder service. */
public final class INetworkManagementServiceProxy extends NetworkPolicyServiceProxy {
    public static final String SERVICE_NAME = "network_management";

    public INetworkManagementServiceProxy() {
        super(SERVICE_NAME);
    }

    @Override
    protected Object asInterface(IBinder binder) {
        return BRINetworkManagementServiceStub.get().asInterface(binder);
    }
}
