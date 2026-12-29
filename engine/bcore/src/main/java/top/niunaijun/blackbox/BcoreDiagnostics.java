package top.niunaijun.blackbox;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/** Small, dependency-free diagnostics helpers shared by the host and engine bridge. */
public final class BcoreDiagnostics {
    private static final int MAX_DEPTH = 12;
    private static final int MAX_LENGTH = 2048;

    private BcoreDiagnostics() {
    }

    /** Formats a bounded cause chain while retaining the exception class at every level. */
    public static String causeChain(Throwable error) {
        if (error == null) return "unknown";
        StringBuilder result = new StringBuilder();
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
        Throwable current = error;
        int depth = 0;
        while (current != null && depth++ < MAX_DEPTH && seen.add(current)) {
            if (result.length() > 0) result.append(" -> ");
            result.append(current.getClass().getName()).append(": ");
            String message = current.getMessage();
            result.append(message == null || message.length() == 0 ? "<no message>" : message);
            current = current.getCause();
        }
        if (current != null) result.append(" -> …");
        if (result.length() > MAX_LENGTH) {
            result.setLength(MAX_LENGTH - 1);
            result.append('…');
        }
        return result.toString();
    }
}
