package com.classradar.app

import com.classradar.app.core.FloatingSnapEngine
import com.classradar.app.core.OverlayBounds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FloatingSnapEngineTest {
    @Test fun snapsLeft() {
        assertEquals(OverlayBounds(12, 100), snap(50, 100))
    }

    @Test fun snapsRight() {
        assertEquals(OverlayBounds(248, 100), snap(220, 100))
    }

    @Test fun midpointTiesGoLeft() {
        assertEquals(12, snap(130, 100).x)
        assertEquals(248, snap(131, 100).x)
    }

    @Test fun staysBelowStatusBar() {
        assertEquals(36, snap(0, -20).y)
    }

    @Test fun staysAboveNavigationBar() {
        assertEquals(540, snap(355, 700).y)
    }

    @Test fun expandedPanelIsPulledInsideBothEdges() {
        assertEquals(
            OverlayBounds(48, 376),
            FloatingSnapEngine.clampOnResize(248, 540, 300, 220, 360, 640, 12, 24, 32)
        )
    }

    @Test fun resizeKeepsAlreadySafePosition() {
        assertEquals(
            OverlayBounds(36, 100),
            FloatingSnapEngine.clampOnResize(36, 100, 300, 220, 360, 640, 12, 24, 32)
        )
    }

    @Test fun oversizedOrExactFitViewsUseSafeOrigin() {
        assertEquals(
            OverlayBounds(0, 24),
            FloatingSnapEngine.snapToEdge(300, 400, 360, 584, 360, 640, 12, 24, 32)
        )
        assertEquals(
            OverlayBounds(0, 24),
            FloatingSnapEngine.clampOnResize(300, 400, 420, 650, 360, 640, 12, 24, 32)
        )
    }

    @Test fun tinyClearanceReducesMarginsRatherThanOverflowing() {
        assertEquals(
            OverlayBounds(5, 29),
            FloatingSnapEngine.snapToEdge(0, 0, 350, 574, 360, 640, 12, 24, 32)
        )
    }

    @Test fun nonPositiveDimensionsAndInvalidSafeAreasNeverThrow() {
        assertEquals(
            OverlayBounds(348, 596),
            FloatingSnapEngine.snapToEdge(355, 700, 0, -5, 360, 640, 12, 24, 32)
        )
        assertEquals(
            OverlayBounds(0, 0),
            FloatingSnapEngine.clampOnResize(40, 40, 0, 0, 0, -10, -5, 24, 32)
        )
        assertEquals(
            OverlayBounds(180, 640),
            FloatingSnapEngine.clampOnResize(Int.MIN_VALUE, Int.MAX_VALUE, 0, 0, 360, 640, Int.MAX_VALUE, 700, 700)
        )
    }

    @Test fun decibelLevelHasFloorCeilingAndQuietRange() {
        assertEquals(0f, FloatingSnapEngine.normalizeDbBarLevel(Int.MIN_VALUE), 0f)
        assertEquals(0f, FloatingSnapEngine.normalizeDbBarLevel(20), 0f)
        assertTrue(FloatingSnapEngine.normalizeDbBarLevel(25) in 0f..0.08f)
        assertEquals(1f, FloatingSnapEngine.normalizeDbBarLevel(95), 0f)
        assertEquals(1f, FloatingSnapEngine.normalizeDbBarLevel(Int.MAX_VALUE), 0f)
    }

    @Test fun decibelLevelIsMonotonicAndBounded() {
        val levels = (-100..200).map(FloatingSnapEngine::normalizeDbBarLevel)
        assertTrue(levels.all { it in 0f..1f })
        assertTrue(levels.zipWithNext().all { (a, b) -> a <= b })
    }

    private fun snap(x: Int, y: Int): OverlayBounds =
        FloatingSnapEngine.snapToEdge(x, y, 100, 56, 360, 640, 12, 24, 32)
}
