package com.classradar.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import androidx.core.graphics.ColorUtils
import com.classradar.app.R
import com.classradar.app.core.StudyForecastEngine.DayForecast
import kotlin.math.roundToInt

class RetentionForecastView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {
    var onDaySelected: ((DayForecast) -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val braun = UiStyle.isBraun(context)
    private val paper = if (braun) UiStyle.braunWindowColor(context) else context.getColor(R.color.readwise_paper)
    private val ink = if (braun) 0xFFF2F0EA.toInt() else context.getColor(R.color.home_ink)
    private val muted = if (braun) 0xFFC3C0B7.toInt() else context.getColor(R.color.home_muted)
    private val grid = if (braun) 0xFF494843.toInt() else context.getColor(R.color.home_border)
    private val lineColor = if (braun) 0xFF75D99A.toInt() else context.getColor(R.color.home_primary)
    private val barColor = if (braun) 0xFF85847A.toInt() else
        ColorUtils.blendARGB(context.getColor(R.color.home_mint), lineColor, 0.38f)
    private val selectionColor = if (braun) UiStyle.BRAUN_YELLOW else lineColor
    private val urgentColor = if (braun) UiStyle.BRAUN_YELLOW else context.getColor(R.color.amber)
    private val selectionFill = ColorUtils.blendARGB(paper, selectionColor, 0.13f)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = if (braun) Typeface.MONOSPACE else Typeface.DEFAULT
    }
    private val curve = Path()

    private var days = emptyList<DayForecast>()
    private var selectedIndex = 0
    private var tappedIndex: Int? = null
    private var maxDue = 1
    private var plotLeft = 0f
    private var plotRight = 0f
    private var plotTop = 0f
    private var plotBottom = 0f

    init {
        isClickable = true
        isFocusable = true
    }

