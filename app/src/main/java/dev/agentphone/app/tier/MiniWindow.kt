package dev.agentphone.app.tier

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.util.DisplayMetrics
import android.view.WindowManager
import java.util.concurrent.ConcurrentHashMap

/**
 * final16 小窗超小化并行原型（Tier1.5）。
 *
 * 原理：Agent 靠控件树点按钮不识图，窗口多小都不影响操作。宿主 App 以
 * 系统允许的最小小窗运行，用户主屏继续用自己的 App，占屏从分屏一半降到
 * 一角。无 Shizuku、无配对，安装即用（只需无障碍）。
 *
 * 实现路径（普通权限，逐级尝试、回读判定、不假报）：
 * 1. ActivityOptions.setLaunchBounds(最小 bounds) + 反射
 *    setLaunchWindowingMode(FREEFORM=5) 请求自由窗口。HyperOS/MIUI 小窗
 *    与支持 freeform 的设备会 honoured；普通手机 AOSP 可能忽略 bounds
 *    直接全屏——这是平台下限，Codex 已分析 1×1/透明/负坐标会被系统
 *    回拉，不能可靠无感后台。
 * 2. 启动后用无障碍窗口 bounds 回读实际占屏：窗口面积 < 屏幕 60%
 *    判 mini_window 生效；≈全屏判 fullscreen_fallback 如实上报，
 *    Agent 仍可继续控件操作，只是占屏大。
 * 3. 接管放大 = 前台全屏重拉；完成收起 = 回 agent-phone 前台 +
 *    结果通知（普通权限无权杀/移走其他 App 任务，收起后回读窗口
 *    状态如实上报，不假报已关闭）。
 *
 * 通用机制，零包名特判：bounds 只由屏幕尺寸与 scale/edge 参数决定。
 */
object MiniWindow {

    /** WINDOWING_MODE_FREEFORM（隐藏常量，值 5）。 */
    const val WINDOWING_MODE_FREEFORM = 5

    /** 请求 bounds 占屏宽/高比例下限：再小系统与 App 最小尺寸会回拉。 */
    const val MIN_WIDTH_FRACTION = 0.28f
    const val MIN_HEIGHT_FRACTION = 0.30f
    const val DEFAULT_WIDTH_FRACTION = 0.34f
    const val DEFAULT_HEIGHT_FRACTION = 0.44f

    /** 回读判定：窗口面积占屏 < 此比例才算小窗生效。 */
    const val MINI_AREA_THRESHOLD = 0.60f

    enum class Edge { RIGHT, RIGHT_HALF, LEFT, LEFT_HALF }

