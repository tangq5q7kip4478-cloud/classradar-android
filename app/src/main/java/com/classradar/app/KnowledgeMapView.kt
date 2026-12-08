package com.classradar.app

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.accessibility.AccessibilityManager
import android.view.animation.LinearInterpolator
import android.widget.TextView
import androidx.core.content.ContextCompat
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

internal object StarMapLayout {
    data class Slot(val band: Int, val xFraction: Float, val maxWidthFraction: Float)
    data class Size(val width: Int, val height: Int)
    data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val centerX: Float get() = (left + right) / 2f
        val centerY: Float get() = (top + bottom) / 2f
    }

    val slots = listOf(
        Slot(2, 0.50f, 0.68f),
        Slot(0, 0.255f, 0.43f),
        Slot(4, 0.745f, 0.43f),
        Slot(1, 0.74f, 0.46f),
        Slot(3, 0.26f, 0.46f),
        Slot(0, 0.745f, 0.43f),
        Slot(4, 0.255f, 0.43f)
    )

    fun minHeight(
        childSizes: List<Size>,
        minBandGap: Int,
        padTop: Int,
        padBottom: Int
    ): Int {
        if (childSizes.isEmpty()) return padTop + padBottom
        val bandMaxH = IntArray(5)
        val count = minOf(childSizes.size, slots.size)
        for (i in 0 until count) {
            val b = slots[i].band
            bandMaxH[b] = maxOf(bandMaxH[b], childSizes[i].height)
        }
        val upperReq = bandPairHeight(bandMaxH[0], bandMaxH[1], minBandGap)
        val lowerReq = bandPairHeight(bandMaxH[3], bandMaxH[4], minBandGap)
        return padTop + padBottom + bandMaxH[2] + 2 * maxOf(upperReq, lowerReq)
    }

    private fun bandPairHeight(outerH: Int, innerH: Int, minBandGap: Int): Int = when {
        outerH > 0 && innerH > 0 -> outerH + innerH + minBandGap * 2
        outerH > 0 || innerH > 0 -> maxOf(outerH, innerH) + minBandGap
        else -> 0
    }

    fun layoutConstellation(
        width: Int,
        height: Int,
        padLeft: Int,
        padTop: Int,
        padRight: Int,
        padBottom: Int,
        childSizes: List<Size>,
        minBandGap: Int,
        minHorizontalGap: Int
    ): List<Box> {
        val count = minOf(childSizes.size, slots.size)
        if (count == 0) return emptyList()

        val innerLeft = padLeft
        val innerRight = maxOf(padLeft, width - padRight)
        val innerW = innerRight - innerLeft
        val innerTop = padTop
        val innerBottom = maxOf(padTop, height - padBottom)
        val innerH = innerBottom - innerTop
        val midX = innerLeft + innerW / 2
        val midY = innerTop + innerH / 2

        val bandMaxH = IntArray(5)
        for (i in 0 until count) {
            val b = slots[i].band
            bandMaxH[b] = maxOf(bandMaxH[b], childSizes[i].height)
        }

        val coreH = childSizes[0].height
        val coreW = childSizes[0].width
        val coreTop = (midY - coreH / 2).coerceIn(innerTop, maxOf(innerTop, innerBottom - coreH))
        val coreBottom = coreTop + coreH

        val upperEnd = maxOf(innerTop, coreTop - minBandGap)
        val upperBandTops = placeHalfBands(
            start = innerTop,
            end = upperEnd,
            topH = bandMaxH[0],
            bottomH = bandMaxH[1],
            minBandGap = minBandGap
        )

        val lowerStart = minOf(innerBottom, coreBottom + minBandGap)
        val lowerBandTops = placeHalfBands(
            start = lowerStart,
            end = innerBottom,
            topH = bandMaxH[3],
            bottomH = bandMaxH[4],
            minBandGap = minBandGap
        )

        val bandTops = intArrayOf(
            upperBandTops.first,
            upperBandTops.second,
            coreTop,
            lowerBandTops.first,
            lowerBandTops.second
        )

        val xs = IntArray(count)
        xs[0] = (midX - coreW / 2f).roundToInt().coerceIn(innerLeft, maxOf(innerLeft, innerRight - coreW))
        for (i in 1 until count) {
            val w = childSizes[i].width
            val cx = innerLeft + slots[i].xFraction * innerW
            xs[i] = (cx - w / 2f).roundToInt().coerceIn(innerLeft, maxOf(innerLeft, innerRight - w))
        }

        // Separate pairs that share band 0 (1 left, 5 right) or band 4 (6 left, 2 right).
        if (count > 5) {
            val separated = separateHorizontalPair(
                leftX = xs[1], leftW = childSizes[1].width,
                rightX = xs[5], rightW = childSizes[5].width,
                innerLeft = innerLeft, innerRight = innerRight, minGap = minHorizontalGap
            )
            xs[1] = separated.first
            xs[5] = separated.second
        }
        if (count > 6) {
            val separated = separateHorizontalPair(
                leftX = xs[6], leftW = childSizes[6].width,
                rightX = xs[2], rightW = childSizes[2].width,
                innerLeft = innerLeft, innerRight = innerRight, minGap = minHorizontalGap
            )
            xs[6] = separated.first
            xs[2] = separated.second
        }

        return List(count) { i ->
            val size = childSizes[i]
            val band = slots[i].band
            val bandH = maxOf(bandMaxH[band], size.height)
            val y = (bandTops[band] + (bandH - size.height) / 2)
                .coerceIn(innerTop, maxOf(innerTop, innerBottom - size.height))
            Box(xs[i], y, xs[i] + size.width, y + size.height)
        }
    }

    private fun placeHalfBands(
        start: Int,
        end: Int,
        topH: Int,
        bottomH: Int,
        minBandGap: Int
    ): Pair<Int, Int> {
        val avail = maxOf(0, end - start)
        return when {
            topH > 0 && bottomH > 0 -> {
                val rem = maxOf(0, avail - topH - bottomH)
                val extra = maxOf(0, rem - minBandGap)
                val betweenGap = minOf(rem, minBandGap + extra / 2)
                val edgePad = (rem - betweenGap) / 2
                val firstTop = start + edgePad
                val secondTop = firstTop + topH + betweenGap
                firstTop to secondTop
            }
            topH > 0 -> {
                val top = start + (avail - topH) / 2
                top to start
            }
            bottomH > 0 -> {
                val bottom = start + (avail - bottomH) / 2
                start to bottom
            }
            else -> start to start
        }
    }

    private fun separateHorizontalPair(
        leftX: Int,
        leftW: Int,
        rightX: Int,
        rightW: Int,
        innerLeft: Int,
        innerRight: Int,
        minGap: Int
    ): Pair<Int, Int> {
        var lx = leftX
        var rx = rightX
        val gap = rx - (lx + leftW)
        if (gap >= minGap) return lx to rx

        val deficit = minGap - gap
        val shiftL = minOf((deficit + 1) / 2, maxOf(0, lx - innerLeft))
        lx -= shiftL
        val maxRx = maxOf(innerLeft, innerRight - rightW)
        val shiftR = minOf(deficit - shiftL, maxOf(0, maxRx - rx))
        rx += shiftR

        val remaining = deficit - shiftL - shiftR
        if (remaining > 0) {
            val extraL = minOf(remaining, maxOf(0, lx - innerLeft))
            lx -= extraL
            val extraR = minOf(remaining - extraL, maxOf(0, maxRx - rx))
            rx += extraR
        }
        return lx to rx
    }
}

