package dev.agentphone.app.tier

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.os.Process
import android.os.UserManager
import android.provider.Settings
import dev.agentphone.bridge.*

/** 小窗任务完成结果通知。未授权通知权限时返回 false，如实上报不假报。 */
internal fun postResultNotification(context: Context, packageName: String, summary: String?): Boolean {
    val manager = context.getSystemService(NotificationManager::class.java) ?: return false
    if (!manager.areNotificationsEnabled()) return false
    val channelId = "agent_task_result"
    manager.createNotificationChannel(
        NotificationChannel(channelId, "Agent 任务结果", NotificationManager.IMPORTANCE_DEFAULT),
    )
    val label = runCatching {
        val info = context.packageManager.getApplicationInfo(packageName, 0)
        context.packageManager.getApplicationLabel(info).toString()
    }.getOrDefault(packageName)
    val notification = Notification.Builder(context, channelId)
        .setSmallIcon(android.R.drawable.ic_dialog_info)
        .setContentTitle("$label 任务完成")
        .setContentText(summary ?: "Agent 已完成操作")
        .setStyle(Notification.BigTextStyle().bigText(summary ?: "Agent 已完成操作"))
        .setAutoCancel(true)
        .build()
    return runCatching {
        manager.notify(packageName.hashCode(), notification)
        true
    }.getOrDefault(false)
}

/**
 * Hybrid-tier MCP tools (route G prototype, vc13).
 *
 * Tier1 host-native + accessibility is the default path: the app runs as
 * itself (performance/network equal by construction), Agent operates the
 * foreground/split window. Tier2 Shizuku/shell + VirtualDisplay is the
 * true-background enhancement. Tier4 container tools (app_open/ui_*)
 * remain as fallback and are labelled tier4_container.
 */
private val version = ContractVersion("1.0")
private fun str(desc: String, values: List<String>? = null) =
    JsonSchema(JsonType.STRING, description = desc, enumValues = values)
private fun num(desc: String) = JsonSchema(JsonType.NUMBER, description = desc)
private val operationField = "operationId" to str("可选。重试同一次写操作时沿用原 ID，新操作必须换 ID")

private fun ToolRegistry.add(
    name: String, description: String, effect: SideEffect,
    fields: Map<String, JsonSchema> = emptyMap(), required: Set<String> = emptySet(),
    handler: ToolHandler,
) {
    val props = if (effect == SideEffect.READ_ONLY) fields else fields + operationField
    register(
        ToolDescriptor(name, version, description, JsonSchema(JsonType.OBJECT, props, required), effect),
        handler,
    )
}

private fun errorResult(code: String, message: String, nextStep: String? = null) = ToolResult(
    buildMap<String, Any?> {
        put("code", code); put("message", message)
        nextStep?.let { put("nextStep", it) }
    },
    isError = true,
)

internal fun accessibilityEnabled(context: Context): Boolean {
    if (AgentAccessibilityService.instance != null) return true
    val enabled = Settings.Secure.getString(
        context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
    ).orEmpty()
    val component = ComponentName(context, AgentAccessibilityService::class.java)
    return enabled.split(':').any {
        ComponentName.unflattenFromString(it) == component
    }
}

internal fun workProfileState(context: Context): Map<String, Any?> {
    val userManager = context.getSystemService(UserManager::class.java)
    val profiles = runCatching { userManager?.userProfiles.orEmpty() }.getOrDefault(emptyList())
    val managed = profiles.filter { it != Process.myUserHandle() }
    val launcherApps = context.getSystemService(LauncherApps::class.java)
    val profileApps = managed.sumOf { profile ->
        runCatching { launcherApps?.getActivityList(null, profile)?.size ?: 0 }.getOrDefault(0)
    }
    return mapOf(
        "tier" to ExecutionTier.TIER3_WORK_PROFILE.wire,
        "managedProfilePresent" to managed.isNotEmpty(),
        "managedProfileCount" to managed.size,
        "profileLauncherAppCount" to profileApps,
        "note" to if (managed.isNotEmpty()) {
            "已检测到托管资料（含小米双开）。资料内应用为原生运行；跨资料操控需在资料内启用无障碍，原型仅检测不操控"
        } else {
            "未检测到托管资料。需要第二账号/数据隔离时在系统设置开通工作资料或小米双开后，Tier3 自动可用"
        },
    )
}

