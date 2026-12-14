package com.classradar.app.core

data class OverlayBounds(val x: Int, val y: Int)

object FloatingSnapEngine {
    fun snapToEdge(
        x: Int, y: Int, viewWidth: Int, viewHeight: Int,
        screenWidth: Int, screenHeight: Int, marginPx: Int,
        topInsetPx: Int = 0, bottomInsetPx: Int = 0
    ): OverlayBounds {
        val horizontal = positionRange(screenWidth, viewWidth, marginPx)
        val midpoint = horizontal.first.toLong() + horizontal.last
        val edge = if (x.toLong() * 2 <= midpoint) horizontal.first else horizontal.last
        return OverlayBounds(edge, y.coerceIn(positionRange(screenHeight, viewHeight, marginPx, topInsetPx, bottomInsetPx)))
    }

    fun clampOnResize(
        x: Int, y: Int, newWidth: Int, newHeight: Int,
        screenWidth: Int, screenHeight: Int, marginPx: Int,
        topInsetPx: Int = 0, bottomInsetPx: Int = 0
    ): OverlayBounds = OverlayBounds(
        x.coerceIn(positionRange(screenWidth, newWidth, marginPx)),
        y.coerceIn(positionRange(screenHeight, newHeight, marginPx, topInsetPx, bottomInsetPx))
    )

    fun normalizeDbBarLevel(liveDb: Int): Float {
        val fraction = (liveDb.coerceIn(20, 95) - 20) / 75f
        return fraction * (0.5f + 0.5f * fraction)
    }

    private fun positionRange(
        screenSize: Int, viewSize: Int, margin: Int, startInset: Int = 0, endInset: Int = 0
    ): IntRange {
        val size = screenSize.coerceAtLeast(0)
        val start = startInset.coerceIn(0, size)
        val end = (size - endInset.coerceIn(0, size)).coerceAtLeast(start)
        val travel = (end - start - viewSize.coerceAtLeast(0)).coerceAtLeast(0)
        // Reduce margins uniformly when there is not enough room for both.
        val inset = margin.coerceIn(0, travel / 2)
        return (start + inset)..(start + travel - inset)
    }
}
