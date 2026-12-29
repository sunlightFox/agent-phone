package dev.agentphone.contracts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class DesktopCatalogSnapshotTest {
    private val bootstrap = BootstrapSnapshot(emptyList())
    private val first = DesktopEntry(AppId("z"), "Z", IconSource.Placeholder, 0)
    private val second = DesktopEntry(AppId("a"), "A", IconSource.BuiltIn("icon"), 1)
    private val third = DesktopEntry(AppId("b"), "B", IconSource.PackageIcon("example.b"), 1)

    @Test
    fun snapshotSortsByOrderThenIdAndCannotBeMutated() {
        val source = mutableListOf(third, first, second)
        val snapshot = DesktopCatalogSnapshot(0, source, bootstrap)
        source.clear()
        assertEquals(listOf(first, second, third), snapshot.entries)
        assertThrows(UnsupportedOperationException::class.java) {
            (snapshot.entries as MutableList).clear()
        }
    }

    @Test
    fun rejectsNegativeGenerationDuplicateIdAndBlankName() {
        assertThrows(IllegalArgumentException::class.java) { DesktopCatalogSnapshot(-1, emptyList(), bootstrap) }
        assertThrows(IllegalArgumentException::class.java) {
            DesktopCatalogSnapshot(1, listOf(first, first.copy(sortOrder = 2)), bootstrap)
        }
        assertThrows(IllegalArgumentException::class.java) { first.copy(displayName = "  ") }
    }

    @Test
    fun trackedItemsMayAppearOnlyWhenReady() {
        for (phase in listOf(BootstrapPhase.PREPARING, BootstrapPhase.USER_REMOVED)) {
            val pending = BootstrapSnapshot(listOf(BootstrapState(first.appId, phase)))
            assertThrows(IllegalArgumentException::class.java) {
                DesktopCatalogSnapshot(1, listOf(first), pending)
            }
        }
        val ready = BootstrapSnapshot(listOf(BootstrapState(first.appId, BootstrapPhase.READY)))
        val snapshot = DesktopCatalogSnapshot(2, listOf(first, second), ready)
        assertEquals(listOf(first, second), snapshot.entries)
    }
}
