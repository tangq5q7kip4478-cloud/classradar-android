package com.classradar.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import com.classradar.app.R
import kotlin.math.abs
import kotlin.math.sin

/**
 * 实时课堂声波：维护最近 28 根音量柱的环形缓冲，
 * 每根柱子以圆角胶囊绘制，高度随麦克风音量平滑律动。
 */
class LiveWaveformView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    companion object {
        private const val BAR_COUNT = 28
        private const val MIN_LEVEL = 0.05f
    }

    private val density = resources.displayMetrics.density
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val targets = FloatArray(BAR_COUNT)
    private val levels = FloatArray(BAR_COUNT)
    private val primaryColor = ContextCompat.getColor(context, R.color.home_primary)
    private val mintColor = ContextCompat.getColor(context, R.color.home_mint)
    private var animTime = 0f
    private var running = false

    private val ticker = object : Runnable {
        override fun run() {
            if (!running) return
            var changed = false
            for (i in levels.indices) {
                val delta = targets[i] - levels[i]
                if (abs(delta) > 0.004f) {
                    levels[i] += delta * 0.32f
                    changed = true
                } else if (levels[i] != targets[i]) {
                    levels[i] = targets[i]
                    changed = true
                }
            }
            animTime += 0.18f
            if (changed || hasLiveBars()) invalidate()
            postOnAnimation(this)
        }
    }

    fun pushLevel(level: Int) {
        val normalized = (level.coerceIn(0, 100) / 100f).coerceAtLeast(MIN_LEVEL)
        for (i in 0 until BAR_COUNT - 1) {
            targets[i] = targets[i + 1]
        }
        targets[BAR_COUNT - 1] = normalized
        if (!running && isAttachedToWindow) startTicker()
        invalidate()
    }

    fun reset() {
        targets.fill(0f)
        levels.fill(0f)
        animTime = 0f
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (visibility == VISIBLE) startTicker()
    }

    override fun onDetachedFromWindow() {
        stopTicker()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) startTicker() else stopTicker()
    }

    private fun startTicker() {
        if (running) return
        running = true
        removeCallbacks(ticker)
        postOnAnimation(ticker)
    }

    private fun stopTicker() {
        running = false
        removeCallbacks(ticker)
    }

    private fun hasLiveBars(): Boolean = levels.any { it > 0.001f }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val gap = 2.6f * density
        val barWidth = ((w - gap * (BAR_COUNT - 1)) / BAR_COUNT).coerceAtLeast(1.2f * density)
        val radius = barWidth / 2f
        val minBarHeight = 2.2f * density
        val centerY = h / 2f
        val maxBarHeight = (h - minBarHeight).coerceAtLeast(minBarHeight)

        for (i in 0 until BAR_COUNT) {
            val wave = 0.78f + 0.22f * sin(animTime + i * 0.55f)
            val display = (levels[i] * wave).coerceIn(0f, 1f)
            val barHeight = minBarHeight + maxBarHeight * display
            val left = i * (barWidth + gap)
            val top = centerY - barHeight / 2f
            rect.set(left, top, left + barWidth, top + barHeight)
            barPaint.color = barColorFor(i)
            canvas.drawRoundRect(rect, radius, radius, barPaint)
        }
    }

    private fun barColorFor(index: Int): Int {
        val ratio = index.toFloat() / (BAR_COUNT - 1).toFloat()
        val alpha = (72 + ratio * 148f).toInt().coerceIn(0, 255)
        val blended = blend(primaryColor, mintColor, 0.28f - ratio * 0.16f)
        return Color.argb(alpha, Color.red(blended), Color.green(blended), Color.blue(blended))
    }

    private fun blend(from: Int, to: Int, ratio: Float): Int {
        val r = ratio.coerceIn(0f, 1f)
        return Color.rgb(
            (Color.red(from) + (Color.red(to) - Color.red(from)) * r).toInt(),
            (Color.green(from) + (Color.green(to) - Color.green(from)) * r).toInt(),
            (Color.blue(from) + (Color.blue(to) - Color.blue(from)) * r).toInt()
        )
    }
}
