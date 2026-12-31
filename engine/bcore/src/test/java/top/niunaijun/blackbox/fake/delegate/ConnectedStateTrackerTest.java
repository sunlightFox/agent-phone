package top.niunaijun.blackbox.fake.delegate;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ConnectedStateTrackerTest {

    @Test
    public void duplicateConnectedDroppedUntilDisconnect() {
        ConnectedStateTracker tracker = new ConnectedStateTracker();
        assertTrue(tracker.onConnected("p/S", false));
        assertFalse(tracker.onConnected("p/S", false));
        tracker.onDisconnected("p/S");
        assertTrue(tracker.onConnected("p/S", false));
    }

    @Test
    public void componentsTrackedIndependently() {
        ConnectedStateTracker tracker = new ConnectedStateTracker();
        assertTrue(tracker.onConnected("p/A", false));
        assertTrue(tracker.onConnected("p/B", false));
        assertFalse(tracker.onConnected("p/A", false));
    }

    @Test
    public void deathAndResetRearm() {
        ConnectedStateTracker tracker = new ConnectedStateTracker();
        assertTrue(tracker.onConnected("p/S", false));
        assertTrue(tracker.onConnected("p/S", true));
        assertTrue(tracker.onConnected("p/S", false));
        assertFalse(tracker.onConnected("p/S", false));
        tracker.reset();
        assertTrue(tracker.onConnected("p/S", false));
    }

    @Test
    public void nullComponentAlwaysForwarded() {
        ConnectedStateTracker tracker = new ConnectedStateTracker();
        assertTrue(tracker.onConnected(null, false));
        assertTrue(tracker.onConnected(null, false));
        tracker.onDisconnected(null);
    }
}
