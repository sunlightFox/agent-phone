package dev.agentphone.app.tier

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.os.Build
import android.util.Log
import rikka.shizuku.Shizuku
import java.util.concurrent.TimeUnit

/**
 * Tier2: Shizuku (shell uid) + VirtualDisplay true-background route.
 *
 * The shell identity can launch an activity onto a chosen display and
 * inject input per display (same mechanism scrcpy uses), so the target
 * app runs natively (host uid, host network signals) without touching
 * the user's foreground. Costs, stated honestly in tier_status: user
 * must install Shizuku, pair wireless debugging once, and re-activate
 * after every reboot (platform rule without root).
 */
object ShizukuShell {

    private const val TAG = "Tier2Shizuku"
    const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
    const val PERMISSION_REQUEST_CODE = 0xA6E17

    data class Status(
        val installed: Boolean,
        val binderAlive: Boolean,
        val permissionGranted: Boolean,
        val uid: Int?,
        val version: Int?,
        val nextStep: String,
    )

    fun status(context: Context): Status {
        val installed = runCatching {
            context.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0); true
        }.getOrDefault(false)
        val binderAlive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        val granted = binderAlive && runCatching {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        val uid = if (binderAlive) runCatching { Shizuku.getUid() }.getOrNull() else null
        val version = if (binderAlive) runCatching { Shizuku.getVersion() }.getOrNull() else null
        val nextStep = when {
            !installed -> "安装 Shizuku（应用市场/官网），打开后按其引导用无线调试配对启动"
            !binderAlive -> "打开 Shizuku 并启动服务（无线调试配对；每次重启手机后需重新启动）"
            !granted -> "在 Shizuku 授权弹窗中允许 agent-phone，或调用 tier_status 后按引导授权"
            else -> "Tier2 就绪：host_app_open mode=background_vd 后台打开不切屏"
        }
        return Status(installed, binderAlive, granted, uid, version, nextStep)
    }

    /** Ask for Shizuku permission; result arrives asynchronously in the Shizuku UI. */
    fun requestPermission(): Boolean = runCatching {
        if (Shizuku.pingBinder() &&
            Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED &&
            !Shizuku.shouldShowRequestPermissionRationale()
        ) {
            Shizuku.requestPermission(PERMISSION_REQUEST_CODE)
            true
        } else false
    }.getOrDefault(false)

    data class ShellResult(val exitCode: Int, val output: String)

