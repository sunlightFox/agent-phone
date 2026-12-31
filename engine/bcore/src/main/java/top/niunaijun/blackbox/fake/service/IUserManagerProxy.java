package top.niunaijun.blackbox.fake.service;

import android.content.Context;
import android.os.Bundle;

import java.lang.reflect.Method;
import java.util.ArrayList;

import black.android.content.pm.BRUserInfo;
import black.android.os.BRIUserManagerStub;
import black.android.os.BRServiceManager;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;
import top.niunaijun.blackbox.fake.hook.ProxyMethods;
import top.niunaijun.blackbox.utils.Slog;


public class IUserManagerProxy extends BinderInvocationStub {
    public IUserManagerProxy() {
        super(BRServiceManager.get().getService(Context.USER_SERVICE));
    }

    @Override
    protected Object getWho() {
        return BRIUserManagerStub.get().asInterface(BRServiceManager.get().getService(Context.USER_SERVICE));
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService(Context.USER_SERVICE);
    }

    @Override
    protected Class<?> fallbackInterface() {
        try {
            return Class.forName("android.os.IUserManager");
        } catch (Throwable ignored) {
            return null;
        }
    }

    // The guest user is unlocked by definition inside the container;
    // framework provider acquisition checks this and NPEs when the
    // manager itself is null in an isolated process.
    @ProxyMethods({"isUserUnlocked", "isUserRunning", "isUserUnlockingOrUnlocked",
            "isUserUnlockedForUser"})
    public static class UserUnlocked extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return true;
        }
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    /**
     * Unhooked user queries (getUserInfo/isUserUnlocked/getProfileIds for
     * the virtual userId, ...) can fail the platform's
     * INTERACT_ACROSS_USERS / other-user check under the host UID.
     * Absorb that SecurityException as the ordinary failure value
     * (false/0/empty list/null) instead of crashing the guest; no user
     * state is fabricated and restriction queries stay local below.
     */
    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        try {
            return super.invoke(proxy, method, args);
        } catch (Throwable e) {
            Throwable cause = IdentityAbsorptionPolicy.unwrap(e);
            if (cause instanceof SecurityException) {
                Slog.w("IUserManagerProxy",
                        "Absorbed UserManager SecurityException " + method.getName(),
                        (SecurityException) cause);
                return IdentityAbsorptionPolicy.safeDefault(method.getReturnType());
            }
            throw cause;
        }
    }

    // Restriction queries are answered locally: forwarding them fails the
    // system service's other-user/app check under the host UID and crashes
    // guests. Empty bundle / false is the unrestricted-user answer.
    @ProxyMethods({"getApplicationRestrictions", "getApplicationRestrictionsForUser",
            "getUserRestrictions", "getRestrictionsForUser", "getUserRestrictionSources"})
    public static class EmptyRestrictions extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return new Bundle();
        }
    }

    @ProxyMethods({"hasUserRestriction", "hasUserRestrictionForUser",
            "hasBaseUserRestriction", "hasUserRestrictionOnAnyUser"})
    public static class NoUserRestriction extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return false;
        }
    }

    @ProxyMethod("getProfileParent")
    public static class GetProfileParent extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Object blackBox = BRUserInfo.get()._new(BActivityThread.getUserId(), "BlackBox", BRUserInfo.get().FLAG_PRIMARY());
            return blackBox;
        }
    }

    @ProxyMethod("getUsers")
    public static class getUsers extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return new ArrayList<>();
        }
    }
}
