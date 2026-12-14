package com.classradar.app

import com.classradar.app.core.BoardOcclusionEngine as Board
import com.classradar.app.core.BoardOcclusionEngine.OcclusionBox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BoardOcclusionEngineTest {
    private val lower = OcclusionBox("lower", 0.1f, 0.2f, 0.6f, 0.7f)
    private val upper = OcclusionBox("upper", 0.3f, 0.4f, 0.9f, 0.95f)

    @Test fun normalizesCoordinatesToImageBounds() {
        assertEquals(OcclusionBox("clamped", 0f, 0f, 1f, 1f), Board.normalizeBox("clamped", -3f, -2f, 3f, 4f))
    }

    @Test fun ordersBothAxesOfReverseDrag() {
        assertEquals(lower, Board.normalizeBox(lower.id, lower.right, lower.bottom, lower.left, lower.top))
    }

    @Test fun rejectsWidthsAndHeightsBelowMinimumAfterClamping() {
        assertNull(Board.normalizeBox("thin", -0.4f, 0.1f, 0.02f, 0.5f))
        assertNull(Board.normalizeBox("short", 0.2f, -0.4f, 0.5f, 0.02f))
        assertNull(Board.normalizeBox("flat", 0.2f, 0.1f, 0.2f, 0.5f, minSide = 0f))
    }

    @Test fun acceptsMinimumWidthAndHeightAndCustomMinimum() {
        assertEquals(OcclusionBox("min", 0f, 0f, 0.025f, 0.025f), Board.normalizeBox("min", 0f, 0f, 0.025f, 0.025f))
        assertEquals(OcclusionBox("custom", 0f, 0f, 0.015f, 0.02f), Board.normalizeBox("custom", 0f, 0f, 0.015f, 0.02f, 0.01f))
    }

    @Test fun rejectsNonFiniteCoordinatesAndMinimum() {
        assertNull(Board.normalizeBox("nan", Float.NaN, 0f, 0.6f, 0.8f))
        assertNull(Board.normalizeBox("infinity", 0f, 0f, 0.6f, Float.POSITIVE_INFINITY))
        assertNull(Board.normalizeBox("nan-minimum", 0f, 0f, 1f, 1f, Float.NaN))
    }

    @Test fun hitsTopmostBoxInAnOverlapEvenWhenRevealed() {
        assertEquals(upper.id, Board.hitTest(listOf(lower, upper.copy(revealed = true)), 0.5f, 0.5f))
        assertEquals(lower.id, Board.hitTest(listOf(upper, lower), 0.5f, 0.5f))
        assertEquals(lower.id, Board.hitTest(listOf(lower, upper), 0.15f, 0.25f))
    }

    @Test fun includesBoxEdgesButRejectsOutsideAndNonFinitePoints() {
        assertEquals(lower.id, Board.hitTest(listOf(lower), lower.left, lower.bottom))
        assertEquals(lower.id, Board.hitTest(listOf(lower), lower.right, lower.top))
        assertNull(Board.hitTest(listOf(lower), lower.left - 0.001f, lower.top))
        assertNull(Board.hitTest(listOf(lower, upper), 0.5f, 1.01f))
        assertNull(Board.hitTest(listOf(lower), Float.NaN, 0.5f))
        assertNull(Board.hitTest(emptyList(), 0.5f, 0.5f))
    }

    @Test fun togglesOnlyMatchingIdWithoutMutatingInput() {
        val original = listOf(lower, upper)
        val toggled = Board.toggleReveal(original, upper.id)
        assertEquals(listOf(lower, upper.copy(revealed = true)), toggled)
        assertFalse(original[1].revealed)
        assertEquals(original, Board.toggleReveal(toggled, upper.id))
        assertEquals(original, Board.toggleReveal(original, "unknown"))
    }

    @Test fun setsAndCountsHiddenMasks() {
        val mixed = listOf(lower, upper.copy(revealed = true))
        assertEquals(1, Board.countHidden(mixed))
        val revealed = Board.setAllRevealed(mixed, true)
        assertEquals(0, Board.countHidden(revealed))
        assertTrue(revealed.all { it.revealed })
        val hidden = Board.setAllRevealed(revealed, false)
        assertEquals(2, Board.countHidden(hidden))
        assertEquals(listOf(lower, upper), hidden)
        assertEquals(0, Board.countHidden(emptyList()))
    }

    @Test fun jsonRoundTripPreservesOrderAndGeometryButDoesNotPersistRevealState() {
        val input = listOf(lower.copy(id = "lower\"\\", revealed = true), upper)
        val raw = Board.toJson(input)
        assertFalse(raw.contains("\"revealed\""))
        assertEquals(listOf(input[0].copy(revealed = false), upper), Board.fromJson("\n $raw \t"))
        assertEquals("[]", Board.toJson(emptyList()))
    }

    @Test fun rejectsMalformedJsonAndNonArrayPayloads() {
        for (raw in listOf("", "[", "[{\"id\":", "{\"id\":\"x\"}", "null", "[]garbage")) {
            assertEquals(raw, emptyList<OcclusionBox>(), Board.fromJson(raw))
        }
    }

    @Test fun loadsClampedBoxesAndSkipsInvalidItemsAndDuplicateIds() {
        val raw = """[
            null, false, "ignored", {},
            {"id":42,"left":0,"top":0,"right":1,"bottom":1},
            {"id":"backwards","left":0.8,"top":0,"right":0.5,"bottom":0.4},
            {"id":"thin","left":-1,"top":0,"right":0.009,"bottom":1},
            {"id":"short","left":0,"top":-1,"right":1,"bottom":0.009},
            {"id":"missing","left":0,"top":0,"right":1},
            {"id":"nonfinite","left":"NaN","top":0,"right":1,"bottom":1},
            {"id":"min","left":0,"top":0,"right":0.01,"bottom":0.01,"revealed":true},
            {"id":"clamped","left":-0.2,"top":0.5,"right":2,"bottom":4,"revealed":true},
            {"id":"clamped","left":0,"top":0,"right":1,"bottom":1}
        ]""".trimIndent()
        assertEquals(
            listOf(OcclusionBox("min", 0f, 0f, 0.01f, 0.01f), OcclusionBox("clamped", 0f, 0.5f, 1f, 1f)),
            Board.fromJson(raw)
        )
    }

    @Test fun invalidFloatingPointValuesDoNotBreakSerializationOfOtherBoxes() {
        assertEquals(listOf(upper), Board.fromJson(Board.toJson(listOf(lower.copy(left = Float.NaN), upper))))
    }
}
