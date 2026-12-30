package dev.agentphone.app

import dev.agentphone.app.tier.MiniWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MiniWindowTest {
    // 小米 14 级屏幕 1200x2670
    private val sw = 1200
    private val sh = 2670

    @Test fun defaultBoundsAreSmallAndBottomRight() {
        val b = MiniWindow.computeBounds(sw, sh)
        assertEquals(sw, b.right)
        assertEquals(sh, b.bottom)
        assertTrue(MiniWindow.isMini(b, sw, sh))
        assertTrue(MiniWindow.areaFraction(b, sw, sh) < 0.20f)
    }

    @Test fun fractionsClampToSystemFloor() {
        val b = MiniWindow.computeBounds(sw, sh, widthFraction = 0.01f, heightFraction = 0.01f)
        assertEquals((sw * MiniWindow.MIN_WIDTH_FRACTION).toInt(), b.width)
        assertEquals((sh * MiniWindow.MIN_HEIGHT_FRACTION).toInt(), b.height)
    }

    @Test fun halfEdgeProtrudesAndCountsVisibleAreaOnly() {
        val b = MiniWindow.computeBounds(sw, sh, edge = MiniWindow.Edge.RIGHT_HALF)
        assertTrue(b.right > sw)
        val full = MiniWindow.computeBounds(sw, sh, edge = MiniWindow.Edge.RIGHT)
        assertTrue(
            MiniWindow.areaFraction(b, sw, sh) < MiniWindow.areaFraction(full, sw, sh),
        )
    }

    @Test fun fullscreenIsNotMini() {
        val full = MiniWindow.IntRect(0, 0, sw, sh)
        assertEquals(1f, MiniWindow.areaFraction(full, sw, sh), 0.001f)
        assertFalse(MiniWindow.isMini(full, sw, sh))
    }

    @Test fun offscreenBoundsHaveZeroVisibleArea() {
        val gone = MiniWindow.IntRect(sw + 10, 0, sw + 400, 800)
        assertEquals(0f, MiniWindow.areaFraction(gone, sw, sh), 0.001f)
    }
}
