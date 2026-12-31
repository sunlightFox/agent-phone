package top.niunaijun.blackbox.utils.provider;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure decision logic for provider calls into a guest stub process.
 *
 * The receiver unparcels the caller's AttributionSource and enforces it
 * against Binder.getCallingUid() as the receiver sees it. Before the guest
 * bindApplication installs the calling-uid virtualization that view is the
 * real host uid; afterwards it is the guest's virtual calling uid. A source
 * presenting the other identity is rejected with
 * "Calling uid: X doesn't match source uid: Y", where X is exactly the
 * identity the receiver expects. Retrying with X (falling back to the
 * guest virtual uid when the message cannot be parsed) converges in both
 * states and for orphans whose recorded calling uid predates this launch.
 */
public final class AttributionRetryPolicy {

    private static final Pattern MISMATCH =
            Pattern.compile("Calling uid: (-?\\d+) doesn't match source uid: (-?\\d+)");

    private AttributionRetryPolicy() {
    }

    public static boolean isAttributionMismatch(Throwable error) {
        return error != null && error.getMessage() != null
                && MISMATCH.matcher(error.getMessage()).find();
    }

    /** Uid the receiver expects, parsed from the mismatch, or -1. */
    public static int expectedCallingUid(Throwable error) {
        if (error == null || error.getMessage() == null) return -1;
        Matcher matcher = MISMATCH.matcher(error.getMessage());
        if (!matcher.find()) return -1;
        try {
            return Integer.parseInt(matcher.group(1));
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    /**
     * Identity to present on the retry: the receiver's own view when known,
     * otherwise the guest virtual uid.
     */
    public static int retryUid(Throwable error, int guestVirtualUid) {
        int expected = expectedCallingUid(error);
        return expected > 0 ? expected : guestVirtualUid;
    }
}
