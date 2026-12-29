package top.niunaijun.blackbox.fake.service;

import top.niunaijun.blackbox.fake.hook.ClassInvocationStub;

/**
 * Safe placeholder for WebViewFactory. It intentionally has no fallback
 * package/class values. The platform provider and its version must stay a
 * single, real source of truth. A provider failure is allowed to reach the
 * guest's own WebView fallback path.
 */
public final class WebViewFactoryProxy extends ClassInvocationStub {
    public static final String TAG = "WebViewFactoryProxy";
    /** Generic consistency check used by integration tests before forwarding. */
    public static boolean providerInfoConsistent(String selectedPackage, String reportedPackage) {
        return selectedPackage == null ? reportedPackage == null : selectedPackage.equals(reportedPackage);
    }
    @Override protected Object getWho() { return null; }
    @Override protected void inject(Object baseInvocation, Object proxyInvocation) { }
    @Override public boolean isBadEnv() { return false; }
}
