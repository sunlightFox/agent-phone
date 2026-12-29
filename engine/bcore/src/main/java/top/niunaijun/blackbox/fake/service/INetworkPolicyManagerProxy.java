package top.niunaijun.blackbox.fake.service;

import android.os.IBinder;

import black.android.net.BRINetworkPolicyManagerStub;

/** Guest-local proxy for the privileged netpolicy Binder service. */
public final class INetworkPolicyManagerProxy extends NetworkPolicyServiceProxy {
    public static final String SERVICE_NAME = "netpolicy";

    public INetworkPolicyManagerProxy() {
        super(SERVICE_NAME);
    }

    @Override
    protected Object asInterface(IBinder binder) {
        return BRINetworkPolicyManagerStub.get().asInterface(binder);
    }
}
