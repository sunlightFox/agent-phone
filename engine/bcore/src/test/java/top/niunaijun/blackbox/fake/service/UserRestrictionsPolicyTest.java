package top.niunaijun.blackbox.fake.service;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class UserRestrictionsPolicyTest {
    @Test
    public void applicationRestrictionsAnsweredLocally() {
        assertEquals(UserRestrictionsPolicy.Answer.EMPTY_BUNDLE,
                UserRestrictionsPolicy.answerFor("getApplicationRestrictions"));
        assertEquals(UserRestrictionsPolicy.Answer.EMPTY_BUNDLE,
                UserRestrictionsPolicy.answerFor("getApplicationRestrictionsForUser"));
        assertEquals(UserRestrictionsPolicy.Answer.EMPTY_BUNDLE,
                UserRestrictionsPolicy.answerFor("getUserRestrictions"));
    }

    @Test
    public void userRestrictionChecksAreFalse() {
        assertEquals(UserRestrictionsPolicy.Answer.FALSE,
                UserRestrictionsPolicy.answerFor("hasUserRestriction"));
        assertEquals(UserRestrictionsPolicy.Answer.FALSE,
                UserRestrictionsPolicy.answerFor("hasBaseUserRestriction"));
    }

    @Test
    public void unrelatedMethodsPassThrough() {
        assertEquals(UserRestrictionsPolicy.Answer.PASS_THROUGH,
                UserRestrictionsPolicy.answerFor("getUsers"));
        assertEquals(UserRestrictionsPolicy.Answer.PASS_THROUGH,
                UserRestrictionsPolicy.answerFor(null));
    }
}