    /** 纯几何矩形（本地单测可跑，不依赖 android.graphics.Rect stub）。 */
    data class IntRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width: Int get() = right - left
        val height: Int get() = bottom - top
        fun toRect(): Rect = Rect(left, top, right, bottom)
        companion object {
            fun of(rect: Rect) = IntRect(rect.left, rect.top, rect.right, rect.bottom)
        }
    }

    data class Session(
        val packageName: String,
        val requestedBounds: IntRect,
        val edge: Edge,
        val openedAtMs: Long,
        @Volatile var state: String = "opening", // opening|mini|fullscreen_fallback|expanded|completed
        @Volatile var actualBounds: IntRect? = null,
        @Volatile var resultSummary: String? = null,
    )

    private val sessions = ConcurrentHashMap<String, Session>()

    fun session(packageName: String): Session? = sessions[packageName]
    fun allSessions(): List<Session> = sessions.values.toList()

    /**
     * 纯函数：由屏幕尺寸算请求 bounds。edge=RIGHT_HALF/LEFT_HALF 时一半
     * 探出屏幕边缘（系统可能回拉，回读判定为准）。底部对齐避开状态栏。
     */
    fun computeBounds(
        screenWidth: Int,
        screenHeight: Int,
        widthFraction: Float = DEFAULT_WIDTH_FRACTION,
        heightFraction: Float = DEFAULT_HEIGHT_FRACTION,
        edge: Edge = Edge.RIGHT,
    ): IntRect {
        val w = (screenWidth * widthFraction.coerceIn(MIN_WIDTH_FRACTION, 0.9f)).toInt()
            .coerceAtLeast(1)
        val h = (screenHeight * heightFraction.coerceIn(MIN_HEIGHT_FRACTION, 0.9f)).toInt()
            .coerceAtLeast(1)
        val left = when (edge) {
            Edge.RIGHT -> screenWidth - w
            Edge.RIGHT_HALF -> screenWidth - w / 2
            Edge.LEFT -> 0
            Edge.LEFT_HALF -> -w / 2
        }
        val top = (screenHeight - h).coerceAtLeast(0)
        return IntRect(left, top, left + w, top + h)
    }

    /** 窗口面积占屏比例（与屏幕交集面积 / 屏幕面积）。 */
    fun areaFraction(bounds: IntRect, screenWidth: Int, screenHeight: Int): Float {
        if (screenWidth <= 0 || screenHeight <= 0) return 1f
        val left = bounds.left.coerceIn(0, screenWidth)
        val top = bounds.top.coerceIn(0, screenHeight)
        val right = bounds.right.coerceIn(0, screenWidth)
        val bottom = bounds.bottom.coerceIn(0, screenHeight)
        if (right <= left || bottom <= top) return 0f
        val area = (right - left).toLong() * (bottom - top).toLong()
        return area.toFloat() / (screenWidth.toLong() * screenHeight.toLong())
    }

    fun isMini(bounds: IntRect, screenWidth: Int, screenHeight: Int): Boolean =
        areaFraction(bounds, screenWidth, screenHeight) < MINI_AREA_THRESHOLD

    fun screenSize(context: Context): Pair<Int, Int> {
        val wm = context.getSystemService(WindowManager::class.java)
        val bounds = wm?.currentWindowMetrics?.bounds
        if (bounds != null && bounds.width() > 0) return bounds.width() to bounds.height()
        val metrics: DisplayMetrics = context.resources.displayMetrics
        return metrics.widthPixels to metrics.heightPixels
    }

    /**
     * 以最小小窗请求启动宿主 App。返回请求 bounds 与反射 windowing mode
     * 是否被接受（接受≠生效，生效与否由 [verify] 回读判定）。
     */
    fun launch(
        context: Context,
        launchIntent: Intent,
        packageName: String,
        widthFraction: Float = DEFAULT_WIDTH_FRACTION,
        heightFraction: Float = DEFAULT_HEIGHT_FRACTION,
        edge: Edge = Edge.RIGHT,
    ): Session {
        val (sw, sh) = screenSize(context)
        val bounds = computeBounds(sw, sh, widthFraction, heightFraction, edge)
        val options = ActivityOptions.makeBasic()
        options.launchBounds = bounds.toRect()
        // 隐藏 API：反射请求 freeform。被拒/不存在时仅靠 launchBounds，
        // 系统忽略则全屏打开，verify 如实报 fullscreen_fallback。
        runCatching {
            val method = ActivityOptions::class.java.getMethod(
                "setLaunchWindowingMode", Int::class.javaPrimitiveType,
            )
            method.invoke(options, WINDOWING_MODE_FREEFORM)
        }
        val intent = Intent(launchIntent).addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK,
        )
        context.startActivity(intent, options.toBundle())
        val session = Session(packageName, bounds, edge, System.currentTimeMillis())
        sessions[packageName] = session
        return session
    }

    /**
     * 回读无障碍窗口判定小窗是否真生效。无障碍未启用/窗口未出现时
     * 返回 null（未知），不猜测。判定结果写回 session.state。
     */
    fun verify(context: Context, packageName: String): Map<String, Any?>? {
        val service = AgentAccessibilityService.instance ?: return null
        val window = service.windows()
            .filter { it.packageName == packageName }
            .maxByOrNull { it.bounds.width().toLong() * it.bounds.height().toLong() }
            ?: return null
        val (sw, sh) = screenSize(context)
        val fraction = areaFraction(IntRect.of(window.bounds), sw, sh)
        val mini = fraction < MINI_AREA_THRESHOLD
        sessions[packageName]?.let {
            it.actualBounds = IntRect.of(window.bounds)
            if (it.state == "opening" || it.state == "mini" || it.state == "fullscreen_fallback") {
                it.state = if (mini) "mini" else "fullscreen_fallback"
            }
        }
        return mapOf(
            "windowId" to window.windowId,
            "displayId" to window.displayId,
            "isActive" to window.isActive,
            "bounds" to rectMap(IntRect.of(window.bounds)),
            "screenWidth" to sw,
            "screenHeight" to sh,
            "areaFraction" to fraction,
            "miniEffective" to mini,
        )
    }

    fun markExpanded(packageName: String) {
        sessions[packageName]?.state = "expanded"
    }

    fun markCompleted(packageName: String, summary: String?) {
        sessions[packageName]?.let {
            it.state = "completed"
            it.resultSummary = summary
        }
    }

    fun rectMap(rect: IntRect): Map<String, Any?> = mapOf(
        "left" to rect.left, "top" to rect.top,
        "right" to rect.right, "bottom" to rect.bottom,
        "width" to rect.width, "height" to rect.height,
    )

    fun rectMap(rect: Rect): Map<String, Any?> = rectMap(IntRect.of(rect))

    fun sessionMap(session: Session): Map<String, Any?> = mapOf(
        "packageName" to session.packageName,
        "state" to session.state,
        "edge" to session.edge.name.lowercase(),
        "requestedBounds" to rectMap(session.requestedBounds),
        "actualBounds" to session.actualBounds?.let { rectMap(it) },
        "openedAtMs" to session.openedAtMs,
        "resultSummary" to session.resultSummary,
    )
}
