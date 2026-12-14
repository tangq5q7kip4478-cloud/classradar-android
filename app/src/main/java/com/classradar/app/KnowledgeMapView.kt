package com.classradar.app

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import android.view.animation.LinearInterpolator
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.classradar.app.ui.UiStyle
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

class KnowledgeMapView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : ViewGroup(context, attrs) {
    private data class Position(val band: Int, val center: Float, val width: Float)

    private val positions = listOf(
        Position(2, 0.50f, 0.92f),
        Position(0, 0.25f, 0.46f),
        Position(1, 0.72f, 0.54f),
        Position(4, 0.75f, 0.46f),
        Position(3, 0.28f, 0.54f),
        Position(0, 0.75f, 0.46f),
        Position(4, 0.25f, 0.46f)
    )
    private val labelSizes = listOf(26f, 19f, 17f, 19f, 17f, 15f, 15f)
    private val stackedOrder = listOf(1, 5, 2, 0, 4, 6, 3)
    private val isBraun = UiStyle.isBraun(context)
    private val themePrimary = ContextCompat.getColor(context, R.color.home_primary)
    private val themeInk = ContextCompat.getColor(context, R.color.home_ink)
    private val themeMuted = ContextCompat.getColor(context, R.color.home_muted)
    private val brand = themePrimary
    private val labelColor = themeInk
    private val dotColor = themeMuted
    private val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = withAlpha(themePrimary, 30)
    }
    private val orbitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = withAlpha(themePrimary, 44)
        style = Paint.Style.STROKE
        strokeWidth = dp(1).toFloat()
        pathEffect = DashPathEffect(floatArrayOf(dp(3).toFloat(), dp(5).toFloat()), 0f)
    }
    private val linkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = withAlpha(themePrimary, 72)
        strokeWidth = dp(1).toFloat()
    }
    private val linkPaintSoft = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = withAlpha(themePrimary, 28)
        strokeWidth = dp(1).toFloat()
    }
    private val nodePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val orbitX = FloatArray(positions.size)
    private val orbitY = FloatArray(positions.size)
    private var labels: List<String> = emptyList()
    private var topicClickListener: ((Int) -> Unit)? = null
    private var stacked = false
    private var orderedTopics = emptyList<Int>()
    private var rowHeight = 0
    private var visibleInWindow = false
    private var touchingMap = false
    private val accessibilityManager = context.getSystemService(AccessibilityManager::class.java)
    private val orbitAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 24_000L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener { animator -> updateOrbit(animator.animatedFraction) }
        addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                orbitX.fill(0f)
                orbitY.fill(0f)
                invalidate()
            }
        })
    }

    init {
        setWillNotDraw(false)
    }

    fun setTopics(labels: List<String>, onTopicClick: (Int) -> Unit) {
        topicClickListener = onTopicClick
        val visibleLabels = labels.take(positions.size)
        if (this.labels == visibleLabels) return
        this.labels = visibleLabels

        removeAllViews()
        visibleLabels.forEachIndexed { index, label ->
            addView(TextView(context).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, labelSizes[index])
                setTextColor(if (index == 0) brand else labelColor)
                typeface = Typeface.create(
                    if (index == 0) {
                        if (isBraun) "sans-serif-medium" else "sans-serif-light"
                    } else {
                        "sans-serif"
                    },
                    Typeface.NORMAL
                )
                gravity = Gravity.CENTER
                includeFontPadding = false
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(3), dp(2), dp(3), dp(14))
                isFocusable = true
                background = RippleDrawable(
                    ColorStateList.valueOf(withAlpha(themePrimary, 36)),
                    null,
                    GradientDrawable().apply {
                        setColor(Color.WHITE)
                        cornerRadius = dp(if (isBraun) 8 else 14).toFloat()
                    }
                )
                setOnClickListener { topicClickListener?.invoke(index) }
            }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        }
        invalidate()
    }

    private fun labelHeight(index: Int): Int {
        val label = getChildAt(index) as TextView
        return (label.lineHeight * 2 + dp(16)).coerceAtLeast(dp(48))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val measuredWidth = resolveSize(dp(280), widthMeasureSpec)
        stacked = measuredWidth < dp(206) || resources.configuration.fontScale >= 1.35f
        orderedTopics = if (stacked) stackedOrder.filter { it < childCount } else emptyList()

        rowHeight = (1 until childCount).maxOfOrNull(::labelHeight)?.coerceAtLeast(dp(54)) ?: dp(54)
        val centerHeight = if (childCount == 0) dp(66) else labelHeight(0).coerceAtLeast(dp(66))
        val labelAreaWidth = (measuredWidth - paddingLeft - paddingRight).coerceAtLeast(0)
        var stackedHeight = 0

        for (index in 0 until childCount) {
            val child = getChildAt(index)
            val fraction = if (stacked) 0.87f else positions[index].width
            val childWidth = (fraction * labelAreaWidth).roundToInt()
            val childHeight = when {
                stacked -> labelHeight(index).coerceAtLeast(rowHeight)
                index == 0 -> centerHeight
                else -> labelHeight(index)
            }
            child.measure(
                MeasureSpec.makeMeasureSpec(childWidth, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(childHeight, MeasureSpec.EXACTLY)
            )
            stackedHeight += childHeight
        }

        val plotHeight = if (stacked) stackedHeight else rowHeight * 4 + centerHeight
        val wantedHeight = plotHeight + dp(12) + paddingTop + paddingBottom
        val measuredHeight = resolveSize(wantedHeight.coerceAtLeast(suggestedMinimumHeight), heightMeasureSpec)
        setMeasuredDimension(measuredWidth, measuredHeight)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val innerWidth = width - paddingLeft - paddingRight
        val innerHeight = height - paddingTop - paddingBottom
        if (stacked) {
            val occupiedHeight = orderedTopics.sumOf { getChildAt(it).measuredHeight }
            var y = paddingTop + (innerHeight - occupiedHeight) / 2
            orderedTopics.forEachIndexed { row, index ->
                val child = getChildAt(index)
                val center = when {
                    index == 0 -> 0.50f
                    row % 2 == 0 -> 0.45f
                    else -> 0.55f
                }
                val x = paddingLeft + (center * innerWidth - child.measuredWidth / 2f).roundToInt()
                child.layout(x, y, x + child.measuredWidth, y + child.measuredHeight)
                y += child.measuredHeight
            }
            updateAnimationState()
            return
        }

        val centerHeight = if (childCount == 0) dp(66) else getChildAt(0).measuredHeight
        val yStart = paddingTop + (innerHeight - rowHeight * 4 - centerHeight) / 2
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            val position = positions[index]
            val x = paddingLeft + (position.center * innerWidth - child.measuredWidth / 2f).roundToInt()
            val bandTop = yStart + position.band * rowHeight +
                if (position.band > 2) centerHeight - rowHeight else 0
            val bandHeight = if (position.band == 2) centerHeight else rowHeight
            val y = bandTop + (bandHeight - child.measuredHeight) / 2
            child.layout(x, y, x + child.measuredWidth, y + child.measuredHeight)
        }
        updateAnimationState()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        visibleInWindow = isVisible
        updateAnimationState()
    }

    override fun onDetachedFromWindow() {
        visibleInWindow = false
        touchingMap = false
        updateAnimationState()
        super.onDetachedFromWindow()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            touchingMap = true
            updateAnimationState()
        }
        val handled = super.dispatchTouchEvent(event)
        if (!handled || event.actionMasked == MotionEvent.ACTION_UP ||
            event.actionMasked == MotionEvent.ACTION_CANCEL
        ) {
            touchingMap = false
            updateAnimationState()
        }
        return handled
    }

    private fun updateAnimationState() {
        val shouldAnimate = visibleInWindow && isAttachedToWindow && !stacked && childCount > 0 &&
            ValueAnimator.areAnimatorsEnabled() && accessibilityManager?.isTouchExplorationEnabled != true
        when {
            !shouldAnimate && orbitAnimator.isStarted -> orbitAnimator.cancel()
            !shouldAnimate -> Unit
            touchingMap && orbitAnimator.isRunning -> orbitAnimator.pause()
            touchingMap -> Unit
            orbitAnimator.isPaused -> orbitAnimator.resume()
            !orbitAnimator.isStarted -> orbitAnimator.start()
        }
    }

    private fun updateOrbit(fraction: Float) {
        val phase = fraction * Math.PI * 2
        for (index in 0 until childCount) {
            val angle = phase * (1 + index % 2) + index * 1.9
            val horizontalRadius = dp(if (index == 0) 3 else 5)
            val verticalRadius = dp(if (index == 0) 2 else 4)
            orbitX[index] = horizontalRadius * cos(angle).toFloat()
            orbitY[index] = verticalRadius * sin(angle).toFloat()
        }
        invalidate()
    }

    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
        val index = indexOfChild(child)
        if (index !in orbitX.indices || !orbitAnimator.isStarted) {
            return super.drawChild(canvas, child, drawingTime)
        }

        // Move the drawing while keeping the native touch and accessibility bounds stable.
        val saveCount = canvas.save()
        try {
            canvas.translate(orbitX[index], orbitY[index])
            return super.drawChild(canvas, child, drawingTime)
        } finally {
            canvas.restoreToCount(saveCount)
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val midX = width / 2f
        val midY = height / 2f
        val gridStep = dp(16)
        val inset = dp(9)
        if (width <= inset * 2 || height <= inset * 2) return

        for (x in (width % gridStep) / 2 + gridStep until width - inset step gridStep) {
            for (y in (height % gridStep) / 2 + gridStep until height - inset step gridStep) {
                canvas.drawCircle(x.toFloat(), y.toFloat(), dp(1) * 0.7f, guidePaint)
            }
        }

        if (stacked || childCount == 0) return

        val radiusX = width * 0.32f
        val radiusY = height * 0.32f
        canvas.drawOval(midX - radiusX, midY - radiusY, midX + radiusX, midY + radiusY, orbitPaint)
        canvas.drawOval(
            midX - radiusX * 0.72f,
            midY - radiusY * 0.72f,
            midX + radiusX * 0.72f,
            midY + radiusY * 0.72f,
            orbitPaint
        )

        val lead = getChildAt(0)
        val leadX = lead.left + lead.width / 2f + orbitX[0]
        val leadY = lead.bottom - dp(6) + orbitY[0]
        val startOffset = dp(8).toFloat()
        for (index in 1 until childCount) {
            val child = getChildAt(index)
            val x = child.left + child.width / 2f + orbitX[index]
            val y = child.bottom - dp(6) + orbitY[index]
            val dx = x - leadX
            val dy = y - leadY
            val distance = hypot(dx, dy)
            val startX: Float
            val startY: Float
            if (distance > startOffset) {
                startX = leadX + dx / distance * startOffset
                startY = leadY + dy / distance * startOffset
            } else {
                startX = leadX
                startY = leadY
            }
            // 向上走的连线会横穿主标题文字，降低透明度让文字保持清晰。
            val paint = if (y < leadY) linkPaintSoft else linkPaint
            canvas.drawLine(startX, startY, x, y, paint)
            nodePaint.color = dotColor
            canvas.drawCircle(x, y, dp(2).toFloat(), nodePaint)
        }
        nodePaint.color = withAlpha(themePrimary, 40)
        canvas.drawCircle(leadX, leadY, dp(7).toFloat(), nodePaint)
        nodePaint.color = brand
        canvas.drawCircle(leadX, leadY, dp(4).toFloat(), nodePaint)
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()
}
