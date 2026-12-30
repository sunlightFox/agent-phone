package dev.agentphone.app.tier

import android.content.Context
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * Shizuku UserService body. Shizuku instantiates this class in a process
 * running as shell uid after the user pairs and grants permission; it is
 * never started by our own app process directly.
 */
class ShellUserService @Suppress("UNUSED_PARAMETER") constructor(context: Context) :
    IShellService.Stub() {

    override fun exec(command: String, timeoutMs: Int): String {
        return try {
            val process = ProcessBuilder("sh", "-c", command)
                .redirectErrorStream(true)
                .start()
            val finished = process.waitFor(
                timeoutMs.coerceIn(100, 60_000).toLong(), TimeUnit.MILLISECONDS,
            )
            if (!finished) {
                process.destroyForcibly()
                return "-1\nshell 命令超时 ${timeoutMs}ms：$command"
            }
            val output = process.inputStream.bufferedReader().readText().trim().take(4000)
            "${process.exitValue()}\n$output"
        } catch (e: Exception) {
            "-1\nshell 执行失败：${e.message ?: e.javaClass.name}"
        }
    }

    override fun destroy() {
        exitProcess(0)
    }
}
