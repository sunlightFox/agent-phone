package top.niunaijun.blackbox.fake.service;

import top.niunaijun.blackbox.fake.hook.ClassInvocationStub;

/**
 * Safe placeholder for the system WebView update service. Provider package,
 * version, valid-package list, and multi-process mode are never invented here.
 * This remains inert until an integration explicitly supplies the real system
 * binder to ClassInvocationStub.
 */
public final class IWebViewUpdateServiceProxy extends ClassInvocationStub {
    public static final String TAG = "IWebViewUpdateServiceProxy";
    @Override protected Object getWho() { return null; }
    @Override protected void inject(Object baseInvocation, Object proxyInvocation) { }
    @Override public boolean isBadEnv() { return false; }
}
