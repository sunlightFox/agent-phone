package dev.agentphone.dsh.runtime

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID

class NodeProcessLauncherTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun webProfileUsesBundledCaAndEnvironmentOnlyCredentials() {
        val root = temp.root
        val dir = File(root, "generation")
        val native = File(root, "installed/lib/arm64")
        val links = File(root, "native-links")
        val runtime = PreparationResult.Ready("v1", dir, File(native, "libnode.so"), File(dir, "entry"), links)
        val layout = RuntimeLayout(File(root, "home"), dir, File(root, "workspace"), File(root, "tmp"))
        val endpoint = "http://127.0.0.1:8081/mcp"
        val token = UUID.randomUUID().toString()
        val spec = nodeLaunchSpec(runtime, layout, buildEnvironment(layout, endpoint, token), 8080)

        assertEquals(listOf(runtime.nodeFile.absolutePath, "--expose-internals", runtime.entryFile.absolutePath,
            "--profile", "web", "--no-open", "--host", "127.0.0.1", "--port", "8080"), spec.argv)
        assertEquals(File(dir, CA_PATH).path, spec.environment["NODE_EXTRA_CA_CERTS"])
        assertEquals(File(dir, CA_PATH).path, spec.environment["SSL_CERT_FILE"])
        assertEquals("danger-full-access", spec.environment["DSH_PERMISSION_MODE"])
        assertNotEquals("0", spec.environment["NODE_TLS_REJECT_UNAUTHORIZED"])
        assertEquals(endpoint, spec.environment["MCP_ENDPOINT"])
        assertEquals(token, spec.environment["MCP_TOKEN"])
        assertEquals("127.0.0.1", spec.environment["DSH_WEB_HOST"])
        assertEquals("8080", spec.environment["DSH_WEB_PORT"])
        assertEquals(listOf(native, links, File(dir, "bin")).joinToString(File.pathSeparator), spec.environment["PATH"])
        assertEquals(listOf(native, links).joinToString(File.pathSeparator), spec.environment["LD_LIBRARY_PATH"])
    }

    @Test fun onlyAcceptsWebAnnouncementForAssignedLoopbackPortWithToken() {
        val root = "http://127.0.0.1:8080/"
        val url = "$root?token=fixture_-2"
        val line = "dsh web: $url"
        assertEquals(url, parseWebUrl("$line\r", 8080))
        assertNull(parseWebUrl(line, 8081))
        for (host in listOf("example.org", "localhost", "127.0.0.1.example.org", "user@127.0.0.1")) {
            assertNull(parseWebUrl(line.replace("127.0.0.1", host), 8080))
        }
        for (invalid in listOf(url, "echo $line", "$line extra", "$line#other", "$line&other=value",
            "dsh web: $root", "dsh web: $root?token=", "dsh web: $root?other=value")) {
            assertNull(parseWebUrl(invalid, 8080))
        }
    }

    @Test fun capturesBeforeRedactionAndNeverPrintsEitherCredential() {
        val mcp = UUID.randomUUID().toString()
        val web = UUID.randomUUID().toString()
        val output = NodeOutput(8080, mcp) { line, secret -> line.replace(secret, "<redacted>") }
        val url = "http://127.0.0.1:8080/?token=$web"
        assertEquals("<redacted>", output.consume("dsh web: " + url.replace("8080/", "8081/")))
        assertNull(output.webUrl)
        assertEquals("<redacted>", output.consume("redirect $url"))
        assertNull(output.webUrl)
        assertEquals("<redacted>", output.consume("dsh web: $url"))
        assertEquals(url, output.webUrl)
        assertEquals("echo <redacted> <redacted>", output.consume("echo $web $mcp"))
        assertEquals("ready", output.consume("ready"))
        assertFalse(output.logTail().contains(web))
        assertFalse(output.logTail().contains(mcp))
        assertFalse(SessionResult.Running(url, "session", 1).toString().contains(web))
    }

    @Test fun logBudgetDoesNotStopAnnouncementCapture() {
        val launcher = NodeProcessLauncher(temp.root)
        val mcp = UUID.randomUUID().toString()
        val web = UUID.randomUUID().toString()
        val url = "http://127.0.0.1:8080/?token=$web"
        val full = ("x".repeat(4095) + "\n").repeat(256)
        for (prefix in listOf("", full)) {
            val log = temp.newFile()
            val output = NodeOutput(8080, mcp) { line, secret -> line.replace(secret, "<redacted>") }
            val input = (prefix + "dsh web: $url\r\necho $web $mcp\n").byteInputStream()
            launcher.writeLog(input, log, output)
            assertEquals(url, output.webUrl)
            assertTrue(log.length() in 1L..1_048_576L)
            val text = log.readText()
            assertFalse(text.contains(web))
            assertFalse(text.contains(mcp))
            assertTrue(output.logTail().contains("echo <redacted> <redacted>"))
            assertTrue(output.logTail().length <= 1536)
            assertTrue(output.logTail().lines().size <= 6)
        }
    }
}
