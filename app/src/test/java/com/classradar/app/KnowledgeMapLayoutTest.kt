package com.classradar.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeMapLayoutTest {

    private fun boxesOverlapWithDrift(
        a: StarMapLayout.Box,
        b: StarMapLayout.Box,
        driftX: Int = 3,
        driftY: Int = 2
    ): Boolean {
        val ax1 = a.left - driftX
        val ay1 = a.top - driftY
        val ax2 = a.right + driftX
        val ay2 = a.bottom + driftY

        val bx1 = b.left - driftX
        val by1 = b.top - driftY
        val bx2 = b.right + driftX
        val by2 = b.bottom + driftY

        return ax1 < bx2 && ax2 > bx1 && ay1 < by2 && ay2 > by1
    }

    @Test
    fun constellationNodesNeverOverlapOrEscapeBoundsAcrossWidthsAndCounts() {
        val widths = listOf(230, 260, 320)
        val minBandGap = 10
        val minHorizontalGap = 10
        val pad = 10

        for (width in widths) {
            val innerW = width - pad * 2
            for (lineFactor in listOf(1, 2)) {
                for (count in 1..7) {
                    val sizes = List(count) { i ->
                        val maxW = (StarMapLayout.slots[i].maxWidthFraction * innerW).toInt()
                        val h = if (i == 0) 46 else 42 * lineFactor - (lineFactor - 1) * 18
                        StarMapLayout.Size(maxW, h)
                    }
                    val height = StarMapLayout.minHeight(
                        childSizes = sizes,
                        minBandGap = minBandGap,
                        padTop = pad,
                        padBottom = pad
                    )
                    val boxes = StarMapLayout.layoutConstellation(
                        width = width,
                        height = height,
                        padLeft = pad,
                        padTop = pad,
                        padRight = pad,
                        padBottom = pad,
                        childSizes = sizes,
                        minBandGap = minBandGap,
                        minHorizontalGap = minHorizontalGap
                    )

                    assertEquals(count, boxes.size)

                    // Core stays centered horizontally and vertically
                    val core = boxes[0]
                    assertEquals(width / 2f, core.centerX, 1.5f)
                    assertEquals(height / 2f, core.centerY, 1.5f)

                    for (i in boxes.indices) {
                        val b = boxes[i]
                        assertTrue("width=$width count=$count idx=$i left=${b.left}", b.left >= pad)
                        assertTrue("width=$width count=$count idx=$i right=${b.right}", b.right <= width - pad)
                        assertTrue("width=$width count=$count idx=$i top=${b.top}", b.top >= pad)
                        assertTrue("width=$width count=$count idx=$i bottom=${b.bottom}", b.bottom <= height - pad)
                    }

                    for (i in boxes.indices) {
                        for (j in i + 1 until boxes.size) {
                            assertTrue(
                                "Overlap at width=$width count=$count lineFactor=$lineFactor between $i ${boxes[i]} and $j ${boxes[j]}",
                                !boxesOverlapWithDrift(boxes[i], boxes[j])
                            )
                        }
                    }
                }
            }
        }
    }

    @Test
    fun horizontalPairPushesApartSafelyWhenBothWide() {
        val sizes = listOf(
            StarMapLayout.Size(140, 48),
            StarMapLayout.Size(96, 42),
            StarMapLayout.Size(96, 42),
            StarMapLayout.Size(100, 42),
            StarMapLayout.Size(100, 42),
            StarMapLayout.Size(96, 42),
            StarMapLayout.Size(96, 42)
        )
        val width = 240
        val height = StarMapLayout.minHeight(sizes, minBandGap = 10, padTop = 10, padBottom = 10)
        val boxes = StarMapLayout.layoutConstellation(
            width = width,
            height = height,
            padLeft = 10,
            padTop = 10,
            padRight = 10,
            padBottom = 10,
            childSizes = sizes,
            minBandGap = 10,
            minHorizontalGap = 10
        )

        assertTrue(boxes[5].left - boxes[1].right >= 10)
        assertTrue(boxes[2].left - boxes[6].right >= 10)
    }
}
