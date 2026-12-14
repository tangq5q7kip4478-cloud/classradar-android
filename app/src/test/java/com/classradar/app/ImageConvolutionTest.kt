package com.classradar.app

import com.classradar.app.core.ImageConvolution
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ImageConvolutionTest {
    @Test
    fun constantImageStaysConstantUnderSharpenAndHasNoEdges() {
        val gray = IntArray(5) { 117 }
        for (kernel in listOf(ImageConvolution.SHARPEN_KERNEL, ImageConvolution.CROSS_SHARPEN_KERNEL)) {
            assertArrayEquals(gray, ImageConvolution.apply(gray, 1, 5, kernel))
        }
        assertArrayEquals(IntArray(5), ImageConvolution.apply(gray, 1, 5, ImageConvolution.EDGE_KERNEL))
    }

    @Test
    fun borderRepeatsNearestPixelAndPreservesWeightOrientation() {
        val gray = intArrayOf(10, 20, 30, 40)
        val topRightOnly = listOf(0, 0, 1, 0, 0, 0, 0, 0, 0)
        val pixel = ImageConvolution.inspect(gray, 2, 2, topRightOnly, 0, 0)
        assertEquals(listOf(10, 10, 20, 10, 10, 20, 30, 30, 40), pixel.values)
        assertEquals(20, pixel.rawValue)
        assertArrayEquals(intArrayOf(20, 20, 20, 20), ImageConvolution.apply(gray, 2, 2, topRightOnly))
    }

    @Test
    fun inspectionRetainsSignedSumBeforeClampingAndMatchesImageOutput() {
        val gray = intArrayOf(0, 0, 0, 0, 255, 0, 0, 0, 0)
        val kernel = ImageConvolution.EDGE_KERNEL
        val expectedRaw = intArrayOf(-255, -255, -255, -255, 2040, -255, -255, -255, -255)
        val filtered = ImageConvolution.apply(gray, 3, 3, kernel)
        expectedRaw.forEachIndexed { index, raw ->
            val pixel = ImageConvolution.inspect(gray, 3, 3, kernel, index % 3, index / 3)
            assertEquals(raw, pixel.rawValue)
            assertEquals(raw.coerceIn(0, 255), pixel.outputValue)
            assertEquals(pixel.outputValue, filtered[index])
        }
    }

    @Test
    fun rejectsInvalidBuffersKernelsAndCoordinates() {
        val gray = intArrayOf(128)
        val kernel = ImageConvolution.EDGE_KERNEL
        assertThrows(IllegalArgumentException::class.java) {
            ImageConvolution.apply(gray, Int.MAX_VALUE, Int.MAX_VALUE, kernel)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ImageConvolution.apply(intArrayOf(256), 1, 1, kernel)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ImageConvolution.apply(gray, 1, 1, listOf(1))
        }
        assertThrows(IllegalArgumentException::class.java) {
            ImageConvolution.apply(gray, 1, 1, List(9) { Int.MAX_VALUE })
        }
        assertThrows(IllegalArgumentException::class.java) {
            ImageConvolution.inspect(gray, 1, 1, kernel, 1, 0)
        }
    }
}
