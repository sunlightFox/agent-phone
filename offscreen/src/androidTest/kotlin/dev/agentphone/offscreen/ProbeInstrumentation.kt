package dev.agentphone.offscreen

import android.app.Instrumentation
import android.os.Bundle
import android.util.Log
import org.junit.runner.JUnitCore

/** Minimal platform instrumentation entry point that runs the JUnit4 probe without AndroidX. */
class ProbeInstrumentation : Instrumentation() {
    override fun onStart() {
        super.onStart()
        current = this
        val result = JUnitCore().run(VirtualDisplayProbeTest::class.java)
        result.failures.forEach { Log.e(TAG, it.toString(), it.exception) }
        val status = Bundle().apply {
            putString("stream", "Ran ${result.runCount} probe test(s), failures=${result.failureCount}\n")
        }
        finish(if (result.wasSuccessful()) 0 else 1, status)
        current = null
    }

    companion object {
        private const val TAG = "OffscreenProbe"
        @Volatile internal var current: ProbeInstrumentation? = null
    }
}
