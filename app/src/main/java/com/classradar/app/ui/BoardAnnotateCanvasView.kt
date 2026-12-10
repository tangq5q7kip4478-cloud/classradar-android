package com.classradar.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import kotlin.math.abs
import kotlin.math.min

/**
 * 板书/PPT 手写批注画板：笔迹始终以原图像素坐标保存，
 * 双指缩放与平移时不会与黑板文字发生漂移。
 */
class BoardAnnotateCanvasView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    enum class ToolMode { HIGHLIGHT, RED_PEN, BLUE_PEN, PAN }

    private data class Stroke(
        val points: MutableList<PointF>,
        val color: Int,
        val width: Float
    )

    private val density = resources.displayMetrics.density
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val bgPaint = Paint().apply { color = Color.parseColor("#101C19") }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#7A9C93")
        textAlign = Paint.Align.CENTER
        textSize = dpF(14f)
    }
    private val displayMatrix = Matrix()
    private val inverseMatrix = Matrix()
    private val mappedPoint = FloatArray(2)

    private var bitmap: Bitmap? = null
    private var baseScale = 1f
    private var zoom = 1f
    private var translateX = 0f
    private var translateY = 0f

    private var toolMode = ToolMode.HIGHLIGHT
    private val strokes = ArrayList<Stroke>()
    private var activeStroke: Stroke? = null

    private var multiTouch = false
    private var lastFocusX = 0f
    private var lastFocusY = 0f

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val targetZoom = (zoom * detector.scaleFactor).coerceIn(1f, 4f)
                val factor = targetZoom / zoom
                if (abs(factor - 1f) < 0.001f) return true

                val focusX = detector.focusX
                val focusY = detector.focusY
                translateX = focusX - factor * (focusX - translateX)
                translateY = focusY - factor * (focusY - translateY)
                zoom = targetZoom
                clampTranslation()
                invalidate()
                return true
            }
        }
    ).apply {
        isQuickScaleEnabled = false
    }

    init {
        isClickable = true
    }

    fun setBitmap(bitmap: Bitmap) {
        this.bitmap = bitmap
        strokes.clear()
        activeStroke = null
        if (width > 0 && height > 0) {
            fitToView()
        } else {
            post { fitToView() }
        }
        invalidate()
    }

    fun setToolMode(mode: ToolMode) {
        toolMode = mode
        activeStroke = null
        invalidate()
    }

    fun undo(): Boolean {
        if (strokes.isEmpty()) return false
        strokes.removeAt(strokes.size - 1)
        invalidate()
        return true
    }

    fun clearStrokes() {
        strokes.clear()
        activeStroke = null
        invalidate()
    }

    fun resetZoom() {
        zoom = 1f
        centerImage()
        invalidate()
    }

    fun hasChanges(): Boolean = strokes.isNotEmpty()

    fun renderAnnotatedBitmap(): Bitmap? {
        val source = bitmap ?: return null
        if (source.isRecycled) return null
        val output = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        canvas.drawBitmap(source, 0f, 0f, bitmapPaint)
        for (stroke in strokes) {
            drawStroke(canvas, stroke)
        }
        return output
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (bitmap != null && w > 0 && h > 0) {
            fitToView()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

        val src = bitmap
        if (src == null || src.isRecycled) {
            canvas.drawText(
                "暂无图片",
                width / 2f,
                height / 2f - (hintPaint.ascent() + hintPaint.descent()) / 2f,
                hintPaint
            )
            return
        }

        updateDisplayMatrix()
        canvas.save()
        canvas.concat(displayMatrix)
        canvas.drawBitmap(src, 0f, 0f, bitmapPaint)
        for (stroke in strokes) {
            drawStroke(canvas, stroke)
        }
        activeStroke?.let { drawStroke(canvas, it) }
        canvas.restore()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (bitmap == null) return false
        scaleDetector.onTouchEvent(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                multiTouch = false
                parent?.requestDisallowInterceptTouchEvent(true)
                if (toolMode == ToolMode.PAN) {
                    lastFocusX = event.x
                    lastFocusY = event.y
                } else {
                    startStroke(event.x, event.y)
                }
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                multiTouch = true
                activeStroke = null
                val focus = focusOf(event)
                lastFocusX = focus.first
                lastFocusY = focus.second
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount >= 2) {
                    val focus = focusOf(event)
                    val dx = focus.first - lastFocusX
                    val dy = focus.second - lastFocusY
                    if (abs(dx) > 0.01f || abs(dy) > 0.01f) {
                        translateX += dx
                        translateY += dy
                        clampTranslation()
                        invalidate()
                    }
                    lastFocusX = focus.first
                    lastFocusY = focus.second
                } else if (!multiTouch) {
                    if (toolMode == ToolMode.PAN) {
                        val dx = event.x - lastFocusX
                        val dy = event.y - lastFocusY
                        translateX += dx
                        translateY += dy
                        clampTranslation()
                        lastFocusX = event.x
                        lastFocusY = event.y
                        invalidate()
                    } else {
                        addStrokePoint(event.x, event.y)
                    }
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (!multiTouch && toolMode != ToolMode.PAN) {
                    addStrokePoint(event.x, event.y)
                    finishStroke()
                }
                multiTouch = false
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (event.pointerCount - 1 < 2) {
                    multiTouch = true
                    val remaining = if (event.actionIndex == 0) 1 else 0
                    if (remaining < event.pointerCount) {
                        lastFocusX = event.getX(remaining)
                        lastFocusY = event.getY(remaining)
                    }
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                activeStroke = null
                multiTouch = false
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun startStroke(x: Float, y: Float) {
        val color = when (toolMode) {
            ToolMode.HIGHLIGHT -> 0x78F59E0B.toInt()
            ToolMode.RED_PEN -> 0xFFEF4444.toInt()
            ToolMode.BLUE_PEN -> 0xFF2563EB.toInt()
            ToolMode.PAN -> return
        }
        val baseWidth = when (toolMode) {
            ToolMode.HIGHLIGHT -> 18f
            ToolMode.RED_PEN -> 5.5f
            ToolMode.BLUE_PEN -> 4.5f
            ToolMode.PAN -> return
        }
        val src = bitmap
        val scaleRef = if (src != null) {
            (maxOf(src.width, src.height) / 1000f).coerceAtLeast(0.6f)
        } else {
            1f
        }
        val width = (baseWidth * scaleRef).coerceAtLeast(2f)
        activeStroke = Stroke(mutableListOf(toImagePoint(x, y)), color, width)
        invalidate()
    }

    private fun addStrokePoint(x: Float, y: Float) {
        val stroke = activeStroke ?: return
        val point = toImagePoint(x, y)
        val last = stroke.points.lastOrNull()
        if (last != null) {
            val dx = point.x - last.x
            val dy = point.y - last.y
            if (dx * dx + dy * dy < 0.25f) return
        }
        stroke.points.add(point)
        invalidate()
    }

    private fun finishStroke() {
        val stroke = activeStroke ?: return
        if (stroke.points.size == 1) {
            val only = stroke.points[0]
            stroke.points.add(PointF(only.x + 0.6f, only.y + 0.6f))
        }
        strokes.add(stroke)
        activeStroke = null
        invalidate()
    }

    private fun drawStroke(canvas: Canvas, stroke: Stroke) {
        if (stroke.points.isEmpty()) return
        strokePaint.color = stroke.color
        strokePaint.strokeWidth = stroke.width
        canvas.drawPath(buildPath(stroke.points), strokePaint)
    }

    private fun buildPath(points: List<PointF>): Path {
        val path = Path()
        if (points.isEmpty()) return path
        path.moveTo(points[0].x, points[0].y)
        if (points.size == 1) {
            path.lineTo(points[0].x + 0.1f, points[0].y + 0.1f)
            return path
        }
        for (i in 1 until points.size) {
            val previous = points[i - 1]
            val current = points[i]
            path.quadTo(
                previous.x,
                previous.y,
                (previous.x + current.x) / 2f,
                (previous.y + current.y) / 2f
            )
        }
        val last = points.last()
        path.lineTo(last.x, last.y)
        return path
    }

    private fun toImagePoint(x: Float, y: Float): PointF {
        updateDisplayMatrix()
        displayMatrix.invert(inverseMatrix)
        mappedPoint[0] = x
        mappedPoint[1] = y
        inverseMatrix.mapPoints(mappedPoint)
        return PointF(mappedPoint[0], mappedPoint[1])
    }

    private fun updateDisplayMatrix() {
        displayMatrix.reset()
        val scale = baseScale * zoom
        displayMatrix.postScale(scale, scale)
        displayMatrix.postTranslate(translateX, translateY)
    }

    private fun fitToView() {
        val source = bitmap ?: return
        if (width <= 0 || height <= 0) return
        baseScale = min(
            width.toFloat() / source.width.toFloat(),
            height.toFloat() / source.height.toFloat()
        ).coerceAtMost(3f)
        zoom = 1f
        centerImage()
    }

    private fun centerImage() {
        val source = bitmap ?: return
        val displayWidth = source.width * baseScale * zoom
        val displayHeight = source.height * baseScale * zoom
        translateX = (width - displayWidth) / 2f
        translateY = (height - displayHeight) / 2f
    }

    private fun clampTranslation() {
        val source = bitmap ?: return
        val displayWidth = source.width * baseScale * zoom
        val displayHeight = source.height * baseScale * zoom
        translateX = if (displayWidth <= width) {
            (width - displayWidth) / 2f
        } else {
            translateX.coerceIn(width - displayWidth, 0f)
        }
        translateY = if (displayHeight <= height) {
            (height - displayHeight) / 2f
        } else {
            translateY.coerceIn(height - displayHeight, 0f)
        }
    }

    private fun focusOf(event: MotionEvent): Pair<Float, Float> {
        if (event.pointerCount < 2) return event.x to event.y
        return (event.getX(0) + event.getX(1)) / 2f to
            (event.getY(0) + event.getY(1)) / 2f
    }

    private fun dpF(value: Float): Float = value * density
}
