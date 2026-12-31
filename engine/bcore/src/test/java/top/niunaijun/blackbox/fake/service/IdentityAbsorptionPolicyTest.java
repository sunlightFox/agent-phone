package top.niunaijun.blackbox.fake.service;

import org.junit.Test;

import java.lang.reflect.InvocationTargetException;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class IdentityAbsorptionPolicyTest {

    @Test
    public void rewritesOnlyExactGuestPackage() {
        Object[] args = {"com.example.guest", "tag", "com.other.app", null, 7};
        int n = IdentityAbsorptionPolicy.rewriteGuestPackage(
                args, "com.example.guest", "dev.agentphone");
        assertEquals(1, n);
        assertEquals("dev.agentphone", args[0]);
        assertEquals("tag", args[1]);
        assertEquals("com.other.app", args[2]);
        assertNull(args[3]);
        assertEquals(7, args[4]);
    }

    @Test
    public void packageRewriteNoOpsOnMissingIdentity() {
        assertEquals(0, IdentityAbsorptionPolicy.rewriteGuestPackage(
                null, "com.example.guest", "dev.agentphone"));
        assertEquals(0, IdentityAbsorptionPolicy.rewriteGuestPackage(
                new Object[]{"com.example.guest"}, null, "dev.agentphone"));
        assertEquals(0, IdentityAbsorptionPolicy.rewriteGuestPackage(
                new Object[]{"dev.agentphone"}, "dev.agentphone", "dev.agentphone"));
    }

    @Test
    public void rewritesGuestUidAndAppIdOnly() {
        Object[] args = {10123, 123, 0, 10124, "x"};
        int n = IdentityAbsorptionPolicy.rewriteGuestUid(args, 10123, 123, 10456);
        assertEquals(2, n);
        assertEquals(10456, args[0]);
        assertEquals(10456, args[1]);
        assertEquals(0, args[2]);
        assertEquals(10124, args[3]);
    }

    @Test
    public void uidRewriteIgnoresNonPositiveGuestIdentity() {
        Object[] args = {-1, 0};
        assertEquals(0, IdentityAbsorptionPolicy.rewriteGuestUid(args, -1, 0, 10456));
        assertEquals(-1, args[0]);
        assertEquals(0, args[1]);
    }

    @Test
    public void notificationUidMethodsAreNamedOnly() {
        assertTrue(IdentityAbsorptionPolicy.isNotificationUidMethod("areNotificationsEnabled"));
        assertTrue(IdentityAbsorptionPolicy.isNotificationUidMethod("canUseFullScreenIntent"));
        assertFalse(IdentityAbsorptionPolicy.isNotificationUidMethod("enqueueNotificationWithTag"));
        assertFalse(IdentityAbsorptionPolicy.isNotificationUidMethod("cancelNotificationWithTag"));
        assertFalse(IdentityAbsorptionPolicy.isNotificationUidMethod(null));
    }

    @Test
    public void safeDefaultIsOrdinaryFailureNeverFabricatedSuccess() {
        assertEquals(false, IdentityAbsorptionPolicy.safeDefault(boolean.class));
        assertEquals(0, IdentityAbsorptionPolicy.safeDefault(int.class));
        assertEquals(0L, IdentityAbsorptionPolicy.safeDefault(long.class));
        assertNull(IdentityAbsorptionPolicy.safeDefault(String.class));
        assertNull(IdentityAbsorptionPolicy.safeDefault(void.class));
        Object list = IdentityAbsorptionPolicy.safeDefault(List.class);
        assertTrue(list instanceof List);
        assertTrue(((List<?>) list).isEmpty());
    }

    @Test
    public void unwrapFindsSecurityException() {
        SecurityException se = new SecurityException("uid mismatch");
        Throwable wrapped = new InvocationTargetException(
                new InvocationTargetException(se));
        assertSame(se, IdentityAbsorptionPolicy.unwrap(wrapped));
        assertSame(se, IdentityAbsorptionPolicy.unwrap(se));
    }
}