    fun setForecast(days: List<DayForecast>) {
        val selectedDay = this.days.getOrNull(selectedIndex)?.epochDay
        this.days = days
        maxDue = (days.maxOfOrNull { it.dueCount } ?: 0).coerceAtLeast(1)
        selectDay(days.indexOfFirst { it.epochDay == selectedDay }.coerceAtLeast(0))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(
            resolveSize(dp(300f).roundToInt(), widthMeasureSpec),
            resolveSize(dp(166f).roundToInt(), heightMeasureSpec)
        )
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        plotLeft = dp(8f)
        plotRight = w - dp(36f)
        plotTop = dp(42f)
        plotBottom = h - dp(26f)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val radius = dp(if (braun) 8f else 14f)
        paint.color = paper
        canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), radius, radius, paint)
        if (days.isEmpty() || plotLeft >= plotRight || plotTop >= plotBottom) return
        drawLegend(canvas)

        val step = (plotRight - plotLeft) / days.size
        val plotHeight = plotBottom - plotTop
        val selectedLeft = plotLeft + selectedIndex * step
        paint.color = selectionFill
        canvas.drawRoundRect(selectedLeft + dp(1f), plotTop - dp(13f), selectedLeft + step - dp(1f),
            plotBottom + dp(20f), dp(4f), dp(4f), paint)

        text.textSize = dp(10f)
        text.textAlign = Paint.Align.LEFT
        text.color = muted
        paint.color = grid
        paint.strokeWidth = dp(1f)
        for (percent in 0..100 step 50) {
            val y = plotBottom - plotHeight * percent / 100f
            canvas.drawLine(plotLeft, y, plotRight, y, paint)
            canvas.drawText("$percent%", plotRight + dp(3f), baseline(y), text)
        }

        text.textAlign = Paint.Align.CENTER
        curve.reset()
        for ((index, day) in days.withIndex()) {
            val x = plotLeft + (index + 0.5f) * step
            val halfBar = step * 0.27f
            val barTop = plotBottom - plotHeight * day.dueCount / maxDue
            paint.color = if (index == selectedIndex) selectionColor else barColor
            if (day.dueCount == 0) {
                canvas.drawRect(x - halfBar, plotBottom - dp(1f), x + halfBar, plotBottom, paint)
            } else {
                canvas.drawRect(x - halfBar, barTop, x + halfBar, plotBottom, paint)
                if (day.urgentCount > 0) {
                    paint.color = if (braun && index == selectedIndex) 0xFFFFE08A.toInt() else urgentColor
                    val capHeight = (plotHeight * day.urgentCount / maxDue).coerceAtLeast(dp(2f))
                    canvas.drawRect(x - halfBar, barTop, x + halfBar, (barTop + capHeight).coerceAtMost(plotBottom), paint)
                }
            }
            text.color = if (index == selectedIndex) ink else muted
            canvas.drawText(day.dueCount.toString(), x, barTop - dp(5f), text)
            canvas.drawText(day.label, x, plotBottom + dp(16f), text)
            val y = plotBottom - plotHeight * day.avgRetentionPercent / 100f
            if (index == 0) curve.moveTo(x, y) else curve.lineTo(x, y)
        }

        paint.color = paper
        paint.strokeWidth = dp(4f)
        paint.strokeJoin = Paint.Join.ROUND
        paint.style = Paint.Style.STROKE
        canvas.drawPath(curve, paint)
        paint.color = lineColor
        paint.strokeWidth = dp(2f)
        canvas.drawPath(curve, paint)
        paint.style = Paint.Style.FILL
        for ((index, day) in days.withIndex()) {
            val x = plotLeft + (index + 0.5f) * step
            val y = plotBottom - plotHeight * day.avgRetentionPercent / 100f
            val dot = dp(if (index == selectedIndex) 4f else 2.6f)
            paint.color = paper
            canvas.drawCircle(x, y, dot + dp(1f), paint)
            paint.color = lineColor
            canvas.drawCircle(x, y, dot, paint)
        }
    }

    private fun drawLegend(canvas: Canvas) {
        text.textAlign = Paint.Align.LEFT
        text.textSize = dp(10f)
        text.color = muted
        val y = dp(15f)
        var x = dp(10f)
        paint.strokeWidth = dp(2f)
        for ((index, label) in LEGEND.withIndex()) {
            paint.color = when (index) {
                0 -> barColor
                1 -> urgentColor
                else -> lineColor
            }
            if (index == 2) canvas.drawLine(x, y, x + dp(10f), y, paint)
            else canvas.drawRect(x, y - dp(4f), x + dp(8f), y + dp(4f), paint)
            x += dp(14f)
            canvas.drawText(label, x, baseline(y), text)
            x += text.measureText(label) + dp(13f)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> return dayIndexAt(event.x, event.y) != null
            MotionEvent.ACTION_UP -> {
                tappedIndex = dayIndexAt(event.x, event.y)
                if (tappedIndex != null) performClick()
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        if (days.isEmpty()) return false
        val index = tappedIndex ?: (selectedIndex + 1) % days.size
        tappedIndex = null
        selectDay(index)
        return true
    }

    private fun dayIndexAt(x: Float, y: Float): Int? {
        if (days.isEmpty() || x < plotLeft || x >= plotRight || y < plotTop - dp(13f) || y >= height) return null
        return ((x - plotLeft) * days.size / (plotRight - plotLeft)).toInt()
    }

    private fun selectDay(index: Int) {
        selectedIndex = index
        val day = days.getOrNull(index) ?: return
        contentDescription = "七天预测，${day.label}，到期 ${day.dueCount} 张，优先 ${day.urgentCount} 张，" +
            "保持率 ${day.avgRetentionPercent}%，激活切换到下一天"
        invalidate()
        onDaySelected?.invoke(day)
    }

    private fun baseline(y: Float): Float = y - (text.ascent() + text.descent()) / 2f

    private fun dp(value: Float): Float = value * density

    private companion object {
        val LEGEND = listOf("到期（张）", "优先", "保持率")
    }
}