class KnowledgeMapView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : ViewGroup(context, attrs) {

    private data class BgStar(
        val nx: Float,
        val ny: Float,
        val radiusDp: Float,
        val phase: Float,
        val warm: Boolean
    )

    private val bgStars = List(28) { i ->
        BgStar(
            nx = ((i * 37 + 13) % 94 + 3) / 100f,
            ny = ((i * 53 + 19) % 92 + 4) / 100f,
            radiusDp = when {
                i % 7 == 0 -> 1.65f
                i % 3 == 0 -> 1.25f
                else -> 0.85f
            },
            phase = i * 0.79f,
            warm = i % 5 == 0
        )
    }

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val nebulaPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dpF(1f)
        color = Color.argb(95, 167, 243, 208)
    }
    private val bgStarPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val orbitOuterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dpF(0.9f)
        color = Color.argb(38, 167, 243, 208)
    }
    private val orbitDashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dpF(1f)
        color = Color.argb(58, 94, 234, 212)
        pathEffect = DashPathEffect(floatArrayOf(dpF(4f), dpF(5f)), 0f)
    }
    private val compassPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = dpF(1f)
        color = Color.argb(95, 167, 243, 208)
    }
    private val outerLinkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dpF(0.9f)
    }
    private val primaryLinkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val linkHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = dpF(4.5f)
        color = Color.argb(65, 253, 230, 138)
    }
    private val nodeGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pulsePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dpF(1.5f)
    }
    private val arcPath = Path()

    private val orbitX = FloatArray(StarMapLayout.slots.size)
    private val orbitY = FloatArray(StarMapLayout.slots.size)
    private var animFraction = 0f
    private var labels: List<String> = emptyList()
    private var topicClickListener: ((Int) -> Unit)? = null
    private var selectedIndex = -1
    private var isListening = false
    private var stacked = false
    private var orderedTopics = emptyList<Int>()
    private var visibleInWindow = false
    private var touchingMap = false

    private val stackedOrder = listOf(1, 5, 3, 0, 4, 6, 2)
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
                animFraction = 0f
                invalidate()
            }
        })
    }

    init {
        setWillNotDraw(false)
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, dpF(22f))
            }
        }
        clipToOutline = true
    }

    fun setListening(active: Boolean) {
        if (isListening == active) return
        isListening = active
        invalidate()
    }

    fun setTopics(labels: List<String>, onTopicClick: (Int) -> Unit) {
        topicClickListener = onTopicClick
        val visibleLabels = labels.take(StarMapLayout.slots.size)
        if (this.labels == visibleLabels) return
        this.labels = visibleLabels
        selectedIndex = -1

        removeAllViews()
        visibleLabels.forEachIndexed { index, label ->
            val pill = TextView(context).apply {
                text = label
                setTextSize(
                    TypedValue.COMPLEX_UNIT_SP,
                    when {
                        index == 0 -> 15.5f
                        index <= 2 -> 12.5f
                        else -> 12f
                    }
                )
                setTextColor(if (index == 0) Color.WHITE else Color.parseColor("#F0FDF9"))
                typeface = Typeface.create(
                    if (index == 0) "sans-serif-medium" else "sans-serif",
                    if (index == 0) Typeface.BOLD else Typeface.NORMAL
                )
                gravity = Gravity.CENTER
                includeFontPadding = false
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setPadding(
                    dp(if (index == 0) 13 else 10),
                    dp(if (index == 0) 9 else 7),
                    dp(if (index == 0) 13 else 10),
                    dp(if (index == 0) 9 else 7)
                )
                minHeight = dp(if (index == 0) 46 else 42)
                isFocusable = true
                compoundDrawablePadding = dp(if (index == 0) 6 else 5)
                setOnClickListener {
                    selectNode(index)
                    topicClickListener?.invoke(index)
                }
            }
            applyPillStyle(pill, index, selected = false)
            addView(pill, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        }
        invalidate()
    }

    private fun selectNode(index: Int) {
        if (selectedIndex == index) return
        val prev = selectedIndex
        selectedIndex = index
        if (prev in 0 until childCount) {
            (getChildAt(prev) as? TextView)?.let { pill ->
                applyPillStyle(pill, prev, selected = false)
                animateScale(pill, 1f)
            }
        }
        if (index in 0 until childCount) {
            (getChildAt(index) as? TextView)?.let { pill ->
                applyPillStyle(pill, index, selected = true)
                animateScale(pill, 1.04f)
            }
        }
        invalidate()
    }

    private fun animateScale(view: View, scale: Float) {
        if (ValueAnimator.areAnimatorsEnabled() && accessibilityManager?.isTouchExplorationEnabled != true) {
            view.animate().scaleX(scale).scaleY(scale).setDuration(160L).start()
        } else {
            view.scaleX = scale
            view.scaleY = scale
        }
    }

    private fun applyPillStyle(pill: TextView, index: Int, selected: Boolean) {
        val strokeColor = when {
            selected -> Color.parseColor("#FDE68A")
            index == 0 -> Color.parseColor("#99F6E4")
            index <= 2 -> Color.argb(115, 153, 246, 228)
            else -> Color.argb(80, 153, 246, 228)
        }
        val strokeWidth = dp(if (selected || index == 0) 1 else 1) *
            if (selected) 1.4f else if (index == 0) 1.3f else 1.0f

        val shape = GradientDrawable().apply {
            cornerRadius = dpF(100f)
            setStroke(strokeWidth.roundToInt().coerceAtLeast(1), strokeColor)
            if (index == 0) {
                orientation = GradientDrawable.Orientation.TL_BR
                colors = intArrayOf(
                    Color.parseColor("#1F8070"),
                    Color.parseColor("#14594F")
                )
            } else {
                setColor(
                    if (selected) Color.argb(95, 31, 128, 112)
                    else Color.argb(52, 236, 253, 245)
                )
            }
        }

        val inset = dp(4)
        val insetDrawable = InsetDrawable(shape, 0, inset, 0, inset)
        val rippleMask = GradientDrawable().apply {
            cornerRadius = dpF(100f)
            setColor(Color.WHITE)
        }
        val maskInset = InsetDrawable(rippleMask, 0, inset, 0, inset)
        pill.background = RippleDrawable(
            ColorStateList.valueOf(Color.argb(64, 153, 246, 228)),
            insetDrawable,
            maskInset
        )

        val leadDrawable = if (index == 0) {
            ContextCompat.getDrawable(context, R.drawable.ic_star_sparkle)?.mutate()?.apply {
                val size = dp(13)
                setBounds(0, 0, size, size)
            }
        } else {
            val dotSize = dp(6)
            GradientDrawable().apply {
                this.shape = GradientDrawable.OVAL
                setColor(Color.parseColor(if (selected) "#FDE68A" else "#5EEAD4"))
                setSize(dotSize, dotSize)
                setBounds(0, 0, dotSize, dotSize)
            }
        }
        pill.setCompoundDrawablesRelative(leadDrawable, null, null, null)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        invalidateOutline()
        if (w <= 0 || h <= 0) return
        bgPaint.shader = LinearGradient(
            0f, 0f, w.toFloat(), h.toFloat(),
            intArrayOf(
                Color.parseColor("#0E2D2A"),
                Color.parseColor("#143F3A"),
                Color.parseColor("#0A2220")
            ),
            floatArrayOf(0f, 0.48f, 1f),
            Shader.TileMode.CLAMP
        )
        val radius = maxOf(w, h) * 0.56f
        nebulaPaint.shader = RadialGradient(
            w / 2f, h / 2f, radius.coerceAtLeast(1f),
            intArrayOf(
                Color.argb(78, 45, 212, 191),
                Color.argb(26, 24, 102, 91),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val measuredWidth = resolveSize(dp(280), widthMeasureSpec)
        val innerW = (measuredWidth - paddingLeft - paddingRight).coerceAtLeast(0)
        stacked = innerW < dp(196) || resources.configuration.fontScale >= 1.35f
        orderedTopics = if (stacked) stackedOrder.filter { it < childCount } else emptyList()

        val sizes = ArrayList<StarMapLayout.Size>(childCount)
        var stackedHeight = 0
        val stackSpacing = dp(8)

        for (index in 0 until childCount) {
            val child = getChildAt(index)
            val fraction = if (stacked) 0.90f else StarMapLayout.slots[index].maxWidthFraction
            val maxW = (fraction * innerW).roundToInt().coerceAtLeast(dp(56))
            child.measure(
                MeasureSpec.makeMeasureSpec(maxW, MeasureSpec.AT_MOST),
                MeasureSpec.makeMeasureSpec(dp(84), MeasureSpec.AT_MOST)
            )
            sizes.add(StarMapLayout.Size(child.measuredWidth, child.measuredHeight))
            stackedHeight += child.measuredHeight + if (index > 0) stackSpacing else 0
        }

        val wantedHeight = if (stacked) {
            stackedHeight + paddingTop + paddingBottom + dp(8)
        } else {
            StarMapLayout.minHeight(
                childSizes = sizes,
                minBandGap = dp(10),
                padTop = paddingTop,
                padBottom = paddingBottom
            )
        }
        val measuredHeight = resolveSize(
            wantedHeight.coerceAtLeast(suggestedMinimumHeight),
            heightMeasureSpec
        )
        setMeasuredDimension(measuredWidth, measuredHeight)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val innerW = width - paddingLeft - paddingRight
        val innerH = height - paddingTop - paddingBottom

        if (stacked) {
            val stackSpacing = dp(8)
            val totalH = orderedTopics.sumOf { getChildAt(it).measuredHeight } +
                maxOf(0, orderedTopics.size - 1) * stackSpacing
            var y = paddingTop + ((innerH - totalH) / 2).coerceAtLeast(0)
            orderedTopics.forEach { index ->
                val child = getChildAt(index)
                val x = paddingLeft + ((innerW - child.measuredWidth) / 2).coerceAtLeast(0)
                child.layout(x, y, x + child.measuredWidth, y + child.measuredHeight)
                y += child.measuredHeight + stackSpacing
            }
            updateAnimationState()
            return
        }

        val sizes = List(childCount) { i ->
            val c = getChildAt(i)
            StarMapLayout.Size(c.measuredWidth, c.measuredHeight)
        }
        val boxes = StarMapLayout.layoutConstellation(
            width = width,
            height = height,
            padLeft = paddingLeft,
            padTop = paddingTop,
            padRight = paddingRight,
            padBottom = paddingBottom,
            childSizes = sizes,
            minBandGap = dp(10),
            minHorizontalGap = dp(10)
        )
        boxes.forEachIndexed { index, box ->
            getChildAt(index).layout(box.left, box.top, box.right, box.bottom)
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
        animFraction = fraction
        val phase = fraction * PI * 2.0
        for (index in 0 until childCount) {
            val angle = phase * (1 + index % 2) + index * 1.9
            val rx = dpF(if (index == 0) 1.5f else 3.0f)
            val ry = dpF(if (index == 0) 1.5f else 2.0f)
            orbitX[index] = rx * cos(angle).toFloat()
            orbitY[index] = ry * sin(angle).toFloat()
        }
        invalidate()
    }

    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
        val index = indexOfChild(child)
        if (stacked || index !in orbitX.indices || !orbitAnimator.isStarted) {
            return super.drawChild(canvas, child, drawingTime)
        }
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
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // Deep forest-teal sky + central nebula glow + border
        canvas.drawRect(0f, 0f, w, h, bgPaint)
        canvas.drawRect(0f, 0f, w, h, nebulaPaint)
        val radius = dpF(22f)
        val halfStroke = borderPaint.strokeWidth / 2f
        canvas.drawRoundRect(halfStroke, halfStroke, w - halfStroke, h - halfStroke, radius, radius, borderPaint)

        // Twinkling deterministic starfield
        val twinkleBase = animFraction * 2f * PI.toFloat() * 4f
        for (star in bgStars) {
            val sx = star.nx * w
            val sy = star.ny * h
            val twinkle = 0.55f + 0.45f * sin(twinkleBase + star.phase)
            val alpha = (110 + 130 * twinkle).roundToInt().coerceIn(60, 245)
            bgStarPaint.color = if (star.warm) {
                Color.argb(alpha, 253, 230, 138)
            } else {
                Color.argb(alpha, 204, 251, 241)
            }
            val r = dpF(star.radiusDp)
            canvas.drawCircle(sx, sy, r, bgStarPaint)
            if (star.radiusDp >= 1.4f) {
                val ray = r * 2.1f
                bgStarPaint.strokeWidth = dpF(0.75f)
                canvas.drawLine(sx - ray, sy, sx + ray, sy, bgStarPaint)
                canvas.drawLine(sx, sy - ray, sx, sy + ray, bgStarPaint)
            }
        }

        if (childCount == 0) return

        if (stacked) {
            val x = w / 2f
            primaryLinkPaint.color = Color.argb(95, 94, 234, 212)
            primaryLinkPaint.strokeWidth = dpF(1.2f)
            val first = getChildAt(orderedTopics.first())
            val last = getChildAt(orderedTopics.last())
            canvas.drawLine(x, first.top + first.height / 2f, x, last.top + last.height / 2f, primaryLinkPaint)
            return
        }

        val midX = w / 2f
        val midY = h / 2f
        val rx = w * 0.38f
        val ry = h * 0.37f

        // 3 celestial orbital rings + 4 compass ticks on middle ring
        canvas.drawOval(midX - rx * 0.42f, midY - ry * 0.42f, midX + rx * 0.42f, midY + ry * 0.42f, orbitOuterPaint)
        canvas.drawOval(midX - rx * 0.72f, midY - ry * 0.72f, midX + rx * 0.72f, midY + ry * 0.72f, orbitDashPaint)
        canvas.drawOval(midX - rx * 0.95f, midY - ry * 0.95f, midX + rx * 0.95f, midY + ry * 0.95f, orbitOuterPaint)

        val tickLen = dpF(4f)
        val rMidX = rx * 0.72f
        val rMidY = ry * 0.72f
        canvas.drawLine(midX, midY - rMidY - tickLen, midX, midY - rMidY + tickLen, compassPaint)
        canvas.drawLine(midX, midY + rMidY - tickLen, midX, midY + rMidY + tickLen, compassPaint)
        canvas.drawLine(midX - rMidX - tickLen, midY, midX - rMidX + tickLen, midY, compassPaint)
        canvas.drawLine(midX + rMidX - tickLen, midY, midX + rMidX + tickLen, midY, compassPaint)

        val lead = getChildAt(0)
        val leadX = lead.left + lead.width / 2f + orbitX[0]
        val leadY = lead.top + lead.height / 2f + orbitY[0]

        // Live listening expanding radar pulses from the core star
        if (isListening) {
            val maxPulseR = maxOf(w, h) * 0.46f
            for (wave in 0..1) {
                val t = (animFraction * 4f + wave * 0.5f) % 1f
                val pulseR = dpF(26f) + maxPulseR * t
                val fade = (1f - t) * (1f - t)
                pulsePaint.color = Color.argb((125 * fade).roundToInt(), 94, 234, 212)
                canvas.drawCircle(leadX, leadY, pulseR, pulsePaint)
            }
        }

        // Precompute animated node centers
        val nodeX = FloatArray(childCount)
        val nodeY = FloatArray(childCount)
        nodeX[0] = leadX
        nodeY[0] = leadY
        for (i in 1 until childCount) {
            val c = getChildAt(i)
            nodeX[i] = c.left + c.width / 2f + orbitX[i]
            nodeY[i] = c.top + c.height / 2f + orbitY[i]
        }

        // Secondary outer ring constellation perimeter linking adjacent satellites by angle
        if (childCount >= 3) {
            val sortedSatellites = (1 until childCount).sortedBy { i ->
                atan2(nodeY[i] - leadY, nodeX[i] - leadX)
            }
            for (k in sortedSatellites.indices) {
                val a = sortedSatellites[k]
                val b = sortedSatellites[(k + 1) % sortedSatellites.size]
                val highlighted = a == selectedIndex || b == selectedIndex
                outerLinkPaint.color = if (highlighted) {
                    Color.argb(125, 253, 230, 138)
                } else {
                    Color.argb(56, 153, 246, 228)
                }
                canvas.drawLine(nodeX[a], nodeY[a], nodeX[b], nodeY[b], outerLinkPaint)
            }
        }

        // Glow behind core & selected star
        nodeGlowPaint.color = Color.argb(46, 45, 212, 191)
        canvas.drawCircle(leadX, leadY, dpF(34f), nodeGlowPaint)
        if (selectedIndex in 1 until childCount) {
            nodeGlowPaint.color = Color.argb(56, 253, 230, 138)
            canvas.drawCircle(nodeX[selectedIndex], nodeY[selectedIndex], dpF(28f), nodeGlowPaint)
        }

        // Primary curved constellations from core to each satellite + stardust bead
        for (i in 1 until childCount) {
            val sx = nodeX[i]
            val sy = nodeY[i]
            val dx = sx - leadX
            val dy = sy - leadY
            val dist = hypot(dx, dy).coerceAtLeast(1f)
            val sign = if (i % 2 == 0) 1f else -1f
            val offset = dist * 0.085f * sign
            val ctrlX = (leadX + sx) / 2f - (dy / dist) * offset
            val ctrlY = (leadY + sy) / 2f + (dx / dist) * offset

            arcPath.reset()
            arcPath.moveTo(leadX, leadY)
            arcPath.quadTo(ctrlX, ctrlY, sx, sy)

            val isSelectedArc = selectedIndex == i || selectedIndex == 0
            if (isSelectedArc) {
                canvas.drawPath(arcPath, linkHaloPaint)
                primaryLinkPaint.strokeWidth = dpF(1.8f)
                primaryLinkPaint.color = Color.parseColor("#FDE68A")
            } else {
                primaryLinkPaint.strokeWidth = dpF(1.2f)
                primaryLinkPaint.color = Color.argb(112, 94, 234, 212)
            }
            canvas.drawPath(arcPath, primaryLinkPaint)

            // Quadratic Bezier midpoint at t = 0.5: 0.25*P0 + 0.5*C + 0.25*P1
            val mx = 0.25f * leadX + 0.5f * ctrlX + 0.25f * sx
            val my = 0.25f * leadY + 0.5f * ctrlY + 0.25f * sy
            nodeGlowPaint.color = if (isSelectedArc) {
                Color.parseColor("#FDE68A")
            } else {
                Color.argb(190, 153, 246, 228)
            }
            canvas.drawCircle(mx, my, dpF(1.8f), nodeGlowPaint)
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    private fun dpF(value: Float): Float = value * resources.displayMetrics.density
}
