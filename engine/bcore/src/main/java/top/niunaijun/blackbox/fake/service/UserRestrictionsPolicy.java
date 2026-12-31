package top.niunaijun.blackbox.fake.service;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * Local answers for user/application restriction queries.
 *
 * A guest runs under the host UID with a virtual user id, so forwarding
 * these queries to the real system service fails its "only system may
 * query other user/app" check and crashes the guest (observed with
 * Chrome's CrAsyncTask on final17/final18). The guest space has no
 * managed restrictions of its own, so the truthful answer is the same
 * one an unrestricted real user gets: an empty restrictions bundle and
 * no active user restriction. Nothing is fabricated beyond that: no
 * permission is granted and no host restriction state is exposed.
 */
public final class UserRestrictionsPolicy {
    public enum Answer {
        EMPTY_BUNDLE,
        FALSE,
        PASS_THROUGH
    }

    private static final Set<String> EMPTY_BUNDLE_METHODS =
            Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
                    "getApplicationRestrictions",
                    "getApplicationRestrictionsForUser",
                    "getUserRestrictions",
                    "getRestrictionsForUser",
                    "getUserRestrictionSources"
            )));

    private static final Set<String> FALSE_METHODS =
            Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
                    "hasUserRestriction",
                    "hasUserRestrictionForUser",
                    "hasBaseUserRestriction",
                    "hasUserRestrictionOnAnyUser"
            )));

    private UserRestrictionsPolicy() {
    }

    public static Answer answerFor(String methodName) {
        if (methodName == null) {
            return Answer.PASS_THROUGH;
        }
        if (EMPTY_BUNDLE_METHODS.contains(methodName)) {
            return Answer.EMPTY_BUNDLE;
        }
        if (FALSE_METHODS.contains(methodName)) {
            return Answer.FALSE;
        }
        return Answer.PASS_THROUGH;
    }
}
