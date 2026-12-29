package dev.agentphone.contracts

import org.junit.Assert.assertEquals
import org.junit.Test

class BuiltInAppIdsTest {
    @Test fun dshUsesThePersistedIdentity() {
        assertEquals(AppId("builtin.dsh"), BuiltInAppIds.DSH)
    }
}
