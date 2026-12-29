package dev.agentphone.engine

import org.junit.Assert.assertEquals
import org.junit.Test

class PackageDigestsTest {
    @Test
    fun formatsHexAsUnsignedLowercaseAndRetainsLeadingZeroes() {
        assertEquals("00010a7f80ff", PackageDigests.hex(byteArrayOf(0, 1, 10, 127, -128, -1)))
    }

    @Test
    fun formatsSha256As64LowercaseHexDigits() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            PackageDigests.sha256("abc".toByteArray(Charsets.UTF_8)),
        )
    }
}
