package top.niunaijun.blackbox.utils;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class AttributionSourceFixerTest {

    // Mirrors android.content.AttributionSourceState layout.
    static class FakeState {
        int uid;
        String packageName;
        FakeState next;
        FakeState(int uid, String pkg) { this.uid = uid; this.packageName = pkg; }
    }

    // Mirrors android.content.AttributionSource layout.
    static class FakeSource {
        FakeState mAttributionSourceState;
        FakeSource(FakeState state) { this.mAttributionSourceState = state; }
    }

    @Test
    public void rewritesGuestSourceUidToHost() {
        // ams_-5 shape: calling uid is the host, source uid is the guest's.
        FakeSource source = new FakeSource(new FakeState(10203, "com.example.guest"));
        assertTrue(AttributionSourceFixer.fix(source, 10001, "dev.agentphone"));
        assertEquals(10001, source.mAttributionSourceState.uid);
        assertEquals("dev.agentphone", source.mAttributionSourceState.packageName);
    }

    @Test
    public void rewritesWholeNextChain() {
        FakeState tail = new FakeState(10203, "com.example.guest");
        FakeState head = new FakeState(10204, "com.example.other");
        head.next = tail;
        FakeSource source = new FakeSource(head);
        assertTrue(AttributionSourceFixer.fix(source, 10001, "dev.agentphone"));
        assertEquals(10001, head.uid);
        assertEquals(10001, tail.uid);
        assertEquals("dev.agentphone", tail.packageName);
    }

    @Test
    public void alreadyHostIdentityIsUnchanged() {
        FakeSource source = new FakeSource(new FakeState(10001, "dev.agentphone"));
        assertFalse(AttributionSourceFixer.fix(source, 10001, "dev.agentphone"));
    }

    @Test
    public void nullAndForeignObjectsAreSafe() {
        assertFalse(AttributionSourceFixer.fix(null, 10001, "dev.agentphone"));
        assertFalse(AttributionSourceFixer.fix(new Object(), 10001, "dev.agentphone"));
        assertFalse(AttributionSourceFixer.fix(new FakeSource(null), 10001, null));
    }
}
