package dev.agentphone.desktop

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.agentphone.contracts.BootstrapPhase
import dev.agentphone.contracts.BootstrapRetryRequest
import dev.agentphone.contracts.DesktopAppearance
import dev.agentphone.contracts.DesktopCatalogSnapshot
import dev.agentphone.contracts.LaunchRequest

@Composable
fun DesktopScreen(
    snapshot: DesktopCatalogSnapshot,
    appearance: DesktopAppearance,
    onLaunch: (LaunchRequest) -> Unit,
    onRetry: (BootstrapRetryRequest) -> Unit,
) {
    SystemWallpaperHost(appearance.wallpaperMode) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val progressLimit = maxHeight / 2
            Column(Modifier.fillMaxSize()) {
                DesktopPager(
                    entries = snapshot.entries,
                    appearance = appearance,
                    // Recheck same-path repairs once settled, without restarting icon IO on every download tick.
                    iconRevision = if (snapshot.bootstrap.states.any { it.phase == BootstrapPhase.ACQUIRING }) {
                        0L
                    } else snapshot.generation,
                    onLaunch = onLaunch,
                    modifier = Modifier.fillMaxWidth().weight(1f),
                )
                if (showBootstrapArea(snapshot.bootstrap)) {
                    BootstrapProgress(
                        states = snapshot.bootstrap.states,
                        onRetry = onRetry,
                        modifier = Modifier.fillMaxWidth().heightIn(max = progressLimit),
                    )
                }
            }
        }
    }
}
