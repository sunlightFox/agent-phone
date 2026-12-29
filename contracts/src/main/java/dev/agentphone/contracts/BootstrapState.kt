package dev.agentphone.contracts

import java.util.Collections

/** bootstrap 发布给 catalog 和 desktop 的单项装入阶段。用户删除后不再自动装入。 */
enum class BootstrapPhase {
    PENDING,
    ACQUIRING,
    VERIFYING,
    PREPARING,
    READY,
    FAILED,
    NEEDS_USER,
    WAITING_NETWORK,
    USER_REMOVED,
}

/** bootstrap 实际采用的装入来源。 */
enum class BootstrapSource {
    PREINSTALLED_PACKAGE,
    LOCAL_RUNTIME,
    HOST_REFERENCE,
    OFFICIAL_DOWNLOAD,
}

/** bootstrap 向 desktop 提供的阻塞原因及该项能否重试的标记。 */
data class BootstrapError(val code: String, val message: String, val retryable: Boolean)

/**
 * bootstrap 按 AppId 发布单项进度，供 desktop 临时装入区展示。
 * 只有已知 [totalBytes] 才能报告 [progressFraction]，未知进度用 null。
 * FAILED、NEEDS_USER、WAITING_NETWORK 必须带 [error]。尝试次数从 0 开始。
 * 预装包在首启校验通过后直接进入 READY，不进入 NEEDS_USER。校验失败应报告可重试的
 * FAILED，不能伪造 READY 状态。
 */
data class BootstrapState(
    val appId: AppId,
    val phase: BootstrapPhase,
    val progressFraction: Float? = null,
    val downloadedBytes: Long? = null,
    val totalBytes: Long? = null,
    val error: BootstrapError? = null,
    val attempt: Int = 0,
    val source: BootstrapSource = BootstrapSource.HOST_REFERENCE,
    val displayName: String? = null,
) {
    init {
        require(totalBytes == null || totalBytes > 0) { "totalBytes must be positive" }
        require(downloadedBytes == null || downloadedBytes >= 0) { "downloadedBytes must be non-negative" }
        require(progressFraction == null || (totalBytes != null && progressFraction in 0f..1f)) {
            "progressFraction requires totalBytes and must be in 0..1"
        }
        require(attempt >= 0) { "attempt must be non-negative" }
        when (phase) {
            BootstrapPhase.FAILED, BootstrapPhase.NEEDS_USER, BootstrapPhase.WAITING_NETWORK ->
                requireNotNull(error) { "$phase requires an error" }
            else -> Unit
        }
    }
}

/**
 * bootstrap 交给 catalog 的不可修改快照。按输入顺序保留状态，每个 AppId 仅出现一次。
 * desktop 在没有待装入项时撤去临时区域，包括空列表和全部 READY 或 USER_REMOVED 的情况。
 */
class BootstrapSnapshot(states: List<BootstrapState>) {
    val states: List<BootstrapState> = Collections.unmodifiableList(states.toList())
    private val byAppId = this.states.associateBy { it.appId }

    init {
        require(byAppId.size == this.states.size) { "Duplicate bootstrap AppId" }
    }

    fun stateFor(appId: AppId): BootstrapState? = byAppId[appId]

    val isComplete: Boolean = this.states.all {
        it.phase == BootstrapPhase.READY || it.phase == BootstrapPhase.USER_REMOVED
    }
}

/** desktop 经 app 交给 bootstrap 的单项重试请求，其他项不受影响。 */
data class BootstrapRetryRequest(val appId: AppId)
