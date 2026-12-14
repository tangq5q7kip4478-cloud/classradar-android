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
import android.view.ViewConfiguration
import com.classradar.app.core.NoteFormatter.MindNode
import kotlin.math.max
import kotlin.math.roundToInt

class MindMapView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private data class LaidNode(
        val node: MindNode,
        val path: List<Int>,
        val x: Float,
        val y: Float,
        val width: Float,
        val height: Float,
        val children: List<LaidNode>
    ) {
        val depth: Int get() = path.size
        val canCollapse: Boolean get() = depth == 1 && node.children.isNotEmpty()
    }

    var onNodeTapped: ((title: String, depth: Int, collapsed: Boolean?) -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
        Configuration.UI_MODE_NIGHT_YES
    private val isBraun = UiStyle.isBraun(context)
    private val canvasColor = Color.parseColor(
        when {
            isBraun && night -> "#1C1C1B"
            isBraun -> "#EFEDE8"
            night -> "#151612"
            else -> "#F7F7F2"
        }
    )
    private val rootBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor(
            when {
                isBraun && night -> "#EDEBE6"
                isBraun -> "#262624"
                night -> "#A8BE30"
                else -> "#5B6F00"
            }
        )
    }
    private val branchBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor(
            when {
                isBraun && night -> "#2E2E2C"
                isBraun -> "#E3E0D9"
                night -> "#28301B"
                else -> "#E5EACD"
            }
        )
    }
    private val leafBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor(
            when {
                isBraun && night -> "#262625"
                isBraun -> "#F8F7F4"
                night -> "#1E201A"
                else -> "#FFFFFF"
            }
        )
    }
    private val branchBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * density
        color = Color.parseColor(
            when {
                isBraun && night -> "#4A4945"
                isBraun -> "#C8C5BC"
                night -> "#455228"
                else -> "#B2C248"
            }
        )
    }
    private val leafBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = Color.parseColor(
            when {
                isBraun && night -> "#3A3936"
                isBraun -> "#D9D6CF"
                night -> "#31342A"
                else -> "#DBD9CE"
            }
        )
    }
    private val linkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        color = Color.parseColor(
            when {
                isBraun && night -> "#A9A7A1"
                isBraun -> "#5C5B57"
                night -> "#A8BE30"
                else -> "#8A946C"
            }
        )
    }
    private val rootTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor(
            when {
                isBraun && night -> "#1C1C1B"
                isBraun -> "#F2F0EA"
                night -> "#151612"
                else -> "#FFFFFF"
            }
        )
        textSize = 13.5f * density
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }
    private val branchTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor(
            when {
                isBraun && night -> "#EDEBE6"
                isBraun -> "#222221"
                night -> "#EFEFE8"
                else -> "#292929"
            }
        )
        textSize = 12.5f * density
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }
    private val leafTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor(
            when {
                isBraun && night -> "#C9C7C0"
                isBraun -> "#5C5B57"
                night -> "#C9C8BE"
                else -> "#4E4D4B"
            }
        )
        textSize = 11.5f * density
    }
    private val bgGridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = if (night) Color.argb(28, 46, 184, 160) else Color.argb(26, 24, 102, 91)
    }

    private val selectionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
        color = if (isBraun) UiStyle.BRAUN_YELLOW else if (night) 0xFFA8BE30.toInt() else 0xFF5B6F00.toInt()
    }
    private val rect = RectF()
    private val curve = Path()
    private var rootNode: MindNode? = null
    private var laidRoot: LaidNode? = null
    private var selectedPath: List<Int>? = null
    private val collapsedBranches = mutableSetOf<Int>()
    private var treeWidth = 0f
    private var treeHeight = 0f

    private var scaleFactor = 1f
    private var panX = 0f
    private var panY = 0f
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var dragging = false
    private var singlePointerGesture = false
    private var tappedNode: LaidNode? = null
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()

    init {
        isClickable = true
    }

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
    ).apply { isQuickScaleEnabled = false }

    fun setMindNode(node: MindNode): Boolean {
        if (rootNode == node) return false
        rootNode = node
        selectedPath = null
        collapsedBranches.clear()
        rebuildLayout()
        resetViewport()
        return true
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
                dragging = false
                singlePointerGesture = true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                singlePointerGesture = false
                dragging = false
            }
            MotionEvent.ACTION_POINTER_UP -> if (event.pointerCount == 2) {
                val remaining = 1 - event.actionIndex
                lastTouchX = event.getX(remaining)
                lastTouchY = event.getY(remaining)
            }
            MotionEvent.ACTION_MOVE -> if (event.pointerCount == 1 && !scaleDetector.isInProgress) {
                val dx = event.x - lastTouchX
                val dy = event.y - lastTouchY
                if (dragging || dx * dx + dy * dy > touchSlop * touchSlop) {
                    dragging = true
                    panX += dx
                    panY += dy
                    lastTouchX = event.x
                    lastTouchY = event.y
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                val dx = event.x - lastTouchX
                val dy = event.y - lastTouchY
                if (event.actionMasked == MotionEvent.ACTION_UP && singlePointerGesture && !dragging &&
                    dx * dx + dy * dy <= touchSlop * touchSlop
                ) {
                    tappedNode = laidRoot?.let { hitNode(it, (event.x - panX) / scaleFactor, (event.y - panY) / scaleFactor) }
                    if (tappedNode != null) performClick()
                }
                dragging = false
                singlePointerGesture = false
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        val handled = super.performClick()
        val node = tappedNode.also { tappedNode = null } ?: return handled
        val wasSelected = selectedPath == node.path
        selectedPath = node.path
        val collapsed = if (node.canCollapse) {
            val branch = node.path.first()
            if (wasSelected) {
                if (!collapsedBranches.add(branch)) collapsedBranches.remove(branch)
                rebuildLayout()
                // Keep the branch under the finger without resetting the user's zoom or pan.
                val updated = laidRoot?.children?.getOrNull(branch)
                if (updated != null) panY += (node.y - updated.y) * scaleFactor
            }
            branch in collapsedBranches
        } else null
        invalidate()
        onNodeTapped?.invoke(node.node.fullTitle, node.depth, collapsed)
        return true
    }

    private fun hitNode(node: LaidNode, x: Float, y: Float): LaidNode? {
        if (x in node.x..(node.x + node.width) && y in node.y..(node.y + node.height)) return node
        for (child in node.children) {
            hitNode(child, x, y)?.let { return it }
        }
        return null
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
            if (isBraun) {
                curve.lineTo(midX, y1)
                curve.lineTo(midX, y2)
                curve.lineTo(x2, y2)
            } else {
                curve.cubicTo(midX, y1, midX, y2, x2, y2)
            }
            canvas.drawPath(curve, linkPaint)
            drawLinks(canvas, child)
        }
    }

    private fun drawNodes(canvas: Canvas, node: LaidNode) {
        rect.set(node.x, node.y, node.x + node.width, node.y + node.height)
        val radius = if (isBraun) 3f * density else when (node.depth) {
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

        if (node.path == selectedPath) {
            rect.inset(-3f * density, -3f * density)
            canvas.drawRoundRect(rect, radius, radius, selectionPaint)
        }

        val tp = paintForDepth(node.depth)
        val fm = tp.fontMetrics
        val baseline = node.y + node.height / 2f - (fm.ascent + fm.descent) / 2f
        val padH = if (node.depth == 0) 12f * density else 9f * density
        canvas.drawText(node.node.title, node.x + padH, baseline, tp)
        if (node.canCollapse) {
            val x = node.x + node.width - 13f * density
            val y = node.y + node.height / 2f
            val half = 3f * density
            canvas.drawLine(x - half, y, x + half, y, linkPaint)
            if (node.children.isEmpty()) canvas.drawLine(x, y - half, x, y + half, linkPaint)
        }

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

        fun nodeHeight(depth: Int): Float = when (depth) {
            0 -> 34f * density
            1 -> 30f * density
            else -> 26f * density
        }

        fun visibleChildren(node: MindNode, path: List<Int>): List<MindNode> =
            if (path.size == 1 && path.first() in collapsedBranches) emptyList() else node.children

        fun subtreeHeight(node: MindNode, path: List<Int>): Float {
            val children = visibleChildren(node, path)
            val ownHeight = nodeHeight(path.size)
            if (children.isEmpty()) return ownHeight
            val childTotal = children.mapIndexed { index, child -> subtreeHeight(child, path + index) }.sum() +
                vGap * (children.size - 1)
            return max(ownHeight, childTotal)
        }

        var maxRight = 0f
        fun place(node: MindNode, path: List<Int>, x: Float, topY: Float, totalH: Float): LaidNode {
            val depth = path.size
            val padH = if (depth == 0) 12f * density else 9f * density
            val affordance = if (depth == 1 && node.children.isNotEmpty()) 16f * density else 0f
            val w = paintForDepth(depth).measureText(node.title) + padH * 2f + affordance
            val h = nodeHeight(depth)
            val nodeY = topY + (totalH - h) / 2f
            maxRight = max(maxRight, x + w)

            val children = visibleChildren(node, path)
            val childHeights = children.mapIndexed { index, child -> subtreeHeight(child, path + index) }
            val childrenSum = childHeights.sum() + vGap * (children.size - 1).coerceAtLeast(0)
            var cy = topY + (totalH - childrenSum) / 2f
            val placedChildren = children.mapIndexed { index, child ->
                place(child, path + index, x + w + hGap, cy, childHeights[index]).also {
                    cy += childHeights[index] + vGap
                }
            }
            return LaidNode(node, path, x, nodeY, w, h, placedChildren)
        }

        val totalH = subtreeHeight(root, emptyList())
        laidRoot = place(root, emptyList(), 8f * density, 8f * density, totalH)
        treeWidth = maxRight + 16f * density
        treeHeight = totalH + 16f * density
    }
}
