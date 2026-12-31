package dev.agentphone.offscreen

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertEquals
import org.junit.Test

class GuestCrashLogTest {
    private val chrome = "com.example.browser"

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
            " pkg=com.example.downloader" +
            " process=com.example.downloader pid=125 bpid=6 thread=daemon" +
            " cause=java.lang.NoClassDefFoundError: org.apache.http.client.ClientProtocolException"
        assertNull(GuestCrashLog.findMainProcessCrash(log, chrome))
    }

    @Test fun unrelatedLinesAndBlankPkgDoNotMatch() {
        val log = "12-29 23:00:00.000 [offscreen] stage=window_wait app=chrome\n" +
            "12-29 23:00:01.000 [process] stage=exit_reason pkg=$chrome process=$chrome pid=1"
        assertNull(GuestCrashLog.findMainProcessCrash(log, chrome))
        assertNull(GuestCrashLog.findMainProcessCrash(log, ""))
    }
    @Test fun crashSupersededByLaterInitOrResumeIsStale() {
        val died = "[process] stage=process_died pkg=$chrome process=$chrome pid=1"
        val init = "[process] stage=init_process pkg=$chrome process=$chrome pid=2"
        val resumed = "[offscreen] stage=guest_resumed pkg=$chrome activity=Main"
        assertNull(GuestCrashLog.findMainProcessCrash("$died\n$init", chrome))
        assertNull(GuestCrashLog.findMainProcessCrash("$died\n$resumed", chrome))
        // A crash after the restart is still reported.
        assertNotNull(GuestCrashLog.findMainProcessCrash("$died\n$init\n$died", chrome))
    }

    @Test fun childKindsAndThirdPartyNativeKindAreGeneric() {
        val pkg = "com.example.browser"
        val renderer = GuestCrashLog.findEvent(
            "[process] stage=process_died pkg=$pkg process=$pkg:renderer pid=2", pkg)
        assertNotNull(renderer)
        assertEquals(GuestCrashLog.Kind.RENDERER_OR_WEBVIEW_CHILD, renderer!!.kind)
        val native = GuestCrashLog.findEvent(
            "[process] stage=process_died pkg=$pkg process=$pkg pid=3 cause=thirdparty_webview_native_abort", pkg)
        assertNotNull(native)
        assertEquals(GuestCrashLog.Kind.TBS_NATIVE, native!!.kind)
    }

}
