package dev.agentphone.offscreen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.file.Files

class GuestTakeoverSignalTest {
    @Test fun signalIsScopedToAppAndLeaseEpoch() {
        val directory = Files.createTempDirectory("takeover-signal").toFile()
        try {
            GuestTakeoverSignal.record(directory, "guest.app", 7, 1234)
            assertEquals(1234L, GuestTakeoverSignal.read(directory, "guest.app", 7))
            assertNull(GuestTakeoverSignal.read(directory, "guest.app", 8))
            assertNull(GuestTakeoverSignal.read(directory, "other.app", 7))
        } finally {
            directory.listFiles()?.forEach { it.delete() }
            directory.delete()
        }
    }
}
