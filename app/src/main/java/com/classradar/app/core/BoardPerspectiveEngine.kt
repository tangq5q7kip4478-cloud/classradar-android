package com.classradar.app.core

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

object BoardPerspectiveEngine {
    data class Point2D(val x: Float, val y: Float) {
        // 1f - (1f - v) can lose low bits. Carry the exact inverse through the next turn.
        private var inverseX: Float? = null
        private var inverseY: Float? = null

        internal fun clockwise() = Point2D(inverseY ?: (1f - y), x).also {
            it.inverseX = y
            it.inverseY = inverseX
        }
    }

    data class Quad(val tl: Point2D, val tr: Point2D, val br: Point2D, val bl: Point2D) {
        fun corners() = listOf(tl, tr, br, bl)
    }

    enum class EnhanceMode { ORIGINAL, WHITEBOARD, CHALKBOARD }

    fun defaultQuad(inset: Float = 0.08f): Quad {
        val a = inset.takeIf { it.isFinite() }?.coerceIn(0f, 0.4f) ?: 0.08f
        val b = 1f - a
        return Quad(Point2D(a, a), Point2D(b, a), Point2D(b, b), Point2D(a, b))
    }

    private fun area(points: List<Point2D>): Double {
        var sum = 0.0
        for (i in points.indices) {
            val p = points[i]
            val q = points[(i + 1) % 4]
            sum += p.x.toDouble() * q.y - p.y.toDouble() * q.x
        }
        return abs(sum) * 0.5
    }

    fun isValidConvexQuad(quad: Quad, minAreaRatio: Float = 0.04f): Boolean {
        val points = quad.corners()
        var first = 0f
        for (i in points.indices) {
            val a = points[i]
            if (a.x !in 0f..1f || a.y !in 0f..1f) return false
            val b = points[(i + 1) % 4]
            val c = points[(i + 2) % 4]
            val cross = (b.x - a.x) * (c.y - b.y) - (b.y - a.y) * (c.x - b.x)
            if (i == 0) first = cross
            if (abs(cross) < 1e-6f || (cross > 0) != (first > 0)) return false
        }
        return area(points) >= minAreaRatio
    }

    fun clampMoveCorner(quad: Quad, index: Int, target: Point2D): Quad {
        val p = Point2D(target.x.coerceIn(0f, 1f), target.y.coerceIn(0f, 1f))
        val moved = when (index) {
            0 -> quad.copy(tl = p)
            1 -> quad.copy(tr = p)
            2 -> quad.copy(br = p)
            3 -> quad.copy(bl = p)
            else -> return quad
        }
        return if (isValidConvexQuad(moved)) moved else quad
    }

    fun rotateQuadCw90(quad: Quad) = Quad(
        quad.bl.clockwise(), quad.tl.clockwise(), quad.tr.clockwise(), quad.br.clockwise()
    )

    fun computeOutputSize(
        srcWidth: Int, srcHeight: Int, quad: Quad, maxSide: Int = 1800
    ): Pair<Int, Int> {
        fun length(a: Point2D, b: Point2D) =
            hypot((a.x - b.x) * srcWidth, (a.y - b.y) * srcHeight)
        val width = maxOf(length(quad.tl, quad.tr), length(quad.bl, quad.br))
        val height = maxOf(length(quad.tl, quad.bl), length(quad.tr, quad.br))
        val scale = minOf(1f, maxSide.coerceAtLeast(64) / maxOf(1f, width, height))
        return (width * scale).roundToInt().coerceAtLeast(64) to
            (height * scale).roundToInt().coerceAtLeast(64)
    }

