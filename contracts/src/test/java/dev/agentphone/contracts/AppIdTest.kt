package dev.agentphone.contracts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class AppIdTest {
    @Test
    fun preservesStableIdAndValueEquality() {
        assertEquals(1, CONTRACT_VERSION)
        val raw = "guest.app_2-test"
        assertEquals(raw, AppId(raw).toString())
        assertEquals(AppId(raw), AppId(raw))
    }

    @Test
    fun rejectsEmptyAndNonCanonicalIds() {
        for (raw in listOf("", " ", "Guest", "中文", "x/y", "a:b", "a b", "id\n")) {
            assertThrows(IllegalArgumentException::class.java) { AppId(raw) }
        }
    }
}
