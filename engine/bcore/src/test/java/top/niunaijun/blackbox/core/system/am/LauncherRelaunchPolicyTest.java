package top.niunaijun.blackbox.core.system.am;

import org.junit.Test;

import java.util.Collections;
import java.util.Set;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class LauncherRelaunchPolicyTest {
    @Test
    public void desktopRelaunchWithLauncherIntent() {
        assertTrue(LauncherRelaunchPolicy.isLauncherRelaunch(
                LauncherRelaunchPolicy.ACTION_MAIN,
                Set.of(LauncherRelaunchPolicy.CATEGORY_LAUNCHER),
                false, true));
        assertTrue(LauncherRelaunchPolicy.isLauncherRelaunch(
                LauncherRelaunchPolicy.ACTION_MAIN,
                Set.of(LauncherRelaunchPolicy.CATEGORY_INFO),
                false, true));
    }

    @Test
    public void exactRootRelaunchFromDesktop() {
        assertTrue(LauncherRelaunchPolicy.isLauncherRelaunch(
                null, null, true, true));
    }

    @Test
    public void guestInternalStartNeverShortcuts() {
        // No foreground lease: guest-internal starts keep normal
        // stacking semantics even for launcher-shaped intents.
        assertFalse(LauncherRelaunchPolicy.isLauncherRelaunch(
                LauncherRelaunchPolicy.ACTION_MAIN,
                Set.of(LauncherRelaunchPolicy.CATEGORY_LAUNCHER),
                true, false));
    }

    @Test
    public void nonLauncherDesktopIntentDoesNotShortcut() {
        assertFalse(LauncherRelaunchPolicy.isLauncherRelaunch(
                "android.intent.action.VIEW",
                Collections.emptySet(), false, true));
        assertFalse(LauncherRelaunchPolicy.isLauncherRelaunch(
                LauncherRelaunchPolicy.ACTION_MAIN,
                Collections.emptySet(), false, true));
    }
}
