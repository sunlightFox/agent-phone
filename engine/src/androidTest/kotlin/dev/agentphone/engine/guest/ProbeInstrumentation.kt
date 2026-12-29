package dev.agentphone.engine.guest

import android.app.Instrumentation
import android.os.Bundle
import android.util.Log
import org.junit.runner.JUnitCore

/** Minimal platform instrumentation entry point for this unrun device probe. */
class ProbeInstrumentation : Instrumentation() {
    override fun onStart() {
        super.onStart()
        current = this
        val result = JUnitCore().run(CooperativeGuestProbeTest::class.java)
        result.failures.forEach { Log.e(TAG, it.toString(), it.exception) }
        finish(if (result.wasSuccessful()) 0 else 1, Bundle().apply {
            putString("stream", "Ran ${result.runCount} cooperative guest probe test(s), failures=${result.failureCount}\n")
        })
        current = null
    }

    companion object {
        private const val TAG = "CooperativeGuestProbe"
        @Volatile internal var current: ProbeInstrumentation? = null
    }
}
