package com.classradar.app

import com.classradar.app.core.BoardPerspectiveEngine as Board
import com.classradar.app.core.BoardPerspectiveEngine.EnhanceMode
import com.classradar.app.core.BoardPerspectiveEngine.Point2D
import com.classradar.app.core.BoardPerspectiveEngine.Quad
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class BoardPerspectiveEngineTest {
    private val q = Board.defaultQuad()
    private fun gray(level: Int) = 0xff000000.toInt() or (level * 0x010101)

    @Test fun defaultFrameAndEitherWindingAreConvex() {
        assertEquals(Point2D(0.08f, 0.08f), q.tl)
        assertTrue(Board.isValidConvexQuad(q))
        assertTrue(Board.isValidConvexQuad(Quad(q.tl, q.bl, q.br, q.tr)))
    }

    @Test fun rejectsBowTieAndConcaveFrame() {
        assertFalse(Board.isValidConvexQuad(q.copy(br = q.bl, bl = q.br)))
        assertFalse(Board.isValidConvexQuad(q.copy(br = Point2D(0.2f, 0.2f))))
    }

    @Test fun rejectsDegenerateOrUndersizedFrames() {
        assertFalse(Board.isValidConvexQuad(q.copy(tr = q.tl)))
        assertFalse(Board.isValidConvexQuad(q.copy(tr = Point2D(Float.NaN, 0f))))
        val small = Quad(Point2D(0f, 0f), Point2D(0.1f, 0f), Point2D(0.1f, 0.1f), Point2D(0f, 0.1f))
        assertFalse(Board.isValidConvexQuad(small))
        assertTrue(Board.isValidConvexQuad(small, 0.009f))
    }

    @Test fun clampsDraggedCornerToPhoto() {
        assertEquals(q.copy(bl = Point2D(0f, 1f)), Board.clampMoveCorner(q, 3, Point2D(-3f, 9f)))
    }

    @Test fun illegalDragKeepsLastValidQuad() {
        assertSame(q, Board.clampMoveCorner(q, 0, Point2D(1f, 1f)))
        assertSame(q, Board.clampMoveCorner(q, 2, q.tr))
        assertSame(q, Board.clampMoveCorner(q, 4, q.tl))
    }

    @Test fun scalesLongestEdgeAndLimitsMinimum() {
        val full = Board.defaultQuad(0f)
        assertEquals(1800 to 900, Board.computeOutputSize(4000, 2000, full))
        assertEquals(64 to 300, Board.computeOutputSize(10, 1000, full, 300))
        assertEquals(1000 to 500, Board.computeOutputSize(1000, 500, full.copy(tl = Point2D(.1f, .2f))))
    }

    @Test fun accountsForSlopeInSourcePixels() {
        val tilted = Board.defaultQuad(0f).copy(tr = Point2D(1f, .5f))
        assertEquals(500 to 600, Board.computeOutputSize(400, 600, tilted))
    }

    @Test fun clockwiseReordersCornersAndFourTurnsAreBitExact() {
        val original = q.copy(tl = Point2D(0.013245f, 0.141f), br = Point2D(.75f, .88f))
        val rotated = Board.rotateQuadCw90(original)
        assertEquals(Point2D(1f - original.tl.y, original.tl.x), rotated.tr)
        var current = original
        repeat(4) { current = Board.rotateQuadCw90(current) }
        assertEquals(original, current)
        assertEquals(original.corners().map { it.x.toBits() }, current.corners().map { it.x.toBits() })
    }

    @Test fun detectsDarkBoardWithInteriorWritingAfterDownsampling() {
        val frame = IntArray(800 * 500) {
            val x = it % 800
            val y = it / 800
            if (x in 120 until 680 && y in 100 until 400 && y != 201) 35 else 220
        }
        val result = Board.detectInitialQuad(frame, 800, 500)
        assertTrue(Board.isValidConvexQuad(result))
        assertEquals(.15f, result.tl.x, .02f)
        assertEquals(.2f, result.tl.y, .02f)
        assertEquals(.85f, result.br.x, .02f)
        assertEquals(.8f, result.br.y, .02f)
    }

    @Test fun flatIncompleteOrTinyFrameFallsBack() {
        assertEquals(q, Board.detectInitialQuad(IntArray(8000) { 110 }, 100, 80))
        assertEquals(q, Board.detectInitialQuad(IntArray(9), 100, 80))
        val small = IntArray(8000) { if (it % 100 in 25..40 && it / 100 in 25..40) 255 else 0 }
        assertEquals(q, Board.detectInitialQuad(small, 100, 80))
    }

    @Test fun originalDoesNotCopyOrAlterPixels() {
        val pixels = intArrayOf(gray(80), gray(170))
        assertSame(pixels, Board.enhancePixels(pixels, 2, 1, EnhanceMode.ORIGINAL))
    }

    @Test fun paperBrightensBackgroundAndDarkensInkWithoutLosingColor() {
        val pixels = intArrayOf(gray(55), gray(182), 0x80e02a2a.toInt(), gray(182))
        val out = Board.enhancePixels(pixels, 2, 2, EnhanceMode.WHITEBOARD)
        assertTrue(Board.luminance(out[0]) < 55)
        assertTrue(Board.luminance(out[1]) > 182)
        assertTrue((out[2] ushr 16 and 255) - (out[2] and 255) > 120)
        assertEquals(128, out[2] ushr 24)
        assertEquals(gray(55), pixels[0])
    }

    @Test fun chalkIncreasesStrokeContrastAndSoftensGlare() {
        val pixels = intArrayOf(gray(44), gray(44), gray(170), gray(255))
        val out = Board.enhancePixels(pixels, 2, 2, EnhanceMode.CHALKBOARD)
        assertTrue(Board.luminance(out[0]) < 44)
        assertTrue(Board.luminance(out[2]) > 170)
        assertTrue(Board.luminance(out[3]) < 255)
    }
}
