package top.niunaijun.blackbox.fake.service;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

public class StubIntentIdentityTest {

    private static String action(int userId, String pkg, String name,
                                 String process) {
        return StubIntentIdentity.stubAction(userId, pkg, name, process,
                null, null, null, null);
    }

    @Test
    public void sameGuestServiceSameActionForSystemDedup() {
        // A guest binding the same service twice with one connection
        // must present an identical stub intent both times.
        assertEquals(action(0, "com.example.guest", ".ChildService",
                        "com.example.guest:child0"),
                action(0, "com.example.guest", ".ChildService",
                        "com.example.guest:child0"));
    }

    @Test
    public void differentServiceProcessOrUserDifferentAction() {
        String base = action(0, "com.example.guest", ".ChildService",
                "com.example.guest:child0");
        assertNotEquals(base, action(0, "com.example.guest", ".OtherService",
                "com.example.guest:child0"));
        assertNotEquals(base, action(0, "com.example.guest", ".ChildService",
                "com.example.guest:child1"));
        assertNotEquals(base, action(1, "com.example.guest", ".ChildService",
                "com.example.guest:child0"));
        assertNotEquals(base, action(0, "com.example.other", ".ChildService",
                "com.example.guest:child0"));
    }

    @Test
    public void targetIntentIdentityFieldsMatter() {
        String base = StubIntentIdentity.stubAction(0, "p", "S", "p:c",
                "act", null, null, null);
        assertNotEquals(base, StubIntentIdentity.stubAction(0, "p", "S",
                "p:c", "other", null, null, null));
        assertNotEquals(base, StubIntentIdentity.stubAction(0, "p", "S",
                "p:c", "act", "content://x", null, null));
        assertNotEquals(base, StubIntentIdentity.stubAction(0, "p", "S",
                "p:c", "act", null, "text/plain", null));
    }

    @Test
    public void categoryOrderDoesNotMatter() {
        assertEquals(
                StubIntentIdentity.stubAction(0, "p", "S", "p:c", null,
                        null, null, Arrays.asList("b", "a")),
                StubIntentIdentity.stubAction(0, "p", "S", "p:c", null,
                        null, null, Arrays.asList("a", "b")));
        assertNotEquals(
                StubIntentIdentity.stubAction(0, "p", "S", "p:c", null,
                        null, null, Collections.singletonList("a")),
                StubIntentIdentity.stubAction(0, "p", "S", "p:c", null,
                        null, null, null));
    }

    @Test
    public void fieldBoundariesCannotCollide() {
        assertNotEquals(action(0, "ab", "c", "p"),
                action(0, "a", "bc", "p"));
        assertNotEquals(action(0, null, "c", "p"),
                action(0, "", "c", "p"));
    }
}