internal fun ToolRegistry.registerTierTools(context: Context) {
    val appContext = context.applicationContext
    ShizukuShell.init(appContext)

    add(
        "tier_status",
        "查询混合分层能力真实状态：Tier1 宿主原生+无障碍（默认，性能网络与宿主一致，操作前台/分屏）、" +
            "Tier2 Shizuku/shell+虚拟屏（真后台不切屏，需配对激活）、Tier3 工作资料隔离、Tier4 Bcore 容器回退。" +
            "先调本工具选层；不可用层返回明确 nextStep，不假报可用。",
        SideEffect.READ_ONLY,
    ) {
        val a11y = accessibilityEnabled(appContext)
        val service = AgentAccessibilityService.instance
        val shizuku = ShizukuShell.status(appContext)
        ToolResult(
            mapOf(
                "defaultTier" to ExecutionTier.TIER1_HOST_NATIVE.wire,
                "tier1" to mapOf(
                    "tier" to ExecutionTier.TIER1_HOST_NATIVE.wire,
                    "accessibilityEnabled" to a11y,
                    "serviceConnected" to (service != null),
                    "interactiveWindows" to service?.windows()?.map { w ->
                        mapOf(
                            "windowId" to w.windowId, "displayId" to w.displayId,
                            "packageName" to w.packageName, "title" to w.title,
                            "isActive" to w.isActive,
                        )
                    },
                    "nextStep" to if (a11y) {
                        "host_app_open 打开宿主应用后 host_ui_snapshot 读控件树"
                    } else {
                        "请用户在系统设置→无障碍中启用「agent-phone 操控服务」"
                    },
                ),
                "tier2" to mapOf(
                    "tier" to ExecutionTier.TIER2_SHELL_VD.wire,
                    "shizukuInstalled" to shizuku.installed,
                    "binderAlive" to shizuku.binderAlive,
                    "permissionGranted" to shizuku.permissionGranted,
                    "shellUid" to shizuku.uid,
                    "shizukuVersion" to shizuku.version,
                    "virtualDisplayId" to ShizukuShell.virtualDisplayId().takeIf { it > 0 },
                    "nextStep" to shizuku.nextStep,
                ),
                "tier3" to workProfileState(appContext),
                "tier4" to mapOf(
                    "tier" to ExecutionTier.TIER4_CONTAINER.wire,
                    "note" to "Bcore 容器回退：宿主未装应用/强隔离时用 app_open+ui_*，性能与网络信号与宿主有差异，明示不承诺对等",
                ),
                "miniWindow" to mapOf(
                    "mode" to ExecutionMode.MINI_WINDOW.wire,
                    "note" to "小窗超小化并行（final16 原型）：host_app_open mode=mini_window 以系统允许最小小窗运行宿主应用，" +
                        "控件树操作不识图；系统忽略 bounds 时回读报 fullscreen_fallback 不假报。接管 host_mini_expand，完成 host_mini_close。",
                    "sessions" to MiniWindow.allSessions().map { MiniWindow.sessionMap(it) },
                ),
            ),
        )
    }

    add(
        "host_app_open",
        "宿主原生打开已安装应用。mode=foreground（Tier1 默认，前台打开，用户可见可接管）；" +
            "mode=mini_window（小窗超小化并行：系统允许最小小窗运行，控件树操作，用户主屏继续用；" +
            "系统忽略 bounds 时 host_mini_status 回读报 fullscreen_fallback）；" +
            "mode=background_vd（Tier2，需 Shizuku 已授权，shell 启动到虚拟屏后台运行不切用户屏）。" +
            "返回 tier/mode/displayId。打开后用 host_ui_snapshot 读控件树（background_vd 传 displayId）。",
        SideEffect.SESSION_CONTROL,
        mapOf(
            "packageName" to str("宿主已安装应用包名"),
            "mode" to str("默认 foreground", listOf("foreground", "mini_window", "background_vd")),
            "widthFraction" to num("mini_window 窗宽占屏比，默认 0.34，下限 0.28"),
            "heightFraction" to num("mini_window 窗高占屏比，默认 0.44，下限 0.30"),
            "edge" to str("mini_window 停靠边，默认 right；right_half/left_half 一半探出边缘（系统可能回拉）",
                listOf("right", "right_half", "left", "left_half")),
        ),
        setOf("packageName"),
    ) { call ->
        val pkg = call.arguments["packageName"] as String
        val mode = call.arguments["mode"] as? String ?: "foreground"
        if (pkg == appContext.packageName) {
            return@add errorResult("NEEDS_USER", "禁止 Agent 操作自身")
        }
        val launch = appContext.packageManager.getLaunchIntentForPackage(pkg)
            ?: return@add errorResult(
                "NOT_INSTALLED", "宿主未安装或无启动入口：$pkg",
                "宿主未装时改用 Tier4 容器 app_install+app_open，或请用户先在宿主安装",
            )
        when (mode) {
            "foreground" -> {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { appContext.startActivity(launch) }
                    .getOrElse {
                        return@add errorResult("UNKNOWN_OUTCOME", "前台启动失败：${it.message}")
                    }
                ToolResult(
                    mapOf(
                        "packageName" to pkg,
                        "tier" to ExecutionTier.TIER1_HOST_NATIVE.wire,
                        "mode" to ExecutionMode.FOREGROUND.wire,
                        "displayId" to 0,
                        "nextStep" to "等页面稳定后 host_ui_snapshot（packageName=$pkg）读控件树",
                    ),
                )
            }
            "mini_window" -> {
                val edge = when (call.arguments["edge"] as? String) {
                    "right_half" -> MiniWindow.Edge.RIGHT_HALF
                    "left" -> MiniWindow.Edge.LEFT
                    "left_half" -> MiniWindow.Edge.LEFT_HALF
                    else -> MiniWindow.Edge.RIGHT
                }
                val session = runCatching {
                    MiniWindow.launch(
                        appContext, launch, pkg,
                        widthFraction = (call.arguments["widthFraction"] as? Number)?.toFloat()
                            ?: MiniWindow.DEFAULT_WIDTH_FRACTION,
                        heightFraction = (call.arguments["heightFraction"] as? Number)?.toFloat()
                            ?: MiniWindow.DEFAULT_HEIGHT_FRACTION,
                        edge = edge,
                    )
                }.getOrElse {
                    return@add errorResult("UNKNOWN_OUTCOME", "小窗启动失败：${it.message}",
                        "回退 mode=foreground 前台打开")
                }
                // 给窗口落位一点时间后回读实际占屏；读不到如实报未知，
                // 不把「请求了小窗」冒充「小窗已生效」。
                Thread.sleep(1200)
                val verified = MiniWindow.verify(appContext, pkg)
                ToolResult(
                    mapOf(
                        "packageName" to pkg,
                        "tier" to ExecutionTier.TIER1_HOST_NATIVE.wire,
                        "mode" to ExecutionMode.MINI_WINDOW.wire,
                        "displayId" to 0,
                        "session" to MiniWindow.sessionMap(session),
                        "verified" to verified,
                        "miniEffective" to verified?.get("miniEffective"),
                        "nextStep" to when (verified?.get("miniEffective")) {
                            true -> "小窗已生效。host_ui_snapshot（packageName=$pkg）读控件树操作；完成 host_mini_close，接管 host_mini_expand"
                            false -> "系统忽略小窗 bounds、已全屏打开（fullscreen_fallback）。仍可 host_ui_snapshot 操作；占屏问题记录回传"
                            else -> "窗口尚未回读（无障碍未启用或页面未稳）。启用无障碍后 host_mini_status 复核，再 host_ui_snapshot"
                        },
                    ),
                )
            }
            "background_vd" -> {
                val status = ShizukuShell.status(appContext)
                if (!status.permissionGranted) {
                    ShizukuShell.requestPermission()
                    return@add errorResult(
                        "NEEDS_USER", "Tier2 Shizuku 未就绪（installed=${status.installed} binder=${status.binderAlive} granted=${status.permissionGranted}）",
                        status.nextStep,
                    )
                }
                val displayId = ShizukuShell.ensureVirtualDisplay(appContext)
                if (displayId <= 0) {
                    return@add errorResult("DISPLAY_REJECTED", "虚拟屏创建失败")
                }
                val result = ShizukuShell.launchOnDisplay(appContext, pkg, displayId)
                if (result.exitCode != 0) {
                    return@add errorResult(
                        "DISPLAY_REJECTED",
                        "shell 启动到虚拟屏失败 exit=${result.exitCode}：${result.output}",
                        "确认 Shizuku 以 shell 启动且目标应用可多显示；失败时回退 Tier1 foreground",
                    )
                }
                ToolResult(
                    mapOf(
                        "packageName" to pkg,
                        "tier" to ExecutionTier.TIER2_SHELL_VD.wire,
                        "mode" to ExecutionMode.BACKGROUND_VD.wire,
                        "displayId" to displayId,
                        "shellOutput" to result.output,
                        "nextStep" to "host_ui_snapshot 传 packageName=$pkg displayId=$displayId 读后台控件树；用户接管用 host_takeover",
                    ),
                )
            }
            else -> errorResult("INVALID_PARAMS", "mode 只能是 foreground、mini_window 或 background_vd")
        }
    }

    add(
        "host_takeover",
        "把 Tier2 虚拟屏后台运行的应用移回主屏供用户接管（系统原生任务迁移）。",
        SideEffect.SESSION_CONTROL,
        mapOf("packageName" to str("目标包名")),
        setOf("packageName"),
    ) { call ->
        val pkg = call.arguments["packageName"] as String
        val status = ShizukuShell.status(appContext)
        if (!status.permissionGranted) {
            return@add errorResult("NEEDS_USER", "Tier2 Shizuku 未授权，无法迁移任务", status.nextStep)
        }
        val result = ShizukuShell.moveTaskToDefaultDisplay(pkg)
        if (result.exitCode != 0) {
            errorResult("UNKNOWN_OUTCOME", "移回主屏失败：${result.output}", "请用户点桌面图标手动打开该应用接管")
        } else {
            ToolResult(
                mapOf(
                    "packageName" to pkg, "tier" to ExecutionTier.TIER2_SHELL_VD.wire,
                    "mode" to ExecutionMode.FOREGROUND.wire, "displayId" to 0,
                    "shellOutput" to result.output,
                ),
            )
        }
    }

    add(
        "host_mini_status",
        "回读小窗会话真实状态：无障碍窗口 bounds、占屏面积比、miniEffective（系统是否真给了小窗）。" +
            "无会话/无窗口如实报，不猜测。",
        SideEffect.READ_ONLY,
        mapOf("packageName" to str("目标包名")),
        setOf("packageName"),
    ) { call ->
        val pkg = call.arguments["packageName"] as String
        val session = MiniWindow.session(pkg)
        val verified = MiniWindow.verify(appContext, pkg)
        ToolResult(
            mapOf(
                "packageName" to pkg,
                "mode" to ExecutionMode.MINI_WINDOW.wire,
                "session" to session?.let { MiniWindow.sessionMap(it) },
                "verified" to verified,
                "miniEffective" to verified?.get("miniEffective"),
                "nextStep" to when {
                    session == null -> "无小窗会话，先 host_app_open mode=mini_window"
                    verified == null -> "窗口未回读：确认无障碍已启用且应用仍在运行"
                    verified["miniEffective"] == true -> "小窗生效中，host_ui_snapshot 操作"
                    else -> "fullscreen_fallback：系统未给小窗，占屏为全屏"
                },
            ),
        )
    }

    add(
        "host_mini_expand",
        "小窗接管放大：目标应用前台全屏重拉供用户接管，Agent 暂停操作该应用。",
        SideEffect.SESSION_CONTROL,
        mapOf("packageName" to str("目标包名")),
        setOf("packageName"),
    ) { call ->
        val pkg = call.arguments["packageName"] as String
        val launch = appContext.packageManager.getLaunchIntentForPackage(pkg)
            ?: return@add errorResult("NOT_INSTALLED", "宿主未安装或无启动入口：$pkg")
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { appContext.startActivity(launch) }
            .getOrElse { return@add errorResult("UNKNOWN_OUTCOME", "放大接管失败：${it.message}") }
        MiniWindow.markExpanded(pkg)
        ToolResult(
            mapOf(
                "packageName" to pkg,
                "mode" to ExecutionMode.FOREGROUND.wire,
                "state" to "expanded",
                "nextStep" to "用户已接管，Agent 暂停；恢复小窗重新 host_app_open mode=mini_window",
            ),
        )
    }

    add(
        "host_mini_close",
        "小窗任务完成收起：回 agent-phone 前台并弹结果通知。普通权限无权杀/移走其他应用任务，" +
            "收起后回读窗口是否仍在，如实上报 windowStillPresent，不假报已关闭。",
        SideEffect.SESSION_CONTROL,
        mapOf(
            "packageName" to str("目标包名"),
            "summary" to str("任务结果摘要，写入通知"),
        ),
        setOf("packageName"),
    ) { call ->
        val pkg = call.arguments["packageName"] as String
        val summary = call.arguments["summary"] as? String
        MiniWindow.markCompleted(pkg, summary)
        val notified = postResultNotification(appContext, pkg, summary)
        // 回 agent-phone 前台：小窗若为 freeform 可能仍悬浮，回读如实报。
        val self = appContext.packageManager.getLaunchIntentForPackage(appContext.packageName)
        self?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val returned = self != null && runCatching { appContext.startActivity(self) }.isSuccess
        Thread.sleep(600)
        val verified = MiniWindow.verify(appContext, pkg)
        ToolResult(
            mapOf(
                "packageName" to pkg,
                "state" to "completed",
                "summary" to summary,
                "notificationPosted" to notified,
                "returnedToAgentPhone" to returned,
                "windowStillPresent" to (verified != null),
                "verified" to verified,
                "nextStep" to if (verified != null) {
                    "目标窗口仍在（普通权限无法强制收起其他应用小窗），请用户手动划掉小窗；结果已通知"
                } else {
                    "小窗已收起，结果已通知"
                },
            ),
        )
    }

    add(
        "host_ui_snapshot",
        "无障碍读宿主应用控件树（Tier1 前台/分屏，或 Tier2 虚拟屏传 displayId）。" +
            "返回 nodes 的 handle/treeRevision 供 host_ui_click/input/scroll 使用；密码 text 恒为 null。" +
            "目标不在交互窗口时返回明确原因，不返回空树冒充成功。",
        SideEffect.READ_ONLY,
        mapOf(
            "packageName" to str("目标包名，可省（默认当前活动窗口）"),
            "displayId" to num("Tier2 虚拟屏 displayId，可省"),
            "maxNodes" to num("节点上限，默认 256，上限 512"),
        ),
    ) { call ->
        val service = AgentAccessibilityService.instance
            ?: return@add errorResult(
                "NEEDS_USER", "无障碍服务未启用或未连接",
                "请用户在系统设置→无障碍中启用「agent-phone 操控服务」后重试",
            )
        val maxNodes = ((call.arguments["maxNodes"] as? Number)?.toInt() ?: 256).coerceIn(1, 512)
        val displayId = (call.arguments["displayId"] as? Number)?.toInt()
        val (snapshot, reason) = service.snapshot(
            call.arguments["packageName"] as? String, displayId, maxNodes,
        )
        if (snapshot == null) {
            errorResult("NOT_READY", reason ?: "无可读窗口", "先 host_app_open 打开目标，或确认 Tier2 虚拟屏状态（tier_status）")
        } else {
            ToolResult(
                mapOf(
                    "tier" to if (snapshot.window.displayId == 0) {
                        ExecutionTier.TIER1_HOST_NATIVE.wire
                    } else {
                        ExecutionTier.TIER2_SHELL_VD.wire
                    },
                    "mode" to if (snapshot.window.displayId == 0) {
                        ExecutionMode.FOREGROUND.wire
                    } else {
                        ExecutionMode.BACKGROUND_VD.wire
                    },
                    "packageName" to snapshot.window.packageName,
                    "windowId" to snapshot.window.windowId,
                    "displayId" to snapshot.window.displayId,
                    "windowBounds" to MiniWindow.rectMap(snapshot.window.bounds),
                    "windowAreaFraction" to MiniWindow.screenSize(appContext).let { (sw, sh) ->
                        MiniWindow.areaFraction(MiniWindow.IntRect.of(snapshot.window.bounds), sw, sh)
                    },
                    "treeRevision" to snapshot.revision,
                    "nodes" to snapshot.nodes,
                    "truncated" to snapshot.truncated,
                ),
            )
        }
    }

    fun actionTool(
        name: String, description: String,
        extra: Map<String, JsonSchema> = emptyMap(),
        requiredExtra: Set<String> = emptySet(),
        run: (AgentAccessibilityService, Map<String, Any?>) -> Pair<Boolean, String>,
    ) {
        add(
            name, description, SideEffect.UI_WRITE,
            mapOf(
                "handle" to str("host_ui_snapshot 返回的节点 handle"),
                "treeRevision" to num("快照 treeRevision，防过期操作"),
                "text" to str("按文本定位节点（与 handle 二选一；host_ui_input 时为要输入的内容，定位请用 handle/resourceId）"),
                "resourceId" to str("按 resourceId 定位节点"),
            ) + extra,
            requiredExtra,
        ) { call ->
            val service = AgentAccessibilityService.instance
                ?: return@add errorResult("NEEDS_USER", "无障碍服务未启用", "启用「agent-phone 操控服务」后重试")
            val (ok, detail) = run(service, call.arguments)
            ToolResult(
                mapOf(
                    "status" to if (ok) "dispatched" else "rejected",
                    "detail" to detail,
                    "nextStep" to "host_ui_snapshot 回读页面核对结果",
                ),
                isError = !ok,
            )
        }
    }

    fun resolve(service: AgentAccessibilityService, args: Map<String, Any?>, textIsLocator: Boolean) =
        service.resolve(
            handle = args["handle"] as? String,
            text = if (textIsLocator) args["text"] as? String else null,
            resourceId = args["resourceId"] as? String,
            revision = (args["treeRevision"] as? Number)?.toLong(),
        )

    actionTool("host_ui_click", "点击宿主应用节点（handle 或 text/resourceId 定位）。动作后 host_ui_snapshot 回读。") { service, args ->
        val (node, reason) = resolve(service, args, textIsLocator = true)
        if (node == null) false to (reason ?: "节点不可用") else service.click(node)
    }
    actionTool(
        "host_ui_input", "向宿主应用可编辑节点输入 text（用 handle/resourceId 定位，text 为输入内容）。",
        requiredExtra = setOf("text"),
    ) { service, args ->
        val (node, reason) = resolve(service, args, textIsLocator = false)
        if (node == null) false to (reason ?: "节点不可用")
        else service.setText(node, args["text"] as String)
    }
    actionTool(
        "host_ui_scroll", "滑动宿主应用可滚动节点或当前窗口，direction 默认 forward。",
        extra = mapOf("direction" to str("forward 或 backward", listOf("forward", "backward"))),
    ) { service, args ->
        val forward = args["direction"] != "backward"
        val handle = args["handle"] as? String
        if (handle == null && args["text"] == null && args["resourceId"] == null) {
            service.scroll(null, forward)
        } else {
            val (node, reason) = resolve(service, args, textIsLocator = true)
            if (node == null) false to (reason ?: "节点不可用") else service.scroll(node, forward)
        }
    }
    add(
        "host_ui_back", "宿主应用执行系统返回（无障碍全局动作）。", SideEffect.UI_WRITE,
    ) {
        val service = AgentAccessibilityService.instance
            ?: return@add errorResult("NEEDS_USER", "无障碍服务未启用")
        val ok = service.back()
        ToolResult(
            mapOf("status" to if (ok) "dispatched" else "rejected", "nextStep" to "host_ui_snapshot 回读"),
            isError = !ok,
        )
    }
}
