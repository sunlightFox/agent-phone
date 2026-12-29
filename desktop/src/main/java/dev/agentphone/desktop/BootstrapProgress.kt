package dev.agentphone.desktop

import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.agentphone.contracts.BootstrapPhase
import dev.agentphone.contracts.BootstrapRetryRequest
import dev.agentphone.contracts.BootstrapState

@Composable
internal fun BootstrapProgress(
    states: List<BootstrapState>,
    onRetry: (BootstrapRetryRequest) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(modifier) {
        LazyColumn {
            items(states, key = { it.appId.value }) { state ->
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text("${state.appId.value}  ${state.phase.label()}")
                    state.progressFraction?.let { fraction ->
                        LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                    }
                    state.error?.let { error ->
                        Text(error.message, color = MaterialTheme.colorScheme.error)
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
