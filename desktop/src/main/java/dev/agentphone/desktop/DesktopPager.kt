package dev.agentphone.desktop

import android.util.Log
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import dev.agentphone.contracts.DesktopAppearance
import dev.agentphone.contracts.DesktopEntry
import dev.agentphone.contracts.LaunchRequest

internal val iconLabelGap = 4.dp

@Composable
internal fun DesktopPager(
    entries: List<DesktopEntry>,
    appearance: DesktopAppearance,
    onLaunch: (LaunchRequest) -> Unit,
    modifier: Modifier = Modifier,
    iconRevision: Long = 0L,
) {
    val labelStyle = MaterialTheme.typography.labelMedium
    val labelHeight = rememberTextMeasurer().measure("国Ag", style = labelStyle, maxLines = 1).size.height
    val iconSize = appearance.iconSizeDp.dp
    val cellHeight = with(LocalDensity.current) {
        iconSize.roundToPx() + iconLabelGap.roundToPx() + labelHeight + 12.dp.roundToPx()
    }
    BoxWithConstraints(modifier) {
        val rows = rowsForHeight(constraints.maxHeight, cellHeight, appearance.rows)
        val layout = PageLayout(appearance.columns, rows)
        val pager = rememberPagerState { layout.pageCount(entries.size) }
        var anchorId by rememberSaveable { mutableStateOf<String?>(null) }

        LaunchedEffect(appearance.rows, rows) {
            if (appearance.rows != null && rows != appearance.rows) {
                Log.d("DesktopPager", "可用高度限制行数：${appearance.rows} -> $rows")
            }
        }
        LaunchedEffect(layout, entries) {
            val target = layout.pageFor(entries, anchorId, pager.currentPage)
            if (pager.currentPage != target) pager.scrollToPage(target)
            snapshotFlow { pager.settledPage }.collect { page ->
                val visible = layout.entriesOnPage(entries, page)
                if (visible.none { it.appId.value == anchorId }) {
                    anchorId = visible.firstOrNull()?.appId?.value
                }
            }
        }

        HorizontalPager(state = pager, modifier = Modifier.fillMaxSize()) { page ->
            val items = layout.entriesOnPage(entries, page)
            Column(Modifier.fillMaxSize()) {
                // 空格只占位，不参与点击或辅助功能。
                for (row in 0 until rows) {
                    val start = row * layout.columns
                    if (start >= items.size) {
                        Spacer(Modifier.weight((rows - row).toFloat()))
                        break
                    }
                    Row(Modifier.fillMaxWidth().weight(1f)) {
                        val count = minOf(layout.columns, items.size - start)
                        for (index in start until start + count) {
                            val entry = items[index]
                            key(entry.appId.value) {
                                DesktopAppCell(
                                    entry = entry,
                                    iconSize = iconSize,
                                    iconRevision = iconRevision,
                                    labelStyle = labelStyle,
                                    onLaunch = onLaunch,
                                    modifier = Modifier.weight(1f).fillMaxHeight(),
                                )
                            }
                        }
                        if (count < layout.columns) {
                            Spacer(Modifier.weight((layout.columns - count).toFloat()))
                        }
                    }
                }
            }
        }
    }
}
