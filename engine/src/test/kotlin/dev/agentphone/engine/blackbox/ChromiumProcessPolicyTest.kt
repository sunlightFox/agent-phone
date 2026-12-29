package dev.agentphone.engine.blackbox

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import top.niunaijun.blackbox.utils.ChromiumProcessPolicy

class ChromiumProcessPolicyTest {
    @Test
    fun recognizesChromiumChildProcessShapesWithoutPackageSpecialCases() {
        assertTrue(ChromiumProcessPolicy.isChildProcess("com.example:sandboxed_process0"))
        assertTrue(ChromiumProcessPolicy.isChildProcess("com.example:privileged_process12"))
        assertTrue(ChromiumProcessPolicy.isChildProcess("com.example:SANDBOXED_PROCESS"))
        assertFalse(ChromiumProcessPolicy.isChildProcess("com.example"))
        assertFalse(ChromiumProcessPolicy.isChildProcess("com.example:renderer"))
    }

    @Test
    fun mainProcessRequiresExactGuestPackage() {
        assertTrue(ChromiumProcessPolicy.isMainProcess("com.example", "com.example"))
        assertFalse(ChromiumProcessPolicy.isMainProcess("com.example:sandboxed_process0", "com.example"))
        assertFalse(ChromiumProcessPolicy.isMainProcess("com.other", "com.example"))
    }
}
