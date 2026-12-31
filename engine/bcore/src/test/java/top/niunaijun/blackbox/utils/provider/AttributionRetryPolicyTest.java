package top.niunaijun.blackbox.utils.provider;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class AttributionRetryPolicyTest {

    @Test
    public void parsesReceiverViewFromMismatch() {
        SecurityException error = new SecurityException(
                "Calling uid: 10001 doesn't match source uid: 10204");
        assertTrue(AttributionRetryPolicy.isAttributionMismatch(error));
        assertEquals(10001, AttributionRetryPolicy.expectedCallingUid(error));
        assertEquals(10001, AttributionRetryPolicy.retryUid(error, 10001));
    }

    @Test
    public void orphanWithStaleCallingUidRetriesWithReceiverView() {
        // Guest was first launched by another guest; its view differs from
        // both the host uid and this launch's virtual uid.
        SecurityException error = new SecurityException(
                "Calling uid: 10007 doesn't match source uid: 10204");
        assertEquals(10007, AttributionRetryPolicy.retryUid(error, 10001));
    }

    @Test
    public void unparsableMismatchFallsBackToGuestVirtualUid() {
        assertEquals(10001, AttributionRetryPolicy.retryUid(
                new SecurityException("doesn't match"), 10001));
        assertEquals(-1, AttributionRetryPolicy.expectedCallingUid(null));
        assertFalse(AttributionRetryPolicy.isAttributionMismatch(
                new SecurityException("Unknown calling package")));
    }
}
