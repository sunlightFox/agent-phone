package top.niunaijun.blackbox;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** AK-1 S0: cold-start segment line format (cross-process pairing). */
public class ColdStartProbeTest {

    @Test
    public void spanLineCarriesBoottimePackageSegmentAndMs() {
        String line = ColdStartProbe.formatLine(123456L, "com.example.guest",
                "bind_pm_query", 37L, 4242, "providers=12 process=com.example.guest");
        assertEquals("t=123456 pkg=com.example.guest seg=bind_pm_query tax=eliminable ms=37 pid=4242"
                + " providers=12 process=com.example.guest", line);
    }

    @Test
    public void markLineOmitsMsAndToleratesNulls() {
        String line = ColdStartProbe.formatLine(99L, null, "bridge_launch_entry",
                -1L, 7, null);
        assertEquals("t=99 pkg=- seg=bridge_launch_entry tax=unmeasured pid=7", line);
        assertTrue(ColdStartProbe.formatLine(1L, "p", "s", 0L, 1, "")
                .contains("ms=0"));
    }

    @Test
    public void taxLedgerClassesCoverEliminableStructuralGuestOwnUnmeasured() {
        assertEquals("eliminable", ColdStartProbe.taxClass("pm_generate"));
        assertEquals("eliminable", ColdStartProbe.taxClass("hook_init"));
        assertEquals("structural", ColdStartProbe.taxClass("process_pullup"));
        assertEquals("guest_own", ColdStartProbe.taxClass("bind_app_oncreate"));
        assertEquals("guest_own", ColdStartProbe.taxClass("bind_providers"));
        assertEquals("unmeasured", ColdStartProbe.taxClass("bind_total"));
        assertEquals("unmeasured", ColdStartProbe.taxClass(null));
    }
}
