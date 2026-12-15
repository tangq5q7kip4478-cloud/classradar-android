package com.classradar.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.Rect
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import androidx.core.content.ContextCompat
import com.classradar.app.R
import com.classradar.app.core.BoardOcclusionEngine
import com.classradar.app.core.BoardOcclusionEngine.OcclusionBox
import java.util.UUID
import kotlin.math.abs
import kotlin.math.hypot

/** Draws annotations in image pixels and keeps review masks separate from the saved bitmap. */
class BoardAnnotateCanvasView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    enum class ToolMode { HIGHLIGHT, RED_PEN, BLUE_PEN, RECT, ARROW, OCCLUDE, QUIZ, PAN }

    private data class Stroke(
        val mode: ToolMode,
        val points: MutableList<PointF>,
        val color: Int,
        val width: Float
    )

    private val density = resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val bgPaint = Paint().apply { color = 0xFF151612.toInt() }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFADB0A3.toInt()
        textAlign = Paint.Align.CENTER
        textSize = dpF(14f)
    }
    private val braun = UiStyle.isBraun(context)
    private val coverColor = if (braun) UiStyle.BRAUN_INK else 0xFF293216.toInt()
    private val badgeColor = if (braun) UiStyle.BRAUN_YELLOW else ContextCompat.getColor(context, R.color.home_primary)
    private val badgeInk = if (braun) UiStyle.BRAUN_INK else ContextCompat.getColor(context, R.color.surface)
    private val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = badgeInk
        textAlign = Paint.Align.CENTER
    }
    private val imageBounds = Rect()
    private val displayMatrix = Matrix()

    private var bitmap: Bitmap? = null
    private var baseScale = 1f
    private var zoom = 1f
    private var translateX = 0f
    private var translateY = 0f
    private val scale: Float get() = baseScale * zoom

    private var toolMode = ToolMode.HIGHLIGHT
    private val strokes = ArrayList<Stroke>()
    private var activeStroke: Stroke? = null
    private var savedBoxes = emptyList<OcclusionBox>()
    private var occlusionBoxes = emptyList<OcclusionBox>()
    private var occlusionStart: PointF? = null
    private var activeBox: OcclusionBox? = null
    var onOcclusionChanged: ((boxes: List<OcclusionBox>) -> Unit)? = null

    private var multiTouch = false
    private var dragging = false
    private var panning = false
    private var downX = 0f
    private var downY = 0f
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
        isStylusScaleEnabled = false
    }

    init {
        isClickable = true
    }

    fun setBitmap(bitmap: Bitmap) {
        this.bitmap = bitmap
        imageBounds.set(0, 0, bitmap.width, bitmap.height)
        strokes.clear()
        cancelDraft()
        updateBaseScale()
        resetZoom()
    }

    fun setToolMode(mode: ToolMode) {
        toolMode = mode
        cancelDraft()
        invalidate()
    }

    fun undo(): Boolean {
        if (strokes.isEmpty()) return false
        strokes.removeAt(strokes.lastIndex)
        invalidate()
        return true
    }

    fun undoOcclusion(): Boolean {
        if (occlusionBoxes.isEmpty()) return false
        updateOcclusions(occlusionBoxes.dropLast(1))
        return true
    }

    fun clearStrokes() {
        strokes.clear()
        activeStroke = null
        invalidate()
    }

    fun setOcclusionBoxes(boxes: List<OcclusionBox>) {
        savedBoxes = BoardOcclusionEngine.setAllRevealed(boxes, false)
        updateOcclusions(boxes.toList())
    }

    fun getOcclusionBoxes(): List<OcclusionBox> = occlusionBoxes.toList()

    fun setAllOcclusionsRevealed(revealed: Boolean) {
        updateOcclusions(BoardOcclusionEngine.setAllRevealed(occlusionBoxes, revealed))
    }

    private fun updateOcclusions(boxes: List<OcclusionBox>) {
        occlusionBoxes = boxes
        invalidate()
        onOcclusionChanged?.invoke(getOcclusionBoxes())
    }

    fun resetZoom() {
        zoom = 1f
        centerImage()
        invalidate()
    }

    fun hasBitmapChanges(): Boolean = strokes.isNotEmpty()

    // Reveal state is transient; only changed mask geometry needs saving.
    fun hasChanges(): Boolean = hasBitmapChanges() || hasMaskChanges()

    fun hasMaskChanges(): Boolean =
        BoardOcclusionEngine.setAllRevealed(occlusionBoxes, false) != savedBoxes

    fun renderAnnotatedBitmap(): Bitmap? {
        val source = bitmap ?: return null
        if (source.isRecycled) return null
        val output = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        output.density = source.density
        val canvas = Canvas(output)
        canvas.drawBitmap(source, 0f, 0f, bitmapPaint)
        strokes.forEach { drawStroke(canvas, it) }
        return output
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (bitmap == null || w <= 0 || h <= 0) return
        val center = toImagePoint(oldw / 2f, oldh / 2f)
        updateBaseScale()
        if (oldw > 0 && oldh > 0) {
            translateX = w / 2f - center.x * scale
            translateY = h / 2f - center.y * scale
            clampTranslation()
        } else {
            centerImage()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

        val source = bitmap
        if (source == null || source.isRecycled) {
            canvas.drawText("暂无图片", width / 2f, height / 2f - hintPaint.descent() / 2f, hintPaint)
            return
        }

        canvas.save()
        canvas.clipRect(translateX, translateY, translateX + source.width * scale, translateY + source.height * scale)
        canvas.save()
        displayMatrix.setScale(scale, scale)
        displayMatrix.postTranslate(translateX, translateY)
        canvas.concat(displayMatrix)
        canvas.drawBitmap(source, null, imageBounds, bitmapPaint)
        strokes.forEach { drawStroke(canvas, it) }
        activeStroke?.let { drawStroke(canvas, it) }
        canvas.restore()

        occlusionBoxes.forEachIndexed { index, box -> drawOcclusion(canvas, source, box, index + 1) }
        activeBox?.let { drawOcclusion(canvas, source, it, occlusionBoxes.size + 1) }
        canvas.restore()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val source = bitmap ?: return false
        if (!isEnabled) return false
        scaleDetector.onTouchEvent(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                multiTouch = false
                dragging = false
                downX = event.x
                downY = event.y
                lastFocusX = downX
                lastFocusY = downY
                parent?.requestDisallowInterceptTouchEvent(true)
                val start = toImagePoint(downX, downY)
                val inImage = start.x in 0f..source.width.toFloat() && start.y in 0f..source.height.toFloat()
                panning = toolMode == ToolMode.PAN || toolMode == ToolMode.QUIZ ||
                    (toolMode == ToolMode.OCCLUDE && !inImage)
                if (inImage) {
                    if (toolMode == ToolMode.OCCLUDE) occlusionStart = start else startStroke(source, start)
                }
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                multiTouch = true
                panning = true
                cancelDraft()
                updateFocus(event)
                invalidate()
            }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                val isUp = event.actionMasked == MotionEvent.ACTION_UP
                val x = event.x
                val y = event.y
                if (event.pointerCount > 1) {
                    moveFocus(event)
                } else if (multiTouch) {
                    panTo(x, y)
                } else {
                    if (!dragging && (abs(x - downX) > touchSlop || abs(y - downY) > touchSlop)) {
                        dragging = true
                        // Holding before dragging pans in mask-edit mode without creating a box.
                        if (occlusionStart != null && event.eventTime - event.downTime >= ViewConfiguration.getLongPressTimeout()) {
                            panning = true
                            cancelDraft()
                        }
                    }
                    if (panning) {
                        if (dragging) panTo(x, y)
                    } else {
                        val point = toImagePoint(x, y).apply {
                            this.x = this.x.coerceIn(0f, source.width.toFloat())
                            this.y = this.y.coerceIn(0f, source.height.toFloat())
                        }
                        addStrokePoint(point)
                        if (dragging) occlusionStart?.let { start ->
                            activeBox = BoardOcclusionEngine.normalizeBox(
                                "", start.x / source.width, start.y / source.height,
                                point.x / source.width, point.y / source.height
                            )
                            invalidate()
                        }
                    }
                }
                if (isUp) {
                    if (!multiTouch) {
                        if (!dragging && toolMode == ToolMode.QUIZ) {
                            performClick()
                            val point = toImagePoint(x, y)
                            BoardOcclusionEngine.hitTest(occlusionBoxes, point.x / source.width, point.y / source.height)
                                ?.let { updateOcclusions(BoardOcclusionEngine.toggleReveal(occlusionBoxes, it)) }
                        }
                        activeBox?.let { updateOcclusions(occlusionBoxes + it.copy(id = UUID.randomUUID().toString())) }
                        finishStroke()
                    }
                    endGesture()
                }
            }
            MotionEvent.ACTION_POINTER_UP -> updateFocus(event, event.actionIndex)
            MotionEvent.ACTION_CANCEL -> endGesture()
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    private fun updateFocus(event: MotionEvent, skipIndex: Int = -1, move: Boolean = false) {
        var x = 0f
        var y = 0f
        var count = 0
        for (i in 0 until event.pointerCount) {
            if (i == skipIndex) continue
            x += event.getX(i)
            y += event.getY(i)
            count++
        }
        if (move) {
            panTo(x / count, y / count)
        } else {
            lastFocusX = x / count
            lastFocusY = y / count
        }
    }

    private fun moveFocus(event: MotionEvent) = updateFocus(event, move = true)

    private fun panTo(x: Float, y: Float) {
        translateX += x - lastFocusX
        translateY += y - lastFocusY
        lastFocusX = x
        lastFocusY = y
        clampTranslation()
        invalidate()
    }

    private fun cancelDraft() {
        activeStroke = null
        occlusionStart = null
        activeBox = null
    }

    private fun endGesture() {
        cancelDraft()
        parent?.requestDisallowInterceptTouchEvent(false)
        invalidate()
    }

    private fun startStroke(source: Bitmap, point: PointF) {
        val (color, baseWidth) = when (toolMode) {
            ToolMode.HIGHLIGHT -> 0x78F59E0B.toInt() to 18f
            ToolMode.RED_PEN -> 0xFFEF4444.toInt() to 5.5f
            ToolMode.BLUE_PEN -> 0xFF2563EB.toInt() to 4.5f
            ToolMode.RECT, ToolMode.ARROW -> 0xFFEF4444.toInt() to 5.5f
            ToolMode.OCCLUDE, ToolMode.QUIZ, ToolMode.PAN -> return
        }
        val scaleRef = (maxOf(source.width, source.height) / 1000f).coerceAtLeast(0.6f)
        activeStroke = Stroke(toolMode, mutableListOf(point), color, (baseWidth * scaleRef).coerceAtLeast(2f))
        invalidate()
    }

    private fun addStrokePoint(point: PointF) {
        val stroke = activeStroke ?: return
        val points = stroke.points
        val last = points.last()
        if (hypot(point.x - last.x, point.y - last.y) < 0.5f) return
        if ((stroke.mode == ToolMode.RECT || stroke.mode == ToolMode.ARROW) && points.size == 2) {
            points[1] = point
        } else {
            points.add(point)
        }
        invalidate()
    }

    private fun finishStroke() {
        val stroke = activeStroke ?: return
        val (start, end) = stroke.points.first() to stroke.points.last()
        val dx = abs(end.x - start.x)
        val dy = abs(end.y - start.y)
        when (stroke.mode) {
            ToolMode.RECT -> if (dx < 0.5f || dy < 0.5f) return
            ToolMode.ARROW -> if (hypot(dx, dy) < 0.5f) return
            else -> Unit
        }
        strokes.add(stroke)
    }

    private fun drawStroke(canvas: Canvas, stroke: Stroke) {
        strokePaint.color = stroke.color
        strokePaint.strokeWidth = stroke.width
        val start = stroke.points.first()
        val end = stroke.points.last()
        when (stroke.mode) {
            ToolMode.RECT -> canvas.drawRect(
                minOf(start.x, end.x), minOf(start.y, end.y),
                maxOf(start.x, end.x), maxOf(start.y, end.y), strokePaint
            )
            ToolMode.ARROW -> {
                val dx = end.x - start.x
                val dy = end.y - start.y
                val length = hypot(dx, dy)
                if (length < 0.5f) return
                val head = minOf(stroke.width * 5f, length * 0.45f)
                val headX = dx / length * head
                val headY = dy / length * head
                val baseX = end.x - headX
                val baseY = end.y - headY
                canvas.drawLine(start.x, start.y, baseX, baseY, strokePaint)
                val tip = Path().apply {
                    moveTo(end.x, end.y)
                    lineTo(baseX - headY * 0.5f, baseY + headX * 0.5f)
                    lineTo(baseX + headY * 0.5f, baseY - headX * 0.5f)
                    close()
                }
                strokePaint.style = Paint.Style.FILL
                canvas.drawPath(tip, strokePaint)
                strokePaint.style = Paint.Style.STROKE
            }
            else -> {
                if (stroke.points.size == 1) {
                    canvas.drawPoint(start.x, start.y, strokePaint)
                } else {
                    val path = Path().apply {
                        moveTo(start.x, start.y)
                        for (i in 1 until stroke.points.size) {
                            val previous = stroke.points[i - 1]
                            val current = stroke.points[i]
                            quadTo(previous.x, previous.y, (previous.x + current.x) / 2f, (previous.y + current.y) / 2f)
                        }
                        lineTo(end.x, end.y)
                    }
                    canvas.drawPath(path, strokePaint)
                }
            }
        }
    }

    private fun drawOcclusion(canvas: Canvas, source: Bitmap, box: OcclusionBox, number: Int) {
        val displayWidth = source.width * scale
        val displayHeight = source.height * scale
        val left = translateX + box.left * displayWidth
        val top = translateY + box.top * displayHeight
        val right = translateX + box.right * displayWidth
        val bottom = translateY + box.bottom * displayHeight
        if (!box.revealed) {
            maskPaint.style = Paint.Style.FILL
            maskPaint.color = coverColor
            canvas.drawRect(left, top, right, bottom, maskPaint)
        }
        maskPaint.style = Paint.Style.STROKE
        maskPaint.strokeWidth = dpF(1f)
        maskPaint.color = badgeColor
        canvas.drawRect(left, top, right, bottom, maskPaint)

        val label = "#$number"
        val badgeHeight = minOf(dpF(18f), bottom - top)
        labelPaint.textSize = badgeHeight * 0.65f
        val availableWidth = right - left
        val desiredWidth = labelPaint.measureText(label) + badgeHeight * 0.65f
        if (desiredWidth > availableWidth) labelPaint.textSize *= availableWidth / desiredWidth
        val badgeWidth = minOf(availableWidth, labelPaint.measureText(label) + badgeHeight * 0.65f)
        val badgeLeft = if (box.revealed) left else (left + right - badgeWidth) / 2f
        val badgeTop = if (box.revealed) top else (top + bottom - badgeHeight) / 2f
        maskPaint.style = Paint.Style.FILL
        val radius = if (braun) dpF(3f) else badgeHeight / 2f
        canvas.drawRoundRect(badgeLeft, badgeTop, badgeLeft + badgeWidth, badgeTop + badgeHeight, radius, radius, maskPaint)
        canvas.drawText(
            label, badgeLeft + badgeWidth / 2f,
            badgeTop + (badgeHeight - labelPaint.ascent() - labelPaint.descent()) / 2f, labelPaint
        )
    }

    private fun toImagePoint(x: Float, y: Float): PointF =
        PointF((x - translateX) / scale, (y - translateY) / scale)

    private fun updateBaseScale() {
        val source = bitmap ?: return
        if (width > 0 && height > 0) {
            baseScale = minOf(width.toFloat() / source.width, height.toFloat() / source.height, 3f)
        }
    }

    private fun centerImage() {
        val source = bitmap ?: return
        translateX = (width - source.width * scale) / 2f
        translateY = (height - source.height * scale) / 2f
    }

    private fun clampTranslation() {
        val source = bitmap ?: return
        val displayWidth = source.width * scale
        val displayHeight = source.height * scale
        translateX = if (displayWidth <= width) (width - displayWidth) / 2f else translateX.coerceIn(width - displayWidth, 0f)
        translateY = if (displayHeight <= height) (height - displayHeight) / 2f else translateY.coerceIn(height - displayHeight, 0f)
    }

    private fun dpF(value: Float): Float = value * density
}
