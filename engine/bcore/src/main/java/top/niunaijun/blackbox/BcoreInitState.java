package top.niunaijun.blackbox;

/**
 * Process-local initialization bookkeeping. Each phase permits one retry, never an
 * unbounded loop. The class contains no Android references so its semantics are JVM-testable.
 */
public final class BcoreInitState {
    private static final int MAX_ATTEMPTS = 2;

    private int attachAttempts;
    private int createAttempts;
    private boolean attached;
    private boolean created;

    public synchronized boolean beginAttachAttempt() {
        if (attached || attachAttempts >= MAX_ATTEMPTS) return false;
        attachAttempts++;
        return true;
    }

    public synchronized boolean beginCreateAttempt() {
        if (created || createAttempts >= MAX_ATTEMPTS) return false;
        createAttempts++;
        return true;
    }

    public synchronized void markAttached() {
        attached = true;
    }

    public synchronized void markCreated() {
        attached = true;
        created = true;
    }

    public synchronized boolean isAttached() {
        return attached;
    }

    public synchronized boolean isCreated() {
        return created;
    }

    public synchronized boolean canRetryAttach() {
        return !attached && attachAttempts < MAX_ATTEMPTS;
    }

    public synchronized boolean canRetryCreate() {
        return !created && createAttempts < MAX_ATTEMPTS;
    }

    public synchronized int attachAttempts() {
        return attachAttempts;
    }

    public synchronized int createAttempts() {
        return createAttempts;
    }
}
