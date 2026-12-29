package dev.agentphone.app

import dev.agentphone.bridge.*
import dev.agentphone.catalog.BuiltInApps
import dev.agentphone.catalog.InstallFailure
import dev.agentphone.catalog.MarketDriver
import java.util.UUID

/** 应用宝文案和资源 ID 尚未经真机核验。任何步骤都不向宿主派发操作。 */
internal class AndroidMarketDriver(
    private val sessions: OffscreenSessionManager,
    private val guest: GuestBridge,
) : MarketDriver {
    override fun openAndDownload(displayName: String, packageName: String, timeoutMillis: Long) =
        openAndDownload(displayName, packageName, timeoutMillis) {}

    override fun openAndDownload(displayName: String, packageName: String, timeoutMillis: Long,
        onSearching: () -> Unit): InstallFailure? {
        val started = System.nanoTime()
        val opened = sessions.open(OpenSessionRequest(BuiltInApps.QQ_DOWNLOADER.appId, minOf(15_000, timeoutMillis)))
        val session = opened.value ?: return InstallFailure(opened.code?.name ?: "ENGINE_UNAVAILABLE",
            "打开应用宝失败，${opened.message ?: "离屏窗口不可用"}", opened.code == ErrorCode.NEEDS_USER)
        return try {
            onSearching()
            Search(session.lease, started, timeoutMillis).run(displayName)
            null
        } catch (e: InstallFailure) {
            e
        } finally {
            sessions.close(session.lease, 2_000)
        }
    }

    private inner class Search(val lease: SessionLease, val start: Long, val timeout: Long) {
        private var step = "打开应用宝"
        private var deadline = 0L

        private fun elapsed() = (System.nanoTime() - start) / 1_000_000
        private fun budget(): Long = (deadline - elapsed()).also {
            if (it <= 0) stop("MARKET_STEP_TIMEOUT", "未观察到唯一目标或预期变化")
        }

        private fun stop(code: String, reason: String, user: Boolean = true): Nothing =
            throw InstallFailure(code, "$step，$reason", needsUser = user)

        private fun read(): TreeSnapshot {
            val nodes = mutableListOf<UiNode>()
            var cursor: String? = null
            var page: TreeSnapshot
            do {
                val result = guest.inspect(InspectRequest(lease, cursor = cursor, maxNodes = 512), minOf(1000L, budget()))
                page = result.value ?: stop(result.code?.name ?: "NOT_READY", result.message ?: "无法读取控件树", false)
                nodes += page.nodes
                cursor = page.continuationCursor
            } while (cursor != null)
            val visible = nodes.filter { it.visible }
            if (visible.any { it.password || it.text in setOf("同意并继续", "立即登录", "允许", "确认支付", "验证码") }) {
                stop("NEEDS_USER", "需要用户授权或确认")
            }
            return page.copy(nodes = visible, truncated = false, continuationCursor = null)
        }

        private fun waitFor(label: String, match: (List<UiNode>) -> List<UiNode>): Pair<TreeSnapshot, UiNode> {
            step = label
            deadline = minOf(timeout, elapsed() + 8_000)
            while (true) {
                val tree = read()
                val choices = match(tree.nodes)
                if (choices.size > 1) stop("AMBIGUOUS_NODE", "存在多个候选项")
                choices.singleOrNull()?.let { return tree to it }
                Thread.sleep(minOf(100L, budget()))
            }
        }

        private fun act(target: Pair<TreeSnapshot, UiNode>, action: UiAction = UiAction.Click) {
            val (tree, node) = target
            var control = node
            if (action == UiAction.Click) {
                val indexed = tree.nodes.associateBy { it.handle }
                while (UiActionKind.CLICK !in control.availableActions) {
                    budget()
                    control = control.parentHandle?.let { indexed[it] } ?: stop("UNSUPPORTED_SEMANTICS", "目标无点击动作")
                }
            }
            if (!control.enabled || control.password) stop("UNSUPPORTED_SEMANTICS", "目标不可操作")
            val result = guest.perform(UiActionRequest(lease, tree.windowId, tree.treeRevision, control.handle,
                UUID.randomUUID().toString(), action, minOf(1_500L, budget())))
            when (result) {
                is ActionResult.UnknownOutcome -> stop("UNKNOWN_OUTCOME", result.detail, false)
                is ActionResult.Rejected -> stop(result.code.name, result.detail)
                is ActionResult.Verified, is ActionResult.DispatchedUnverified -> Unit // Require the next read-back.
            }
        }

        fun run(name: String) {
            val entry = waitFor("查找搜索入口") { nodes ->
                nodes.filter { it.text == "搜索" || it.contentDescription == "搜索" ||
                    it.resourceId in setOf("search_bar", "search_entry", "search_box") }
            }
            act(entry)
            val field = waitFor("确认搜索框") { nodes ->
                nodes.filter { it.editable && it.enabled && !it.password && UiActionKind.SET_TEXT in it.availableActions }
            }
            act(field, UiAction.SetText(name))
            waitFor("回读搜索词") { nodes -> nodes.filter { it.editable && it.text == name } }
            val row = waitFor("查找应用行 $name") { nodes ->
                nodes.filter { !it.editable && it.text == name }
            }
            act(row)
            val downloadTarget = waitFor("确认 $name 详情与下载入口") { nodes ->
                if (nodes.any { it.editable && it.text == name } || nodes.count { it.text == name } != 1) emptyList()
                else nodes.filter { it.text == "安装" || it.text == "下载" }
            }
            fun signals(nodes: List<UiNode>) = nodes.filter {
                it.text in setOf("下载中", "暂停", "正在下载", "正在安装") ||
                    it.text?.matches(Regex("""\d{1,3}%""")) == true
            }
            val previous = signals(downloadTarget.first.nodes).map { it.text }.toSet()
            act(downloadTarget)
            waitFor("确认 $name 下载开始") { nodes ->
                if (nodes.count { it.text == name } != 1 || nodes.any { it.text == "安装" || it.text == "下载" }) emptyList()
                else signals(nodes).filter { it.text !in previous }
            }
        }
    }
}
