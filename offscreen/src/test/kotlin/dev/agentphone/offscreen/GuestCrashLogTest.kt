package dev.agentphone.offscreen

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class GuestCrashLogTest {
    private val chrome = "com.android.chrome"

    @Test fun mainProcessGuestCrashMatches() {
        val log = "12-29 23:00:00.000 [process] stage=guest_crash pkg=$chrome" +
            " process=$chrome pid=123 bpid=4 thread=main cause=java.lang.SecurityException"
        assertNotNull(GuestCrashLog.findMainProcessCrash(log, chrome))
    }

    @Test fun mainProcessNativeDeathMatches() {
        // libchrome JniAndroid abort: no Java handler, binder death only.
        val log = "12-29 23:00:00.000 [process] stage=process_died pkg=$chrome" +
            " process=$chrome pid=123 bpid=4 killReason=null uptimeMs=900"
        assertNotNull(GuestCrashLog.findMainProcessCrash(log, chrome))
    }

    @Test fun rendererDeathAloneDoesNotFailOpen() {
        val log = "12-29 23:00:00.000 [process] stage=process_died pkg=$chrome" +
            " process=$chrome:sandboxed_process0 pid=124 bpid=5 killReason=null uptimeMs=900"
        assertNull(GuestCrashLog.findMainProcessCrash(log, chrome))
    }

    @Test fun otherGuestCrashLoopDoesNotFailOpen() {
        val log = "12-29 23:00:00.000 [process] stage=guest_crash" +
            " pkg=com.tencent.android.qqdownloader" +
            " process=com.tencent.android.qqdownloader pid=125 bpid=6 thread=daemon" +
            " cause=java.lang.NoClassDefFoundError: org.apache.http.client.ClientProtocolException"
        assertNull(GuestCrashLog.findMainProcessCrash(log, chrome))
    }

    @Test fun unrelatedLinesAndBlankPkgDoNotMatch() {
        val log = "12-29 23:00:00.000 [offscreen] stage=window_wait app=chrome\n" +
            "12-29 23:00:01.000 [process] stage=exit_reason pkg=$chrome process=$chrome pid=1"
        assertNull(GuestCrashLog.findMainProcessCrash(log, chrome))
        assertNull(GuestCrashLog.findMainProcessCrash(log, ""))
    }
}