    @Volatile private var appContext: Context? = null
    @Volatile private var shellService: IShellService? = null
    private val bindLock = Object()

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            shellService = IShellService.Stub.asInterface(binder)
            synchronized(bindLock) { bindLock.notifyAll() }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            shellService = null
        }
    }

    /** Bind the UserService (shell-uid process) on first use. Bounded wait. */
    private fun ensureService(timeoutMillis: Long): IShellService? {
        shellService?.let { return it }
        val context = appContext ?: return null
        val args = Shizuku.UserServiceArgs(
            ComponentName(context.packageName, ShellUserService::class.java.name),
        ).daemon(false).processNameSuffix("shell").version(1).tag("agent-phone-tier2")
        runCatching { Shizuku.bindUserService(args, serviceConnection) }
            .onFailure { Log.w(TAG, "bindUserService failed", it); return null }
        val deadline = System.currentTimeMillis() + timeoutMillis
        synchronized(bindLock) {
            while (shellService == null) {
                val remaining = deadline - System.currentTimeMillis()
                if (remaining <= 0) break
                bindLock.wait(remaining)
            }
        }
        return shellService
    }

    /** Run one shell command as shell uid via UserService. Bounded; never throws. */
    fun exec(command: String, timeoutMillis: Long = 15_000): ShellResult {
        val service = ensureService(minOf(timeoutMillis, 10_000))
            ?: return ShellResult(-1, "Shizuku UserService 未连接（未配对/未授权/服务未启动）")
        return try {
            val raw = service.exec(command, timeoutMillis.toInt().coerceIn(100, 60_000))
            val exit = raw.substringBefore('\n').toIntOrNull() ?: -1
            ShellResult(exit, raw.substringAfter('\n', "").trim())
        } catch (e: Exception) {
            Log.w(TAG, "shell exec failed: $command", e)
            shellService = null
            ShellResult(-1, "shell 执行失败：${e.message ?: e.javaClass.name}")
        }
    }

    // ---- VirtualDisplay owned by us, app launched onto it by shell ----

    @Volatile private var virtualDisplay: VirtualDisplay? = null
    @Volatile private var imageReader: ImageReader? = null

    /** Create (or reuse) the Tier2 virtual display. Returns displayId or -1. */
    @Synchronized
    fun ensureVirtualDisplay(context: Context): Int {
        virtualDisplay?.display?.displayId?.let { if (it > 0) return it }
        val metrics = context.resources.displayMetrics
        val width = metrics.widthPixels.coerceAtLeast(720)
        val height = metrics.heightPixels.coerceAtLeast(1280)
        val reader = ImageReader.newInstance(width, height, android.graphics.PixelFormat.RGBA_8888, 2)
        val dm = context.getSystemService(DisplayManager::class.java) ?: return -1
        // PUBLIC so shell-launched activities may live on it; OWN_CONTENT_ONLY
        // would restrict it to our own content (the final7 dead end).
        val flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
            DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION
        val vd = runCatching {
            dm.createVirtualDisplay("agent-phone-tier2", width, height, metrics.densityDpi, reader.surface, flags)
        }.getOrNull() ?: return -1
        imageReader = reader
        virtualDisplay = vd
        return vd.display.displayId
    }

    fun virtualDisplayId(): Int = virtualDisplay?.display?.displayId ?: -1

    @Synchronized
    fun releaseVirtualDisplay() {
        runCatching { virtualDisplay?.release() }
        runCatching { imageReader?.close() }
        virtualDisplay = null
        imageReader = null
    }

    /** Launch [packageName]'s launcher activity onto [displayId] as shell. */
    fun launchOnDisplay(context: Context, packageName: String, displayId: Int): ShellResult {
        val launch = context.packageManager.getLaunchIntentForPackage(packageName)
            ?: return ShellResult(-1, "宿主未安装或无启动入口：$packageName")
        val component = launch.component?.flattenToString()
            ?: return ShellResult(-1, "无法解析启动组件：$packageName")
        // --display is honored for shell uid; normal apps get SecurityException.
        val cmd = "am start --display $displayId -n $component"
        val result = exec(cmd)
        Log.i(TAG, "launchOnDisplay pkg=$packageName display=$displayId exit=${result.exitCode} out=${result.output.take(200)}")
        return result
    }

    fun inputTap(displayId: Int, x: Int, y: Int): ShellResult =
        exec("input -d $displayId tap $x $y", 5_000)

    fun inputSwipe(displayId: Int, x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Int = 300): ShellResult =
        exec("input -d $displayId swipe $x1 $y1 $x2 $y2 $durationMs", 5_000)

    fun inputKey(displayId: Int, keyCode: Int): ShellResult =
        exec("input -d $displayId keyevent $keyCode", 5_000)

    /** Bring the task running on [displayId] back to the default display (user takeover). */
    fun moveTaskToDefaultDisplay(packageName: String): ShellResult {
        // Resolve task id from dumpsys, then `am display move-stack` (API 29+ shell).
        val dump = exec("dumpsys activity activities | grep -A2 -m1 '$packageName'", 10_000)
        val taskId = Regex("""taskId=(\d+)""").find(dump.output)?.groupValues?.get(1)
            ?: Regex("""#(\d+)""").find(dump.output)?.groupValues?.get(1)
            ?: return ShellResult(-1, "未找到 $packageName 的任务，无法移回主屏：${dump.output.take(300)}")
        return exec("am display move-stack $taskId 0", 10_000)
    }

    val sdkInt: Int get() = Build.VERSION.SDK_INT
}
