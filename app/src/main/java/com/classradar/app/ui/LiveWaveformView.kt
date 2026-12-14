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
    private val liveLimeColor = ContextCompat.getColor(context, R.color.live_lime)
    private val isBraun = UiStyle.isBraun(context)
    private val night = UiStyle.isNight(context)
    private val windowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var animTime = 0f
    private var running = false
    private var visibleInWindow = false

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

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
            if (changed || hasLiveBars()) {
                invalidate()
                postOnAnimation(this)
            } else {
                stopTicker()
            }
        }
    }

    fun pushLevel(level: Int) {
        val normalized = (level.coerceIn(0, 100) / 100f).coerceAtLeast(MIN_LEVEL)
        for (i in 0 until BAR_COUNT - 1) {
            targets[i] = targets[i + 1]
        }
        targets[BAR_COUNT - 1] = normalized
        if (!running && visibleInWindow) startTicker()
        invalidate()
    }

    fun reset() {
        targets.fill(0f)
        levels.fill(0f)
        animTime = 0f
        invalidate()
    }

    override fun onDetachedFromWindow() {
        visibleInWindow = false
        stopTicker()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        visibleInWindow = isVisible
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

        if (isBraun) {
            val winRadius = 8f * density
            windowPaint.style = Paint.Style.FILL
            windowPaint.color = UiStyle.braunWindowColor(context)
            rect.set(0f, 0f, w, h)
            canvas.drawRoundRect(rect, winRadius, winRadius, windowPaint)

            windowPaint.style = Paint.Style.STROKE
            windowPaint.strokeWidth = 1f * density
            windowPaint.color = Color.parseColor("#3A3936")
            canvas.drawRoundRect(rect, winRadius, winRadius, windowPaint)

            val padH = minOf(8f * density, w / 8f)
            val padV = minOf(5f * density, h / 4f)
            val innerW = w - padH * 2f
            val innerH = h - padV * 2f
            val gap = minOf(2.4f * density, innerW / (2 * BAR_COUNT))
            val tickW = (innerW - gap * (BAR_COUNT - 1)) / BAR_COUNT
            val baseY = h - padV
            windowPaint.style = Paint.Style.FILL
            windowPaint.color = Color.parseColor("#4A4945")
            canvas.drawRect(padH, baseY - 0.6f * density, padH + innerW, baseY, windowPaint)

            val cream = Color.parseColor("#F2F0EA")
            for (i in 0 until BAR_COUNT) {
                val wave = 0.78f + 0.22f * sin(animTime + i * 0.55f)
                val display = (levels[i] * wave).coerceIn(0.14f, 1f)
                val tickH = (innerH * display).coerceAtLeast(minOf(2.2f * density, innerH))
                val left = padH + i * (tickW + gap)
                rect.set(left, baseY - tickH, left + tickW, baseY)
                if (i == BAR_COUNT - 1) {
                    barPaint.color = UiStyle.BRAUN_YELLOW
                } else {
                    val ratio = i.toFloat() / (BAR_COUNT - 1).toFloat()
                    val alpha = (130 + ratio * 100f).toInt().coerceIn(0, 255)
                    barPaint.color = Color.argb(alpha, Color.red(cream), Color.green(cream), Color.blue(cream))
                }
                canvas.drawRect(rect, barPaint)
            }
            return
        }

        val gap = minOf(2.6f * density, w / (2 * BAR_COUNT))
        val barWidth = (w - gap * (BAR_COUNT - 1)) / BAR_COUNT
        val radius = barWidth / 2f
        val minBarHeight = minOf(2.2f * density, h)
        val centerY = h / 2f
        val maxBarHeight = h - minBarHeight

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
        return if (index >= BAR_COUNT - 6 && night) {
            val lead = (index - (BAR_COUNT - 6)) / 5f
            blend(primaryColor, liveLimeColor, 0.25f + lead * 0.55f)
        } else {
            blend(primaryColor, mintColor, 0.26f * (1f - ratio))
        }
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
