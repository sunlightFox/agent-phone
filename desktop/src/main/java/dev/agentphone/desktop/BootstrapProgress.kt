package dev.agentphone.desktop

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.agentphone.contracts.AppId
import dev.agentphone.contracts.BootstrapPhase
import dev.agentphone.contracts.BootstrapRetryRequest
import dev.agentphone.contracts.BootstrapState
import java.util.Locale
import kotlin.math.roundToInt

@Composable
internal fun BootstrapProgress(
    states: List<BootstrapState>,
    onRetry: (BootstrapRetryRequest) -> Unit,
    modifier: Modifier = Modifier,
) {
    var details by remember { mutableStateOf<BootstrapState?>(null) }
    details?.let { state ->
        val error = requireNotNull(state.error)
        val next = if (error.retryable) "请检查装入来源和设备环境，解决上述问题后点「重试」。"
            else "请核对设备兼容性及安装包中的运行时资源。"
        ErrorDetailsDialog(bootstrapDisplayName(state.appId), error.code, "${error.message}\n\n$next") {
            details = null
        }
    }
    Surface(modifier) {
        LazyColumn {
            val pending = states.filterNot { it.phase == BootstrapPhase.READY || it.phase == BootstrapPhase.USER_REMOVED }
            items(pending, key = { it.appId.value }) { state ->
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text("${state.displayName ?: bootstrapDisplayName(state.appId)}  ${state.phase.label()}")
                    if (state.phase == BootstrapPhase.ACQUIRING) {
                        state.progressFraction?.let { fraction ->
                            LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                            Text(formatDownloadProgress(fraction, state.downloadedBytes, state.totalBytes))
                        } ?: LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    state.error?.let { error ->
                        Text("[${error.code}] ${error.message}", color = MaterialTheme.colorScheme.error,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Row {
                            TextButton(onClick = { details = state }) { Text("查看全文") }
                            if (error.retryable) {
                                TextButton(onClick = { onRetry(BootstrapRetryRequest(state.appId)) }) {
                                    Text("重试")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

internal fun bootstrapDisplayName(appId: AppId): String = when (appId.value) {
    "builtin.dsh" -> "DeepSeek Harness"
    "browser.chrome" -> "Chrome"
    "market.qqdownloader" -> "应用宝"
    else -> appId.value
}

internal fun formatDownloadProgress(fraction: Float, downloadedBytes: Long?, totalBytes: Long?): String {
    val percent = (fraction.coerceIn(0f, 1f) * 100f).roundToInt()
    val size = if (downloadedBytes != null && totalBytes != null) {
        "（已下载 ${formatMegabytes(downloadedBytes)}/${formatMegabytes(totalBytes)} MB）"
    } else {
        ""
    }
    return "$percent%$size"
}

internal fun formatMegabytes(bytes: Long): String = String.format(Locale.ROOT, "%.1f", bytes / (1024.0 * 1024.0))

private fun BootstrapPhase.label(): String = when (this) {
    BootstrapPhase.PENDING -> "等待中"
    BootstrapPhase.ACQUIRING -> "获取中"
    BootstrapPhase.VERIFYING -> "校验中"
    BootstrapPhase.PREPARING -> "准备中"
    BootstrapPhase.READY -> "已就绪"
    BootstrapPhase.FAILED -> "装入失败"
    BootstrapPhase.NEEDS_USER -> "需要用户操作"
    BootstrapPhase.WAITING_NETWORK -> "等待网络"
    BootstrapPhase.USER_REMOVED -> "已移除"
}