    fun detectInitialQuad(luma: IntArray, width: Int, height: Int): Quad {
        if (width < 8 || height < 8 || width.toLong() * height > luma.size) return defaultQuad()
        val step = (maxOf(width, height) + 319) / 320
        val w = width / step
        val h = height / step
        if (minOf(w, h) < 8) return defaultQuad()
        val gray = IntArray(w * h) { i ->
            luma[(i / w * step + step / 2) * width + (i % w * step + step / 2)].coerceIn(0, 255)
        }
        val energy = IntArray(gray.size)
        var peak = 0
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            val i = y * w + x
            val dx = gray[i - w + 1] - gray[i - w - 1] + 2 * (gray[i + 1] - gray[i - 1]) +
                gray[i + w + 1] - gray[i + w - 1]
            val dy = gray[i + w - 1] - gray[i - w - 1] + 2 * (gray[i + w] - gray[i - w]) +
                gray[i + w + 1] - gray[i - w + 1]
            energy[i] = abs(dx) + abs(dy)
            peak = maxOf(peak, energy[i])
        }
        if (peak < 120) return defaultQuad()
        val threshold = maxOf(96, peak / 4)
        // Diagonal extrema fit sloping edges as well as an axis-aligned frame.
        val corners = IntArray(4)
        val best = IntArray(4) { Int.MIN_VALUE }
        for (i in energy.indices) {
            if (energy[i] < threshold) continue
            val x = i % w
            val y = i / w
            for (k in 0..3) {
                val score = (if (k == 0 || k == 3) -x else x) + (if (k < 2) -y else y)
                if (score > best[k]) {
                    best[k] = score
                    corners[k] = i
                }
            }
        }
        val p = corners.map { Point2D((it % w + 0.5f) / w, (it / w + 0.5f) / h) }
        val quad = Quad(p[0], p[1], p[2], p[3])
        if (!isValidConvexQuad(quad, 0.15f) || area(p) > 0.95) return defaultQuad()
        // Require continuous support on every side to reject isolated writing and stray edges.
        for (k in 0..3) {
            val a = corners[k]
            val b = corners[(k + 1) % 4]
            var hits = 0
            for (s in 1..32) {
                val x = (a % w + (b % w - a % w) * s / 33f).roundToInt()
                val y = (a / w + (b / w - a / w) * s / 33f).roundToInt()
                if ((-1..1).any { dy ->
                        (-1..1).any { dx -> energy[(y + dy) * w + x + dx] >= threshold }
                    }) hits++
            }
            if (hits < 22) return defaultQuad()
        }
        return quad
    }

    fun luminance(pixel: Int): Int =
        (77 * (pixel ushr 16 and 255) + 150 * (pixel ushr 8 and 255) + 29 * (pixel and 255)) ushr 8

    fun enhancePixels(argb: IntArray, width: Int, height: Int, mode: EnhanceMode): IntArray {
        if (mode == EnhanceMode.ORIGINAL || width <= 0 || height <= 0 ||
            width.toLong() * height != argb.size.toLong()) return argb
        val histogram = IntArray(256)
        for (pixel in argb) histogram[luminance(pixel)]++
        fun percentile(percent: Int): Int {
            var remaining = (argb.size - 1L) * percent / 100
            for (i in histogram.indices) {
                remaining -= histogram[i]
                if (remaining < 0) return i
            }
            return 255
        }
        val paper = mode == EnhanceMode.WHITEBOARD
        val black = minOf(percentile(2), if (paper) 100 else 64)
        val white = maxOf(percentile(98), if (paper) 160 else 140)
        val curve = IntArray(256) { y ->
            val t = ((y - black) * 255 / (white - black)).coerceIn(0, 255)
            if (paper) {
                ((t - 90) * 12 / 10 + 90).coerceIn(4, 255)
            } else {
                // Darken the board, then roll off highlights instead of clipping reflections to white.
                when {
                    t < 64 -> 10 + t / 2
                    t < 196 -> 42 + (t - 64) * 4 / 3
                    else -> 218 + (t - 196) / 3
                }
            }
        }
        return IntArray(argb.size) { i ->
            val color = argb[i]
            val y = luminance(color)
            val r = color ushr 16 and 255
            val g = color ushr 8 and 255
            val b = color and 255
            // Shift luminance together, limiting the shift on saturated marker strokes.
            val chroma = maxOf(r, g, b) - minOf(r, g, b)
            val shift = (curve[y] - y) * (255 - chroma) / 255
            (color and -0x1000000) or ((r + shift).coerceIn(0, 255) shl 16) or
                ((g + shift).coerceIn(0, 255) shl 8) or (b + shift).coerceIn(0, 255)
        }
    }
}
