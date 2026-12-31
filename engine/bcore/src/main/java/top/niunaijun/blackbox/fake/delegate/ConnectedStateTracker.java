package top.niunaijun.blackbox.fake.delegate;

import java.util.HashSet;
import java.util.Set;

/**
 * Tracks which components a single guest ServiceConnection is currently
 * connected to, so duplicate connected deliveries can be dropped.
 *
 * A guest that binds the same service twice with one connection expects
 * exactly one onServiceConnected (native system dedup). If a duplicate
 * delivery slips through anyway, forwarding it makes strict guests tear
 * the connection down as an error, killing the bound service. Dropping
 * duplicates until a disconnect/death/unbind re-arms the component keeps
 * native semantics regardless of how the duplicate arose.
 */
public final class ConnectedStateTracker {

    private final Set<String> connected = new HashSet<>();

    /** @return true if this connected event should be forwarded. */
    public synchronized boolean onConnected(String componentKey, boolean dead) {
        if (componentKey == null) return true;
        if (dead) {
            connected.remove(componentKey);
            return true;
        }
        return connected.add(componentKey);
    }

    public synchronized void onDisconnected(String componentKey) {
        if (componentKey != null) connected.remove(componentKey);
    }

    /** Guest unbound (or connection died): re-arm every component. */
    public synchronized void reset() {
        connected.clear();
    }
}
