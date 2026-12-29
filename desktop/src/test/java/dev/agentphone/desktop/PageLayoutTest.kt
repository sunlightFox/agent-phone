package dev.agentphone.desktop

import dev.agentphone.contracts.AppId
import dev.agentphone.contracts.DesktopEntry
import dev.agentphone.contracts.IconSource
import org.junit.Assert.assertEquals
import org.junit.Test

class PageLayoutTest {
    private fun entries(count: Int) = List(count) { index ->
        DesktopEntry(AppId("item.$index"), "Item $index", IconSource.Placeholder, index)
    }

    @Test
    fun rowAndPageBoundariesPreserveOrderAndLeaveOneBlankPageWhenEmpty() {
        for (columns in listOf(4, 5)) {
            for ((height, expectedRows) in listOf(239 to 2, 400 to 5)) {
                val rows = rowsForHeight(height, cellHeight = 80, hostRows = null)
                val layout = PageLayout(columns, rows)
                val capacity = columns * expectedRows
                assertEquals(expectedRows, rows)
                assertEquals(capacity, layout.capacity)

                val cases = mapOf(
                    0 to listOf(0),
                    1 to listOf(1),
                    columns - 1 to listOf(columns - 1),
                    columns to listOf(columns),
                    columns + 1 to listOf(columns + 1),
                    capacity - 1 to listOf(capacity - 1),
                    capacity to listOf(capacity),
                    capacity + 1 to listOf(capacity, 1),
                    2 * capacity to listOf(capacity, capacity),
                    2 * capacity + 1 to listOf(capacity, capacity, 1),
                )
                for ((count, sizes) in cases) {
                    val input = entries(count)
                    val pages = List(layout.pageCount(count)) { layout.entriesOnPage(input, it) }
                    val case = "columns=$columns rows=$rows count=$count"
                    assertEquals(case, sizes, pages.map { it.size })
                    assertEquals(case, input, pages.flatten())
                    assertEquals(case, 0, layout.clampPage(-1, count))
                    assertEquals(case, sizes.lastIndex, layout.clampPage(20, count))
                }
            }
        }
    }

    @Test
    fun hostRowsAreLimitedByHeightAndScaledCellSize() {
        assertEquals(1, rowsForHeight(0, 80, null))
        assertEquals(1, rowsForHeight(79, 80, 6))
        assertEquals(3, rowsForHeight(480, 80, 3))
        assertEquals(6, rowsForHeight(480, 80, 8))
        assertEquals(5, rowsForHeight(479, 80, 8))
        assertEquals(4, rowsForHeight(480, 100, 8))
    }

    @Test
    fun reflowKeepsTheAnchorAndDeletionClampsToTheLastRemainingPage() {
        val input = entries(33)
        val initial = PageLayout(4, 4)
        val anchor = initial.entriesOnPage(input, 2).first().appId.value
        val rotated = PageLayout(5, rowsForHeight(240, 80, null))
        assertEquals(2, rotated.pageFor(input, anchor, 2))
        val withProgress = PageLayout(5, rowsForHeight(160, 80, null))
        assertEquals(3, withProgress.pageFor(input, anchor, 2))
        assertEquals(2, withProgress.pageFor(input.drop(4), anchor, 3))
        assertEquals(1, initial.pageFor(input.dropLast(1), anchor, 2))
        assertEquals(0, initial.pageFor(emptyList(), anchor, 2))
    }
}
