package top.niunaijun.blackbox.fake.service;

import top.niunaijun.blackbox.fake.hook.ClassInvocationStub;

/**
 * Deliberately inert. WebView data-directory isolation is performed once by
 * BActivityThread before the first WebView is created. A constructor hook
 * cannot replace a Java constructor and the former implementation recursively
 * constructed a second WebView while swallowing provider failures.
 *
 * This class remains as a safe compatibility slot for an integration that may
 * choose to mount it later. With no base service and no hooks, a mounted proxy
 * cannot fabricate a provider, mutate settings, or turn an initialization
 * exception into a blank view.
 */
public final class WebViewProxy extends ClassInvocationStub {
    public static final String TAG = "WebViewProxy";
    @Override protected Object getWho() { return null; }
    @Override protected void inject(Object baseInvocation, Object proxyInvocation) { }
    @Override public boolean isBadEnv() { return false; }
}
