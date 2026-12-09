package com.classradar.app.ui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import com.classradar.app.core.NoteFormatter.MindNode
import kotlin.math.max
import kotlin.math.roundToInt

class MindMapView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private data class LaidNode(
        val title: String,
        val depth: Int,
        val x: Float,
        val y: Float,
        val width: Float,
        val height: Float,
        val children: List<LaidNode>
    )

    private val density = resources.displayMetrics.density
    private val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
        Configuration.UI_MODE_NIGHT_YES
    private val canvasColor = Color.parseColor(if (night) "#111D1B" else "#F4FAF7")
    private val rootBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor(if (night) "#2EB8A0" else "#18665B")
    }
    private val branchBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor(if (night) "#1D3732" else "#E6F4EE")
    }
    private val leafBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor(if (night) "#162421" else "#FFFFFF")
    }
    private val branchBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * density
        color = Color.parseColor(if (night) "#2F4F47" else "#8BC4B6")
    }
    private val leafBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = Color.parseColor(if (night) "#273E38" else "#CFE1DA")
    }
    private val linkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        color = Color.parseColor(if (night) "#2EB8A0" else "#78B3A6")
    }
    private val rootTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor(if (night) "#0E1715" else "#FFFFFF")
        textSize = 13.5f * density
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }
    private val branchTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor(if (night) "#E6F4EE" else "#143934")
        textSize = 12.5f * density
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }
    private val leafTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor(if (night) "#BBD8CE" else "#2A4A43")
        textSize = 11.5f * density
    }
    private val bgGridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = if (night) Color.argb(28, 46, 184, 160) else Color.argb(26, 24, 102, 91)
    }

    private val rect = RectF()
    private val curve = Path()
    private var rootNode: MindNode? = null
    private var laidRoot: LaidNode? = null
    private var treeWidth = 0f
    private var treeHeight = 0f

    private var scaleFactor = 1f
    private var panX = 0f
    private var panY = 0f
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var dragging = false

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val prev = scaleFactor
                scaleFactor = (scaleFactor * detector.scaleFactor).coerceIn(0.4f, 2.4f)
                val ratio = scaleFactor / prev
                panX = detector.focusX - (detector.focusX - panX) * ratio
                panY = detector.focusY - (detector.focusY - panY) * ratio
                invalidate()
                return true
            }
        }
    )

    fun setMindNode(node: MindNode) {
        if (rootNode == node) return
        rootNode = node
        rebuildLayout()
        resetViewport()
    }

    fun resetViewport() {
        if (width <= 0 || height <= 0 || treeWidth <= 0f || treeHeight <= 0f) {
            invalidate()
            return
        }
        val pad = 16f * density
        val fitX = (width - pad * 2f) / treeWidth
        val fitY = (height - pad * 2f) / treeHeight
        scaleFactor = minOf(fitX, fitY, 1.05f).coerceIn(0.45f, 1.2f)
        panX = (width - treeWidth * scaleFactor) / 2f
        panY = (height - treeHeight * scaleFactor) / 2f
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        resetViewport()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                lastTouchX = event.x
                lastTouchY = event.y
                dragging = true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!scaleDetector.isInProgress && dragging) {
                    panX += event.x - lastTouchX
                    panY += event.y - lastTouchY
                    lastTouchX = event.x
                    lastTouchY = event.y
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
        return true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(canvasColor)
        val step = (18f * density).roundToInt().coerceAtLeast(12)
        for (gx in step until width step step) {
            for (gy in step until height step step) {
                canvas.drawCircle(gx.toFloat(), gy.toFloat(), 0.9f * density, bgGridPaint)
            }
        }

        val tree = laidRoot ?: return
        canvas.save()
        canvas.translate(panX, panY)
        canvas.scale(scaleFactor, scaleFactor)
        drawLinks(canvas, tree)
        drawNodes(canvas, tree)
        canvas.restore()
    }

    private fun drawLinks(canvas: Canvas, node: LaidNode) {
        val x1 = node.x + node.width
        val y1 = node.y + node.height / 2f
        for (child in node.children) {
            val x2 = child.x
            val y2 = child.y + child.height / 2f
            val midX = (x1 + x2) / 2f
            curve.reset()
            curve.moveTo(x1, y1)
            curve.cubicTo(midX, y1, midX, y2, x2, y2)
            canvas.drawPath(curve, linkPaint)
            drawLinks(canvas, child)
        }
    }

    private fun drawNodes(canvas: Canvas, node: LaidNode) {
        rect.set(node.x, node.y, node.x + node.width, node.y + node.height)
        val radius = when (node.depth) {
            0 -> 14f * density
            1 -> 11f * density
            else -> 9f * density
        }
        when (node.depth) {
            0 -> canvas.drawRoundRect(rect, radius, radius, rootBgPaint)
            1 -> {
                canvas.drawRoundRect(rect, radius, radius, branchBgPaint)
                canvas.drawRoundRect(rect, radius, radius, branchBorderPaint)
            }
            else -> {
                canvas.drawRoundRect(rect, radius, radius, leafBgPaint)
                canvas.drawRoundRect(rect, radius, radius, leafBorderPaint)
            }
        }

        val tp = paintForDepth(node.depth)
        val fm = tp.fontMetrics
        val baseline = node.y + node.height / 2f - (fm.ascent + fm.descent) / 2f
        val padH = if (node.depth == 0) 12f * density else 9f * density
        canvas.drawText(node.title, node.x + padH, baseline, tp)

        for (child in node.children) {
            drawNodes(canvas, child)
        }
    }

    private fun paintForDepth(depth: Int): Paint = when (depth) {
        0 -> rootTextPaint
        1 -> branchTextPaint
        else -> leafTextPaint
    }

    private fun rebuildLayout() {
        val root = rootNode ?: run {
            laidRoot = null
            treeWidth = 0f
            treeHeight = 0f
            return
        }
        val hGap = 34f * density
        val vGap = 10f * density

        fun measureNode(node: MindNode, depth: Int): Pair<Float, Float> {
            val tp = paintForDepth(depth)
            val padH = if (depth == 0) 12f * density else 9f * density
            val w = tp.measureText(node.title) + padH * 2f
            val h = when (depth) {
                0 -> 34f * density
                1 -> 30f * density
                else -> 26f * density
            }
            return w to h
        }

        fun subtreeHeight(node: MindNode, depth: Int): Float {
            val (_, ownH) = measureNode(node, depth)
            if (node.children.isEmpty()) return ownH
            val childTotal = node.children.sumOf { subtreeHeight(it, depth + 1).toDouble() }.toFloat() +
                vGap * (node.children.size - 1)
            return max(ownH, childTotal)
        }

        var maxRight = 0f
        fun place(node: MindNode, depth: Int, x: Float, topY: Float): LaidNode {
            val (w, h) = measureNode(node, depth)
            val totalH = subtreeHeight(node, depth)
            val nodeY = topY + (totalH - h) / 2f
            maxRight = max(maxRight, x + w)

            val placedChildren = ArrayList<LaidNode>(node.children.size)
            if (node.children.isNotEmpty()) {
                val childHeights = node.children.map { subtreeHeight(it, depth + 1) }
                val childrenSum = childHeights.sum() + vGap * (node.children.size - 1)
                var cy = topY + (totalH - childrenSum) / 2f
                node.children.forEachIndexed { idx, ch ->
                    placedChildren.add(place(ch, depth + 1, x + w + hGap, cy))
                    cy += childHeights[idx] + vGap
                }
            }
            return LaidNode(node.title, depth, x, nodeY, w, h, placedChildren)
        }

        val totalH = subtreeHeight(root, 0)
        laidRoot = place(root, 0, 8f * density, 8f * density)
        treeWidth = maxRight + 16f * density
        treeHeight = totalH + 16f * density
    }
}
