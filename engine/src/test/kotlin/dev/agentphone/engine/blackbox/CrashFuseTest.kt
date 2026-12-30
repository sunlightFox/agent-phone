package dev.agentphone.engine.blackbox

import org.junit.Assert.*
import org.junit.Test
import top.niunaijun.blackbox.core.system.CrashFuse
import top.niunaijun.blackbox.fake.service.WebViewFactoryProxy

class CrashFuseTest {
    private class FakeClock(var now: Long = 0) : CrashFuse.Clock { override fun nowMs() = now }
    private fun fuse(clock: FakeClock) = CrashFuse(clock, 60_000, 120_000, 3, 30_000, 120_000)
    private fun die(f: CrashFuse, key: CrashFuse.Key, c: FakeClock, life: Long = 1_000) {
        c.now += life
        f.onDeath(key, life, null)
    }

    @Test fun threeShortDeathsFuseEachMainProcessAcrossApps() {
        val c = FakeClock(); val f = fuse(c)
        listOf("com.example.a", "com.example.b", "com.example.c").forEach { pkg ->
            val key = CrashFuse.Key(pkg, pkg, 0)
            repeat(3) { die(f, key, c) }
            assertTrue(f.isOpen(key))
            assertFalse(f.beforeStart(key, false).allowed)
            assertTrue(f.beforeStart(key, true).allowed)
        }
    }

    @Test fun longLifeAndIntentionalStopsDoNotFuse() {
        val c = FakeClock(); val f = fuse(c)
        val long = CrashFuse.Key("com.example.long", "com.example.long", 0)
        die(f, long, c, 61_000); die(f, long, c, 61_000); die(f, long, c, 61_000)
        assertFalse(f.isOpen(long))
        val stopped = CrashFuse.Key("com.example.stop", "com.example.stop", 0)
        repeat(5) { c.now += 1_000; f.onDeath(stopped, 1_000, "user_close") }
        assertFalse(f.isOpen(stopped))
    }

    @Test fun cooldownHasHalfOpenProbeAndProbeDeathBacksOff() {
        val c = FakeClock(); val f = fuse(c)
        val key = CrashFuse.Key("com.example.probe", "com.example.probe", 0)
        repeat(3) { die(f, key, c) }
        c.now += 30_000
        assertTrue(f.beforeStart(key, false).probe)
        die(f, key, c)
        assertTrue(f.isOpen(key))
        assertEquals(60_000, f.beforeStart(key, false).cooldownRemainingMs)
        c.now += 60_000
        assertTrue(f.beforeStart(key, false).probe)
        c.now += 61_000
        f.onDeath(key, 61_000, null)
        assertFalse(f.isOpen(key))
    }

    @Test fun childProcessBudgetIsIndependentFromMainProcess() {
        val c = FakeClock(); val f = fuse(c)
        val main = CrashFuse.Key("com.example.same", "com.example.same", 0)
        val child = CrashFuse.Key("com.example.same", "com.example.same:renderer", 0)
        repeat(3) { die(f, child, c) }
        assertTrue(f.isOpen(child)); assertFalse(f.isOpen(main))
        assertTrue(f.beforeStart(main, false).allowed)
    }
    @Test fun manualProbeIsRateLimitedAgainstDaemonRestartLoop() {
        val c = FakeClock(); val f = fuse(c)
        val key = CrashFuse.Key("com.example.daemon", "com.example.daemon:daemon", 0)
        repeat(3) { die(f, key, c) }
        assertTrue(f.isOpen(key))
        // First manual probe allowed, immediate repeats blocked.
        assertTrue(f.beforeStart(key, true).allowed)
        die(f, key, c)
        repeat(20) {
            c.now += 100
            assertFalse(f.beforeStart(key, true).allowed)
            die(f, key, c, 100)
        }
        // After cooldown interval a manual probe is allowed again.
        c.now += 30_000
        assertTrue(f.beforeStart(key, true).allowed)
    }

    @Test fun providerInformationIsOnlyConsistentWhenForwardedValueMatches() {
        listOf("android.webkit", "vendor.webview", null).forEach { provider ->
            assertTrue(WebViewFactoryProxy.providerInfoConsistent(provider, provider))
            if (provider != null) assertFalse(WebViewFactoryProxy.providerInfoConsistent(provider, "other.provider"))
        }
    }
}
