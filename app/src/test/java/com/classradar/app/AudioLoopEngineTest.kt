package com.classradar.app

import com.classradar.app.core.AudioLoopEngine as Loop
import com.classradar.app.core.AudioLoopEngine.LoopRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioLoopEngineTest {
    @Test fun swapsAndClampsWithoutEnabling() {
        assertEquals(LoopRange(0, 8000, false), Loop.normalize(9000, -500, 8000, false))
        assertEquals(LoopRange(2000, 6000), Loop.normalize(6000, 2000, 8000))
    }

    @Test fun extendsCollapsedRangesAtBothEdges() {
        assertEquals(2000, Loop.MIN_SPAN_MS)
        assertEquals(LoopRange(0, 2000), Loop.normalize(0, 0, 2000))
        assertEquals(LoopRange(3000, 5000), Loop.normalize(4900, 5000, 5000))
        assertEquals(LoopRange(700, 2700), Loop.normalize(700, 900, 5000))
    }

    @Test fun shortRecordingsAreNotLoopable() {
        for (duration in listOf(-1, 0, 1999)) {
            assertNull(Loop.normalize(0, 4000, duration))
            assertNull(Loop.anchorWindow(1, duration))
        }
    }

    @Test fun windowAtStartSlidesRight() {
        assertEquals(LoopRange(0, 30000), Loop.anchorWindow(1, 60000))
    }

    @Test fun windowInMiddleKeepsAnchorOffset() {
        assertEquals(LoopRange(72000, 102000), Loop.anchorWindow(82, 120000))
        assertEquals(LoopRange(7000, 14000), Loop.anchorWindow(10, 60000, 3, 4))
    }

    @Test fun windowAtEndSlidesLeft() {
        assertEquals(LoopRange(30000, 60000), Loop.anchorWindow(59, 60000))
        assertEquals(LoopRange(30000, 60000), Loop.anchorWindow(Int.MAX_VALUE, 60000))
    }

    @Test fun windowUsesAllOfShortTrack() {
        assertEquals(LoopRange(0, 21234), Loop.anchorWindow(5, 21234))
        assertEquals(LoopRange(0, 2000), Loop.anchorWindow(0, 2000))
    }

    @Test fun wrapThresholdIsInclusiveOnlyWhenEnabled() {
        val range = LoopRange(2000, 9000)
        assertFalse(Loop.shouldWrap(8879, range))
        assertTrue(Loop.shouldWrap(8880, range))
        assertTrue(Loop.shouldWrap(9021, range))
        assertFalse(Loop.shouldWrap(9021, range.copy(enabled = false)))
        assertFalse(Loop.shouldWrap(9021, null))
    }

    @Test fun labelUsesPaddedMinutesAndSeconds() {
        assertEquals("A 01:12 ⇄ B 01:42 · 30s", Loop.formatRangeLabel(LoopRange(72000, 102000)))
    }
}
