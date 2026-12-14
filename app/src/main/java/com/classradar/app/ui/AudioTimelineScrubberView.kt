package com.classradar.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Bundle
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.SeekBar
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.RangeInfoCompat
import com.classradar.app.R
import com.classradar.app.core.SilenceSkipEngine.SilenceSpan
import kotlin.math.cos
import kotlin.math.roundToInt

/**
 * 播放器用的声学时间轴：48 根对称能量柱 + 顶部彩色锚点轨道 + 跟手毫秒级拖拽游标。
 * 兼容老课节（无 energyTimeline 时生成确定性柔和占位波形）。
 */
class AudioTimelineScrubberView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    data class MarkerPin(val timeSec: Int, val color: Int)

    companion object {
        private const val BAR_COUNT = 48
    }

    var onScrubbingChanged: ((positionMs: Int, isDragging: Boolean) -> Unit)? = null
    var onSeekCommitted: ((positionMs: Int) -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val playedColor = ContextCompat.getColor(context, R.color.home_primary)
    private val idleBorderColor = ContextCompat.getColor(context, R.color.home_border)
    private val idleMintColor = ContextCompat.getColor(context, R.color.home_mint)
    private val surfaceColor = ContextCompat.getColor(context, R.color.surface)
    private val isBraun = UiStyle.isBraun(context)
    private val windowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val silenceBaseColor = if (isBraun) UiStyle.braunWindowColor(context) else surfaceColor
    private val silenceTint = if (isBraun) {
        Color.rgb(166, 163, 153)
    } else {
        ColorUtils.blendARGB(ContextCompat.getColor(context, R.color.home_muted), playedColor, 0.25f)
    }
    private val silenceFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ColorUtils.blendARGB(silenceBaseColor, silenceTint, 0.13f)
    }
    private val silenceEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ColorUtils.blendARGB(silenceBaseColor, silenceTint, 0.48f)
        strokeWidth = dpF(1f)
        if (isBraun) pathEffect = DashPathEffect(floatArrayOf(dpF(3f), dpF(2f)), 0f)
    }

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val pinPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cursorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val loopPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
        textSize = dpF(11f)
        strokeWidth = dpF(2f)
    }
    private var loopStart: Int? = null
    private var loopEnd: Int? = null
    private var loopEnabled = false

    private val levels = FloatArray(BAR_COUNT)
    private var pins: List<MarkerPin> = emptyList()
    private var silenceSpans: List<SilenceSpan> = emptyList()
    private var durationMs = 0
    private var positionMs = 0
    private var dragging = false

    init {
        isFocusable = true
        contentDescription = context.getString(R.string.audio_timeline)
        generatePlaceholder()
    }

    fun setTimelineData(durationMs: Int, energyTimeline: List<Int>, pins: List<MarkerPin>) {
        this.durationMs = durationMs.coerceAtLeast(0)
        this.pins = pins.sortedBy { it.timeSec }
        resample(energyTimeline)
        if (!dragging) {
            positionMs = positionMs.coerceIn(0, this.durationMs)
        }
        invalidate()
    }

    fun setProgressMs(positionMs: Int) {
        if (dragging) return
        val clamped = positionMs.coerceIn(0, durationMs)
        if (clamped != this.positionMs) {
            this.positionMs = clamped
            invalidate()
        }
    }

    fun setSilenceSpans(spans: List<SilenceSpan>) {
        silenceSpans = spans
        invalidate()
    }

    fun setLoopRange(startMs: Int?, endMs: Int?, enabled: Boolean) {
        loopStart = startMs
        loopEnd = endMs
        loopEnabled = enabled
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = resolveSize(dp(260), widthMeasureSpec)
        val height = resolveSize(dp(76), heightMeasureSpec)
        setMeasuredDimension(width, height)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val padH = dpF(14f)
        val trackY = dpF(14f)
        val barsTop = dpF(26f)
        val barsBottom = (h - dpF(10f)).coerceAtLeast(barsTop + dpF(4f))
        val contentW = (w - padH * 2f).coerceAtLeast(1f)

        val braunWindowBg = if (isBraun) UiStyle.braunWindowColor(context) else surfaceColor
        if (isBraun) {
            val winRadius = dpF(12f)
            windowPaint.style = Paint.Style.FILL
            windowPaint.color = braunWindowBg
            rect.set(0f, 0f, w, h)
            canvas.drawRoundRect(rect, winRadius, winRadius, windowPaint)
            windowPaint.style = Paint.Style.STROKE
            windowPaint.strokeWidth = dpF(1f)
            windowPaint.color = Color.parseColor("#3A3936")
            canvas.drawRoundRect(rect, winRadius, winRadius, windowPaint)
        }

        trackPaint.color = if (isBraun) Color.parseColor("#4A4945") else idleBorderColor
        trackPaint.strokeWidth = dpF(if (isBraun) 0.7f else 1f)
        canvas.drawLine(padH, trackY, padH + contentW, trackY, trackPaint)

        val durationSec = durationMs / 1000f
        if (durationSec > 0f) {
            for (pin in pins) {
                val ratio = (pin.timeSec / durationSec).coerceIn(0f, 1f)
                val x = padH + contentW * ratio
                trackPaint.color = pin.color
                trackPaint.strokeWidth = dpF(2f)
                canvas.drawLine(x, trackY - dpF(4f), x, trackY + dpF(4f), trackPaint)
                pinPaint.color = pin.color
                canvas.drawCircle(x, trackY, dpF(3.2f), pinPaint)
            }
        }

        val gap = dpF(2f)
        val barWidth = ((contentW - gap * (BAR_COUNT - 1)) / BAR_COUNT).coerceAtLeast(1f)
        val radius = if (isBraun) dpF(1f) else barWidth / 2f
        val centerY = (barsTop + barsBottom) / 2f
        val maxHalfHeight = ((barsBottom - barsTop) / 2f).coerceAtLeast(dpF(2f))
        val progressRatio = if (durationMs > 0) {
            (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)
        } else {
            0f
        }
        val playedRight = padH + contentW * progressRatio

        if (durationMs > 0) drawSilenceSpans(canvas, padH, contentW, barsTop, barsBottom)
        for (i in 0 until BAR_COUNT) {
            val minLevel = if (isBraun) 0.30f else 0.05f
            val level = levels[i].coerceIn(minLevel, 1f)
            val halfHeight = (maxHalfHeight * level).coerceAtLeast(dpF(1.6f))
            val left = padH + i * (barWidth + gap)
            rect.set(left, centerY - halfHeight, left + barWidth, centerY + halfHeight)
            val centerX = left + barWidth / 2f
            barPaint.color = if (isBraun) {
                if (centerX <= playedRight) Color.parseColor("#F2F0EA") else Color.parseColor("#6B6A64")
            } else if (centerX <= playedRight) {
                playedColor
            } else {
                if (i % 2 == 0) idleBorderColor else idleMintColor
            }
            canvas.drawRoundRect(rect, radius, radius, barPaint)
        }

        if (durationMs > 0) {
            val cursorX = padH + contentW * progressRatio
            val headColor = if (isBraun) UiStyle.BRAUN_YELLOW else playedColor
            cursorPaint.color = headColor
            cursorPaint.strokeWidth = dpF(2f)
            canvas.drawLine(cursorX, trackY - dpF(2f), cursorX, barsBottom, cursorPaint)

            dotPaint.color = headColor
            dotPaint.style = Paint.Style.FILL
            canvas.drawCircle(cursorX, trackY, dpF(5f), dotPaint)
            dotPaint.style = Paint.Style.STROKE
            dotPaint.strokeWidth = dpF(1.5f)
            dotPaint.color = braunWindowBg
            canvas.drawCircle(cursorX, trackY, dpF(5f), dotPaint)
            dotPaint.style = Paint.Style.FILL
            drawLoop(canvas, padH, contentW, barsTop, barsBottom)
        }
    }

    private fun drawSilenceSpans(canvas: Canvas, left: Float, width: Float, top: Float, bottom: Float) {
        for (span in silenceSpans) {
            val start = span.startMs.coerceIn(0, durationMs)
            val end = span.endMs.coerceIn(0, durationMs)
            if (end <= start) continue
            val x1 = left + width * (start.toFloat() / durationMs)
            val x2 = left + width * (end.toFloat() / durationMs)
            val right = maxOf(x2, x1 + dpF(1f)).coerceAtMost(left + width)
            val edgeY = bottom - dpF(0.5f)
            canvas.drawRect(x1, top, right, edgeY, silenceFill)
            canvas.drawLine(x1, edgeY, right, edgeY, silenceEdge)
        }
    }

    private fun drawLoop(canvas: Canvas, left: Float, span: Float, top: Float, bottom: Float) {
        if (durationMs <= 0 || (loopStart == null && loopEnd == null)) return
        fun position(ms: Int) = left + span * (ms.toFloat() / durationMs).coerceIn(0f, 1f)
        val a = loopStart?.let { position(it) }
        val b = loopEnd?.let { position(it) }
        val color = if (isBraun) UiStyle.BRAUN_YELLOW else playedColor
        if (a != null && b != null) {
            loopPaint.color = color
            loopPaint.alpha = if (loopEnabled) 64 else 24
            canvas.drawRect(minOf(a, b), top, maxOf(a, b), bottom, loopPaint)
        }
        fun drawMark(x: Float, label: String, centerY: Float) {
            loopPaint.color = color
            if (!loopEnabled) loopPaint.alpha = 175
            canvas.drawLine(x, top, x, bottom, loopPaint)
            rect.set(x - dpF(11f), centerY - dpF(8f), x + dpF(11f), centerY + dpF(8f))
            val radius = dpF(if (isBraun) 4f else 8f)
            canvas.drawRoundRect(rect, radius, radius, loopPaint)
            loopPaint.color = if (isBraun) UiStyle.BRAUN_INK else surfaceColor
            canvas.drawText(label, x, centerY - (loopPaint.ascent() + loopPaint.descent()) / 2, loopPaint)
        }
        // On a long recording the endpoints can project to the same pixel.
        val crowded = a != null && b != null && b - a < dpF(24f)
        if (a != null) drawMark(a, "A", if (crowded) top + dpF(7f) else bottom - dpF(1f))
        if (b != null) drawMark(b, "B", bottom - dpF(1f))
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (durationMs <= 0) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                dragging = true
                updatePositionFromX(event.x)
                onScrubbingChanged?.invoke(positionMs, true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (dragging) {
                    updatePositionFromX(event.x)
                    onScrubbingChanged?.invoke(positionMs, true)
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                updatePositionFromX(event.x)
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                onScrubbingChanged?.invoke(positionMs, false)
                performClick()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                onScrubbingChanged?.invoke(positionMs, false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        if (durationMs <= 0) return super.performClick()
        super.performClick()
        onSeekCommitted?.invoke(positionMs)
        return true
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = SeekBar::class.java.name
        if (durationMs > 0) {
            AccessibilityNodeInfoCompat.wrap(info).rangeInfo = RangeInfoCompat(
                RangeInfoCompat.RANGE_TYPE_INT, 0f, durationMs.toFloat(), positionMs.toFloat()
            )
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS)
            if (positionMs > 0) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
            if (positionMs < durationMs) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
        }
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        if (durationMs <= 0) return super.performAccessibilityAction(action, arguments)
        val position = when (action) {
            AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id -> {
                val progress = arguments?.getFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, Float.NaN)
                if (progress == null || !progress.isFinite()) return false
                progress.roundToInt()
            }
            AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD.id ->
                (positionMs.toLong() + seekStep).coerceAtMost(durationMs.toLong()).toInt()
            AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD.id -> positionMs - seekStep
            else -> return super.performAccessibilityAction(action, arguments)
        }
        return seekTo(position)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val action = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD
            KeyEvent.KEYCODE_DPAD_RIGHT -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD
            else -> return super.onKeyDown(keyCode, event)
        }
        return performAccessibilityAction(action.id, null) || super.onKeyDown(keyCode, event)
    }

    private val seekStep get() = (durationMs / 20).coerceAtLeast(1000)

    private fun seekTo(position: Int): Boolean {
        val clamped = position.coerceIn(0, durationMs)
        if (clamped == positionMs) return false
        positionMs = clamped
        invalidate()
        onSeekCommitted?.invoke(positionMs)
        sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_SELECTED)
        return true
    }

    private fun updatePositionFromX(x: Float) {
        val padH = dpF(14f)
        val contentW = (width - padH * 2f).coerceAtLeast(1f)
        val ratio = ((x - padH) / contentW).coerceIn(0f, 1f)
        positionMs = (ratio * durationMs).roundToInt().coerceIn(0, durationMs)
        invalidate()
    }

    private fun resample(data: List<Int>) {
        if (data.isEmpty()) {
            generatePlaceholder()
            return
        }
        val size = data.size
        for (i in 0 until BAR_COUNT) {
            val start = (i * size) / BAR_COUNT
            val end = (((i + 1) * size) / BAR_COUNT)
                .coerceAtLeast(start + 1)
                .coerceAtMost(size)
            var sum = 0
            for (j in start until end) {
                sum += data[j].coerceIn(0, 100)
            }
            val average = sum.toFloat() / (end - start).coerceAtLeast(1)
            levels[i] = (average / 100f).coerceIn(0.08f, 1f)
        }
    }

    private fun generatePlaceholder() {
        for (i in 0 until BAR_COUNT) {
            val wave = 0.5f + 0.5f * cos(i * 0.42f)
            levels[i] = 0.18f + 0.14f * wave
        }
    }

    private fun dp(value: Int): Int = (value * density).roundToInt()

    private fun dpF(value: Float): Float = value * density
}
