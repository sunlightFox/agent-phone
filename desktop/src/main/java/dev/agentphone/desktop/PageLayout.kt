package dev.agentphone.desktop

import dev.agentphone.contracts.BootstrapSnapshot
import dev.agentphone.contracts.DesktopEntry

internal fun showBootstrapArea(snapshot: BootstrapSnapshot): Boolean = !snapshot.isComplete

internal fun rowsForHeight(availableHeight: Int, cellHeight: Int, hostRows: Int?): Int {
    require(cellHeight > 0)
    val fittingRows = (availableHeight / cellHeight).coerceAtLeast(1)
    return hostRows?.coerceIn(1, fittingRows) ?: fittingRows
}

internal data class PageLayout(val columns: Int, val rows: Int) {
    init {
        require(columns in 1..12 && rows in 1..Int.MAX_VALUE / columns)
    }

    val capacity: Int = columns * rows

    fun pageCount(entryCount: Int): Int =
        if (entryCount == 0) 1 else 1 + (entryCount - 1) / capacity

    fun clampPage(page: Int, entryCount: Int): Int =
        page.coerceIn(0, pageCount(entryCount) - 1)

    fun entriesOnPage(entries: List<DesktopEntry>, page: Int): List<DesktopEntry> {
        val start = clampPage(page, entries.size) * capacity
        return entries.subList(start, start + minOf(capacity, entries.size - start))
    }

    /** 重新分页时跟随原页首项，若该项已删除则保留最近的有效页。 */
    fun pageFor(entries: List<DesktopEntry>, anchorId: String?, previousPage: Int): Int {
        val index = if (anchorId == null) -1 else entries.indexOfFirst { it.appId.value == anchorId }
        return if (index >= 0) index / capacity else clampPage(previousPage, entries.size)
    }
}
