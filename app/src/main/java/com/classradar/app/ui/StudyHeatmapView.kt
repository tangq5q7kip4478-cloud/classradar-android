package com.classradar.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import com.classradar.app.R
import com.classradar.app.core.SpacedRepetitionEngine
import java.time.LocalDate
import kotlin.math.roundToInt

/**
 * 12 周 × 7 天（84 天）的森林绿学习热力矩阵，含星期标签、选中描边与底部图例。
 */
class StudyHeatmapView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var onDaySelected: ((SpacedRepetitionEngine.DailyStudyCell) -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val primaryColor = ContextCompat.getColor(context, R.color.home_primary)
    private val mintColor = ContextCompat.getColor(context, R.color.home_mint)
    private val sunkenColor = ContextCompat.getColor(context, R.color.sunken)
    private val mutedColor = ContextCompat.getColor(context, R.color.home_muted)
    private val inkColor = ContextCompat.getColor(context, R.color.home_ink)
    private val isBraun = UiStyle.isBraun(context)

    private val cellPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val levelColors = IntArray(5)

    private var cells: List<SpacedRepetitionEngine.DailyStudyCell> = emptyList()
    private var selectedIndex = -1
    private val gridIndex = Array(12) { IntArray(7) { -1 } }

    private var cellSize = 0f
    private var cellGap = 0f
    private var gridLeft = 0f
    private var gridTop = 0f
    private var gridHeight = 0f

    init {
        isClickable = true
        levelColors[0] = sunkenColor
        if (isBraun) {
            levelColors[1] = blend(sunkenColor, inkColor, 0.25f)
            levelColors[2] = blend(sunkenColor, inkColor, 0.50f)
            levelColors[3] = blend(sunkenColor, inkColor, 0.75f)
            levelColors[4] = inkColor
        } else {
            levelColors[1] = blend(mintColor, primaryColor, 0.28f)
            levelColors[2] = blend(mintColor, primaryColor, 0.52f)
            levelColors[3] = blend(mintColor, primaryColor, 0.76f)
            levelColors[4] = primaryColor
        }
        textPaint.textSize = dpF(9f)
    }

    fun setCells(cells: List<SpacedRepetitionEngine.DailyStudyCell>) {
        this.cells = cells.takeLast(84)
        rebuildGridIndex()
        if (selectedIndex >= this.cells.size) {
            selectedIndex = -1
        }
        requestLayout()
        invalidate()
    }

    /**
     * 按真实日历星期对齐：周一=0 … 周日=6，最后一列固定为今天所在周。
     */
    private fun rebuildGridIndex() {
        for (col in 0 until 12) {
            for (row in 0 until 7) {
                gridIndex[col][row] = -1
            }
        }
        if (cells.isEmpty()) return
        val lastEpochDay = cells.last().epochDay
        val lastWeekday = LocalDate.ofEpochDay(lastEpochDay).dayOfWeek.value - 1
        val lastWeekStart = lastEpochDay - lastWeekday
        for (i in cells.indices) {
            val cell = cells[i]
            val weekday = LocalDate.ofEpochDay(cell.epochDay).dayOfWeek.value - 1
            val weekStart = cell.epochDay - weekday
            val weeksAgo = ((lastWeekStart - weekStart) / 7).toInt()
            val col = 11 - weeksAgo
            if (col in 0..11) {
                gridIndex[col][weekday] = i
            }
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = resolveSize(dp(320), widthMeasureSpec)
        updateMetrics(width)
        val desiredHeight = (gridTop + gridHeight + dpF(8f) + dpF(14f) + dpF(12f)).toInt()
        val height = resolveSize(desiredHeight, heightMeasureSpec)
        setMeasuredDimension(width, height)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return
        updateMetrics(width)

        val radius = dpF(3f)
        val labelRows = intArrayOf(0, 2, 4, 6)
        val labelTexts = arrayOf("一", "三", "五", "日")

        textPaint.color = mutedColor
        textPaint.textAlign = Paint.Align.RIGHT
        for (i in labelRows.indices) {
            val row = labelRows[i]
            val centerY = gridTop + row * (cellSize + cellGap) + cellSize / 2f
            val baseline = centerY - (textPaint.ascent() + textPaint.descent()) / 2f
            canvas.drawText(labelTexts[i], gridLeft - cellGap, baseline, textPaint)
        }
        textPaint.textAlign = Paint.Align.LEFT

        for (col in 0 until 12) {
            for (row in 0 until 7) {
                val index = gridIndex[col][row]
                if (index < 0) continue
                val left = gridLeft + col * (cellSize + cellGap)
                val top = gridTop + row * (cellSize + cellGap)
                rect.set(left, top, left + cellSize, top + cellSize)

                val level = cells.getOrNull(index)?.level?.coerceIn(0, 4) ?: 0
                cellPaint.color = levelColors[level]
                canvas.drawRoundRect(rect, radius, radius, cellPaint)

                if (index == selectedIndex) {
                    strokePaint.color = inkColor
                    strokePaint.strokeWidth = dpF(1.6f)
                    canvas.drawRoundRect(rect, radius, radius, strokePaint)
                } else if (index == cells.lastIndex) {
                    strokePaint.color = if (isBraun) UiStyle.BRAUN_YELLOW else primaryColor
                    strokePaint.strokeWidth = dpF(if (isBraun) 1.6f else 1.2f)
                    canvas.drawRoundRect(rect, radius, radius, strokePaint)
                }
            }
        }

        drawLegend(canvas)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> return true
            MotionEvent.ACTION_UP -> {
                updateMetrics(width)
                val index = indexAt(event.x, event.y)
                if (index in cells.indices) {
                    selectedIndex = index
                    invalidate()
                    onDaySelected?.invoke(cells[index])
                    performClick()
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun drawLegend(canvas: Canvas) {
        val legendTop = gridTop + gridHeight + dpF(8f)
        val square = dpF(9f)
        val gap = dpF(2f)
        val baseline = legendTop + square / 2f - (textPaint.ascent() + textPaint.descent()) / 2f

        textPaint.color = mutedColor
        textPaint.textAlign = Paint.Align.LEFT
        canvas.drawText("少", gridLeft, baseline, textPaint)

        var x = gridLeft + dpF(15f)
        for (level in 0..4) {
            rect.set(x, legendTop, x + square, legendTop + square)
            cellPaint.color = levelColors[level]
            canvas.drawRoundRect(rect, dpF(2f), dpF(2f), cellPaint)
            x += square + gap
        }
        canvas.drawText("多", x + dpF(2f), baseline, textPaint)
    }

    private fun indexAt(x: Float, y: Float): Int {
        if (cellSize <= 0f) return -1
        val col = ((x - gridLeft) / (cellSize + cellGap)).toInt()
        val row = ((y - gridTop) / (cellSize + cellGap)).toInt()
        if (col !in 0..11 || row !in 0..6) return -1
        val localX = x - (gridLeft + col * (cellSize + cellGap))
        val localY = y - (gridTop + row * (cellSize + cellGap))
        if (localX < 0f || localY < 0f || localX > cellSize || localY > cellSize) return -1
        return gridIndex[col][row]
    }

    private fun updateMetrics(widthPx: Int) {
        val pad = dpF(12f)
        val labelWidth = dpF(18f)
        val gap = dpF(3f)
        val available = (widthPx - pad * 2f - labelWidth - gap).coerceAtLeast(dpF(48f))
        cellSize = ((available - gap * 11f) / 12f).coerceAtLeast(dpF(5f))
        cellGap = gap
        gridLeft = pad + labelWidth + gap
        gridTop = pad
        gridHeight = cellSize * 7f + gap * 6f
    }

    private fun blend(from: Int, to: Int, ratio: Float): Int {
        val r = ratio.coerceIn(0f, 1f)
        return android.graphics.Color.rgb(
            (android.graphics.Color.red(from) +
                (android.graphics.Color.red(to) - android.graphics.Color.red(from)) * r).toInt(),
            (android.graphics.Color.green(from) +
                (android.graphics.Color.green(to) - android.graphics.Color.green(from)) * r).toInt(),
            (android.graphics.Color.blue(from) +
                (android.graphics.Color.blue(to) - android.graphics.Color.blue(from)) * r).toInt()
        )
    }

    private fun dp(value: Int): Int = (value * density).roundToInt()

    private fun dpF(value: Float): Float = value * density
}
