package top.niunaijun.blackbox.utils.provider;

import android.content.Context;
import android.net.Uri;
import android.os.Bundle;
import android.os.Parcelable;

import java.io.Serializable;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.utils.compat.ContentProviderCompat;


public class ProviderCall {
    public static Bundle callSafely(String authority, String methodName, String arg, Bundle bundle) {
        try {
            return call(authority, BlackBoxCore.getContext(), methodName, arg, bundle, 5);
        } catch (IllegalAccessException e) {
            e.printStackTrace();
        }
        return null;
    }

    /**
     * Provider call into a guest stub process (init_process). The receiver
     * enforces the presented AttributionSource against its own view of the
     * calling uid: the real host uid before guest bindApplication installs
     * calling-uid virtualization, the guest virtual uid afterwards (HOME
     * reopen of a live orphan). Present the host identity first; on an
     * attribution mismatch retry presenting the identity the receiver
     * expects, parsed from its rejection. See AttributionRetryPolicy.
     */
    public static Bundle callToGuest(String authority, String method, String arg,
            Bundle bundle, int guestVirtualUid, String guestPackage) {
        Context context = BlackBoxCore.getContext();
        try {
            return call(authority, context, method, arg, bundle, 5);
        } catch (Throwable first) {
            if (!AttributionRetryPolicy.isAttributionMismatch(first)) {
                top.niunaijun.blackbox.EngineDiag.log("ams",
                        "stage=provider_call_guest_failed authority=" + authority
                                + " method=" + method, first);
                return null;
            }
            int retryUid = AttributionRetryPolicy.retryUid(first, guestVirtualUid);
            String retryPackage = retryUid == BlackBoxCore.getHostUid()
                    ? BlackBoxCore.getHostPkg() : guestPackage;
            top.niunaijun.blackbox.EngineDiag.log("ams",
                    "stage=provider_call_attribution_retry authority=" + authority
                            + " method=" + method + " retryUid=" + retryUid
                            + " retryPackage=" + retryPackage
                            + " cause=" + first);
            Context attributed = attributionContext(context, retryUid, retryPackage);
            try {
                Uri uri = Uri.parse("content://" + authority);
                return ContentProviderCompat.call(attributed, uri, method, arg, bundle, 5);
            } catch (Throwable second) {
                top.niunaijun.blackbox.EngineDiag.log("ams",
                        "stage=provider_call_attribution_retry_failed authority=" + authority
                                + " method=" + method, second);
                return null;
            }
        }
    }

    /** A context copy presenting the given attribution identity. The shared
     * host context is never mutated. */
    private static Context attributionContext(Context base, int uid, String packageName) {
        try {
            java.lang.reflect.Method create = base.getClass()
                    .getMethod("createAttributionContext", String.class);
            Context attributed = (Context) create.invoke(base, "guest-provider-call");
            Object source = attributed.getClass().getMethod("getAttributionSource")
                    .invoke(attributed);
            top.niunaijun.blackbox.utils.AttributionSourceFixer.fix(source, uid, packageName);
            return attributed;
        } catch (Throwable ignored) {
            return base;
        }
    }

    public static Bundle call(String authority, Context context, String method, String arg, Bundle bundle, int retryCount) throws IllegalAccessException {
        // Provider calls validate the context attribution source against
        // the calling (host) uid; a guest source uid is rejected.
        top.niunaijun.blackbox.utils.AttributionSourceUtils
                .fixContextAttributionSource(context);
        Uri uri = Uri.parse("content://" + authority);
        return ContentProviderCompat.call(context, uri, method, arg, bundle, retryCount);
    }

    public static final class Builder {

        private Context context;

        private Bundle bundle = new Bundle();

        private String method;
        private String auth;
        private String arg;
        private int retryCount = 5;

        public Builder(Context context, String auth) {
            this.context = context;
            this.auth = auth;
        }

        public Builder methodName(String name) {
            this.method = name;
            return this;
        }

        public Builder arg(String arg) {
            this.arg = arg;
            return this;
        }

        public Builder addArg(String key, Object value) {
            if (value != null) {
                if (value instanceof Boolean) {
                    bundle.putBoolean(key, (Boolean) value);
                } else if (value instanceof Integer) {
                    bundle.putInt(key, (Integer) value);
                } else if (value instanceof String) {
                    bundle.putString(key, (String) value);
                } else if (value instanceof Serializable) {
                    bundle.putSerializable(key, (Serializable) value);
                } else if (value instanceof Bundle) {
                    bundle.putBundle(key, (Bundle) value);
                } else if (value instanceof Parcelable) {
                    bundle.putParcelable(key, (Parcelable) value);
                } else if (value instanceof int[]) {
                    bundle.putIntArray(key, (int[]) value);
                } else {
                    throw new IllegalArgumentException("Unknown type " + value.getClass() + " in Bundle.");
                }
            }
            return this;
        }

        public Builder retry(int retryCount) {
            this.retryCount = retryCount;
            return this;
        }

        public Bundle call() throws IllegalAccessException {
            return ProviderCall.call(auth, context, method, arg, bundle, retryCount);
        }

        public Bundle callSafely() {
            try {
                return call();
            } catch (IllegalAccessException e) {
                e.printStackTrace();
            }
            return null;
        }
    }
}
