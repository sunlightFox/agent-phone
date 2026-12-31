package top.niunaijun.blackbox.core.system.am;

import java.util.Collection;

/**
 * Pure decision for desktop-icon relaunch of a guest whose task is
 * already alive. Native launcher semantics bring the existing task to
 * the front and deliver the launch intent to the root/top activity;
 * they do not stack a fresh launcher-activity instance on top of the
 * existing stack. Stacking one inside the container leaves the guest
 * task behind the container desktop: the new instance forwards to the
 * existing singleTask activity, gets cleared, and nothing ever comes
 * to the foreground (HOME-then-reopen failure).
 */
public final class LauncherRelaunchPolicy {
    private LauncherRelaunchPolicy() {
    }

    public static final String ACTION_MAIN = "android.intent.action.MAIN";
    public static final String CATEGORY_LAUNCHER =
            "android.intent.category.LAUNCHER";
    public static final String CATEGORY_INFO = "android.intent.category.INFO";

    /**
     * @param hasForegroundLease true when the launch came through the
     *        container bridge for the default display (manual desktop
     *        open), as opposed to a guest-internal start or an
     *        offscreen agent open, which must never pull the task to
     *        the foreground.
     * @param rootIntentEquals true when the launch intent filter-equals
     *        the existing task's root intent (exact relaunch).
     */
    public static boolean isLauncherRelaunch(String action,
                                             Collection<String> categories,
                                             boolean rootIntentEquals,
                                             boolean hasForegroundLease) {
        if (!hasForegroundLease) return false;
        if (rootIntentEquals) return true;
        if (!ACTION_MAIN.equals(action) || categories == null) return false;
        return categories.contains(CATEGORY_LAUNCHER)
                || categories.contains(CATEGORY_INFO);
    }
}
