package top.niunaijun.blackbox.fake.service.base;

import java.lang.reflect.Method;

import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.utils.MethodParameterUtils;

public class PkgMethodProxy extends MethodHook {

	String mName;

	public PkgMethodProxy(String name) {
		mName = name;
	}

	@Override
	protected String getMethodName() {
		return mName;
	}

	@Override
	protected Object hook(Object who, Method method, Object[] args) throws Throwable {
		MethodParameterUtils.replaceFirstAppPkg(args);
		try {
			return method.invoke(who, args);
		} catch (java.lang.reflect.InvocationTargetException e) {
			// Surface the platform exception (e.g. SecurityException) as a
			// native caller would see it, not a reflection wrapper.
			throw e.getCause() != null ? e.getCause() : e;
		}
	}
}
