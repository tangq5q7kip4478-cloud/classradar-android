package com.classradar.app.service

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnNextLayout
import com.classradar.app.R
import com.classradar.app.core.CoreLogic
import com.classradar.app.core.FloatingSnapEngine
import com.classradar.app.core.OverlayBounds
import com.classradar.app.ui.UiStyle
import kotlin.math.abs
import kotlin.math.roundToInt

class FloatingOverlayController(
    private val context: Context,
    private val onCapturePpt: () -> Unit,
    private val onOpenCamera: () -> Unit,
    private val onMarkKey: () -> Unit,
    private val onOpenHome: () -> Unit,
    private val onCloseOverlay: () -> Unit,
    private val onMarkConfused: () -> Unit = {}
) {
    private val display = context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
    private val windowContext = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        context.createDisplayContext(display).createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
    } else {
        context
    }
    private val windowManager = windowContext.getSystemService(WindowManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val density = windowContext.resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(windowContext).scaledTouchSlop
    private val edgeMargin = dp(8)

    private data class SafeScreen(val width: Int, val height: Int, val insets: Rect) {
        val safeWidth get() = (width - insets.left - insets.right).coerceAtLeast(0)
        val safeHeight get() = (height - insets.top - insets.bottom).coerceAtLeast(0)
    }

    private var rootView: LinearLayout? = null
    private var collapsedPill: LinearLayout? = null
    private var expandedPanel: ScrollView? = null
    private var pillLabel: TextView? = null
    private var panelHeaderText: TextView? = null
    private var panelCaptionText: TextView? = null
    private var panelChapterText: TextView? = null
    private var pillMeter: LevelMeter? = null
    private var panelMeter: LevelMeter? = null
    private var snapAnimator: ValueAnimator? = null
    private var dockRight: Boolean? = null
    private var dragging = false
    private var layoutParams: WindowManager.LayoutParams? = null
    private var expanded = false
    private var listeningActive = false

    val isShowing: Boolean
        get() = rootView != null

    fun show(): Boolean {
        if (!Settings.canDrawOverlays(context)) return false
        if (rootView != null) return true

        return try {
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.getAbsoluteGravity(Gravity.TOP or Gravity.START, View.LAYOUT_DIRECTION_LTR)
                x = dp(16)
                y = dp(140)
                // The engine uses physical screen coordinates; apply insets exactly once.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    setFitInsetsTypes(0)
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }

            val isBraun = UiStyle.isBraun(windowContext)
            val shellIdleBorder = if (isBraun) "#4A4945" else "#3E4234"
            val textLight = if (isBraun) "#F2F0EA" else "#EFEFE8"
            val chapterTint = if (isBraun) "#F2B300" else "#D1E043"
            val boxFill = if (isBraun) "#2A2A28" else "#25281F"
            val boxChapterFill = if (isBraun) "#262624" else "#232B19"

            val container = object : LinearLayout(windowContext) {
                override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                    val screen = safeScreen(this)
                    super.onMeasure(
                        fitMeasureSpec(widthMeasureSpec, screen.safeWidth),
                        fitMeasureSpec(heightMeasureSpec, screen.safeHeight)
                    )
                }
            }.apply {
                orientation = LinearLayout.VERTICAL
                elevation = dp(10).toFloat()
            }

            val pill = LinearLayout(windowContext).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(48)
                setPadding(dp(14), dp(6), dp(14), dp(6))
                isFocusable = true
            }
            val pText = TextView(windowContext).apply {
                setText(R.string.overlay_pill_idle)
                setTextColor(Color.parseColor(textLight))
                textSize = 12.5f
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                if (isBraun) typeface = Typeface.MONOSPACE
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                paint.isFakeBoldText = true
            }
            val compactMeter = LevelMeter(windowContext, isBraun)
            pill.addView(pText, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            pill.addView(compactMeter, LinearLayout.LayoutParams(dp(32), dp(6)).apply { marginStart = dp(8) })
            pill.contentDescription = pText.text

            val panel = LinearLayout(windowContext).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(8), dp(12), dp(10))
            }
            val panelScroll = object : ScrollView(windowContext) {
                override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                    val available = View.MeasureSpec.getSize(widthMeasureSpec)
                    val widthSpec = View.MeasureSpec.makeMeasureSpec(minOf(dp(340), available), View.MeasureSpec.EXACTLY)
                    super.onMeasure(widthSpec, heightMeasureSpec)
                }
            }.apply {
                visibility = View.GONE
                addView(panel)
            }

            val topRow = LinearLayout(windowContext).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val headerTv = TextView(windowContext).apply {
                setText(R.string.overlay_panel_idle)
                setTextColor(Color.parseColor(textLight))
                textSize = 12.5f
                if (isBraun) typeface = Typeface.MONOSPACE
                paint.isFakeBoldText = true
                minimumHeight = dp(48)
                maxLines = 3
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val collapseBtn = makeMiniBtn("收起", if (isBraun) "#353532" else "#3D4035") {
                setExpanded(false)
            }
            val closeBtn = makeMiniBtn("✕", if (isBraun) "#5B332E" else "#563834") {
                onCloseOverlay()
            }.apply { contentDescription = "关闭悬浮窗" }
            topRow.addView(headerTv)
            topRow.addView(collapseBtn)
            topRow.addView(spacer(dp(6)))
            topRow.addView(closeBtn)

            val wideMeter = LevelMeter(windowContext, isBraun)
            val btnRow = LinearLayout(windowContext).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(8), 0, dp(8))
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            }
            val actionLabels = listOf(
                Triple("截 PPT", "#5B6F00", onCapturePpt),
                Triple("拍板书", "#4A5D23", onOpenCamera),
                Triple("记重点", "#B45309", onMarkKey),
                Triple("标疑问", "#7A4E73", onMarkConfused),
                Triple("回主页", "#3D4035", onOpenHome)
            )
            actionLabels.forEachIndexed { index, (label, granolaFill, onClick) ->
                if (index > 0) btnRow.addView(spacer(dp(4)))
                val primary = isBraun && index == 0
                val btn = makeMiniBtn(
                    label = label,
                    bgHex = if (primary) "#F2B300" else if (isBraun) "#353532" else granolaFill,
                    hPadDp = 2,
                    textColor = if (primary) UiStyle.BRAUN_INK else Color.WHITE,
                    onClick = onClick
                )
                btnRow.addView(btn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
            }

            val captionTv = TextView(windowContext).apply {
                setText(R.string.overlay_caption_empty)
                setTextColor(Color.parseColor(textLight))
                textSize = 11.5f
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                maxWidth = dp(296)
                background = makeBox(boxFill, 10f, shellIdleBorder, 1f)
                setPadding(dp(10), dp(7), dp(10), dp(7))
            }

            val chapterTv = TextView(windowContext).apply {
                text = ""
                setTextColor(Color.parseColor(chapterTint))
                textSize = 11f
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                maxWidth = dp(296)
                background = makeBox(boxChapterFill, 10f, shellIdleBorder, 1f)
                setPadding(dp(10), dp(6), dp(10), dp(6))
                visibility = View.GONE
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                lp.topMargin = dp(6)
                layoutParams = lp
            }

            panel.addView(topRow)
            panel.addView(wideMeter, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(6)))
            panel.addView(btnRow)
            panel.addView(captionTv)
            panel.addView(chapterTv)

            container.addView(pill)
            container.addView(panelScroll)

            pill.setOnClickListener { setExpanded(true) }
            attachDragListener(pill)
            attachDragListener(headerTv)

            rootView = container
            collapsedPill = pill
            expandedPanel = panelScroll
            pillLabel = pText
            panelHeaderText = headerTv
            panelCaptionText = captionTv
            panelChapterText = chapterTv
            pillMeter = compactMeter
            panelMeter = wideMeter
            layoutParams = lp
            applyRootBackground()

            container.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
                if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) {
                    clampAfterLayout(container)
                }
            }
            var previousInsets: WindowInsetsCompat? = null
            ViewCompat.setOnApplyWindowInsetsListener(container) { view, insets ->
                if (previousInsets != insets) {
                    previousInsets = insets
                    view.requestLayout()
                    view.doOnNextLayout { clampAfterLayout(it) }
                }
                insets
            }
            windowManager.addView(container, lp)
            true
        } catch (_: Throwable) {
            hide()
            false
        }
    }

    fun updateStatus(
        isListening: Boolean,
        elapsedSec: Int,
        screenLinked: Boolean,
        caption: String,
        liveChapter: String = "",
        liveDb: Int = 0,
        rhythmLabel: String = "",
        deskGuard: Boolean = false
    ) {
        val runUpdate = {
            if (rootView != null) {
                val clock = CoreLogic.formatClock(elapsedSec)
                val linkTag = if (screenLinked) " · PPT已连" else ""
                val level = if (isListening) FloatingSnapEngine.normalizeDbBarLevel(liveDb) else 0f
                val highlighted = deskGuard || rhythmLabel == "高能强调"
                pillMeter?.showLevel(level, highlighted)
                panelMeter?.showLevel(level, highlighted)
                val detail = when {
                    !isListening -> ""
                    deskGuard -> " · 护盾"
                    else -> " · $liveDb dB"
                }
                val rhythmPart = if (isListening && rhythmLabel.isNotBlank() && rhythmLabel != "待机") {
                    " · $rhythmLabel"
                } else {
                    ""
                }

                val status = if (isListening) "$clock$detail" else "$clock · 待机"
                val pillStatus = "$status$linkTag · 展开"
                if (pillLabel?.text != pillStatus) {
                    pillLabel?.text = pillStatus
                    collapsedPill?.contentDescription = pillStatus
                }
                val headerStatus = "$status$rhythmPart$linkTag"
                if (panelHeaderText?.text != headerStatus) panelHeaderText?.text = headerStatus

                if (listeningActive != isListening) {
                    listeningActive = isListening
                    applyRootBackground()
                }

                panelCaptionText?.let { if (caption.isNotBlank() && it.text != caption) it.text = caption }
                panelChapterText?.let {
                    val hasChapter = liveChapter.isNotBlank()
                    if (hasChapter && it.text != liveChapter) it.text = liveChapter
                    it.visibility = if (hasChapter) View.VISIBLE else View.GONE
                }
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            runUpdate()
        } else {
            mainHandler.post(runUpdate)
        }
    }

    fun hide() {
        val view = rootView ?: return
        cancelSnap()
        try {
            windowManager.removeView(view)
        } catch (_: IllegalArgumentException) {
        }
        rootView = null
        collapsedPill = null
        expandedPanel = null
        pillLabel = null
        panelHeaderText = null
        panelCaptionText = null
        panelChapterText = null
        pillMeter = null
        panelMeter = null
        layoutParams = null
        expanded = false
        listeningActive = false
        dragging = false
        dockRight = null
    }

    private fun setExpanded(open: Boolean) {
        val rv = rootView ?: return
        if (expanded == open) return
        cancelSnap()
        expanded = open
        collapsedPill?.visibility = if (open) View.GONE else View.VISIBLE
        expandedPanel?.visibility = if (open) View.VISIBLE else View.GONE
        applyRootBackground()
        rv.doOnNextLayout { clampAfterLayout(it) }
    }

    private fun applyRootBackground() {
        val isBraun = UiStyle.isBraun(context)
        val fill = if (isBraun) "#F5222221" else "#F21E2019"
        val border = when {
            listeningActive && isBraun -> "#F2B300"
            listeningActive -> "#A8BE30"
            isBraun -> "#4A4945"
            else -> "#3E4234"
        }
        val radius = when {
            expanded && isBraun -> 12f
            expanded -> 16f
            isBraun -> 14f
            else -> 24f
        }
        rootView?.background = makeBox(fill, radius, border, if (expanded) 1f else 1.5f)
    }

    @Suppress("DEPRECATION") // Display.getRealSize is the full-display API before Android 11.
    private fun safeScreen(view: View): SafeScreen {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metrics = windowManager.currentWindowMetrics
            val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            )
            return SafeScreen(metrics.bounds.width(), metrics.bounds.height(), Rect(insets.left, insets.top, insets.right, insets.bottom))
        }
        val size = Point().also(display::getRealSize)
        val insets = ViewCompat.getRootWindowInsets(view)?.getInsetsIgnoringVisibility(
            WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
        )
        return SafeScreen(size.x, size.y, Rect(insets?.left ?: 0, insets?.top ?: 0, insets?.right ?: 0, insets?.bottom ?: 0))
    }

    private fun fitMeasureSpec(spec: Int, available: Int): Int {
        val mode = View.MeasureSpec.getMode(spec)
        val size = if (mode == View.MeasureSpec.UNSPECIFIED) available else minOf(View.MeasureSpec.getSize(spec), available)
        return View.MeasureSpec.makeMeasureSpec(size, if (mode == View.MeasureSpec.EXACTLY) mode else View.MeasureSpec.AT_MOST)
    }

    private fun targetPosition(view: View, lp: WindowManager.LayoutParams, screen: SafeScreen, snap: Boolean): OverlayBounds {
        val insets = screen.insets
        val x = when {
            snap || dockRight == null -> lp.x - insets.left
            dockRight == true -> screen.safeWidth
            else -> 0
        }
        val position = if (snap) {
            FloatingSnapEngine.snapToEdge(
                x, lp.y, view.width, view.height, screen.safeWidth, screen.height, edgeMargin, insets.top, insets.bottom
            )
        } else {
            FloatingSnapEngine.clampOnResize(
                x, lp.y, view.width, view.height, screen.safeWidth, screen.height, edgeMargin, insets.top, insets.bottom
            )
        }
        return position.copy(x = position.x + insets.left)
    }

    private fun clampAfterLayout(view: View) {
        view.post {
            if (view !== rootView || !view.isAttachedToWindow || dragging || snapAnimator?.isRunning == true) return@post
            val lp = layoutParams ?: return@post
            val target = targetPosition(view, lp, safeScreen(view), snap = false)
            moveWindow(view, lp, target.x, target.y)
        }
    }

    private fun moveWindow(view: View, lp: WindowManager.LayoutParams, x: Int, y: Int) {
        if (view !== rootView || !view.isAttachedToWindow || (x == lp.x && y == lp.y)) return
        lp.x = x
        lp.y = y
        windowManager.updateViewLayout(view, lp)
    }

    private fun cancelSnap() {
        snapAnimator?.cancel()
        snapAnimator = null
    }

    private fun snapToEdge(view: View, lp: WindowManager.LayoutParams) {
        val screen = safeScreen(view)
        val target = targetPosition(view, lp, screen, snap = true)
        val horizontalTravel = screen.safeWidth - view.width
        if (horizontalTravel > 0) {
            dockRight = target.x - screen.insets.left > horizontalTravel / 2
        }
        val fromX = lp.x
        val fromY = lp.y
        if (fromX == target.x && fromY == target.y) return
        if (!ValueAnimator.areAnimatorsEnabled()) {
            moveWindow(view, lp, target.x, target.y)
            return
        }
        snapAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 180L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                val progress = it.animatedFraction
                moveWindow(view, lp, (fromX + (target.x - fromX) * progress).roundToInt(),
                    (fromY + (target.y - fromY) * progress).roundToInt())
                if (progress == 1f) clampAfterLayout(view)
            }
            start()
        }
    }

    private fun attachDragListener(target: View) {
        var startX = 0
        var startY = 0
        var downRawX = 0f
        var downRawY = 0f
        var moved = false

        target.setOnTouchListener { view, event ->
            val lp = layoutParams ?: return@setOnTouchListener false
            val rv = rootView ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    cancelSnap()
                    startX = lp.x
                    startY = lp.y
                    downRawX = event.rawX
                    downRawY = event.rawY
                    moved = false
                    view.parent.requestDisallowInterceptTouchEvent(true)
                    if (view.isClickable) view.isPressed = true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downRawX).toInt()
                    val dy = (event.rawY - downRawY).toInt()
                    if (moved || abs(dx) > touchSlop || abs(dy) > touchSlop) {
                        moved = true
                        dragging = true
                        view.isPressed = false
                        moveWindow(rv, lp, startX + dx, startY + dy)
                    }
                }
                MotionEvent.ACTION_UP -> {
                    dragging = false
                    view.parent.requestDisallowInterceptTouchEvent(false)
                    view.isPressed = false
                    if (moved) {
                        snapToEdge(rv, lp)
                    } else if (view.isClickable) {
                        view.performClick()
                    } else {
                        clampAfterLayout(rv)
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    dragging = false
                    view.parent.requestDisallowInterceptTouchEvent(false)
                    view.isPressed = false
                    clampAfterLayout(rv)
                }
            }
            true
        }
    }

    private fun makeMiniBtn(
        label: String,
        bgHex: String,
        hPadDp: Int = 10,
        textColor: Int = Color.WHITE,
        onClick: () -> Unit
    ): Button =
        Button(windowContext).apply {
            text = label
            setTextColor(textColor)
            textSize = 11.5f
            isAllCaps = false
            includeFontPadding = false
            gravity = Gravity.CENTER
            minWidth = dp(48)
            minHeight = dp(48)
            backgroundTintList = null
            stateListAnimator = null
            background = makeBox(bgHex, 10f, null, 0f)
            setPadding(dp(hPadDp), dp(4), dp(hPadDp), dp(4))
            setOnClickListener { onClick() }
        }

    private class LevelMeter(context: Context, isBraun: Boolean) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val track = if (isBraun) UiStyle.BRAUN_WINDOW_DARK else 0xFF10130C.toInt()
        private val normal = if (isBraun) UiStyle.BRAUN_LED_GREEN else 0xFFA8BE30.toInt()
        private val accent = if (isBraun) UiStyle.BRAUN_YELLOW else 0xFFE9B949.toInt()
        private var level = 0f
        private var highlighted = false

        init {
            // The adjacent status label already exposes the reading and guard state.
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        fun showLevel(level: Float, highlighted: Boolean) {
            if (this.level == level && this.highlighted == highlighted) return
            this.level = level
            this.highlighted = highlighted
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val radius = h / 2f
            paint.color = track
            canvas.drawRoundRect(0f, 0f, w, h, radius, radius, paint)
            if (level > 0f) {
                paint.color = if (highlighted) accent else normal
                canvas.drawRoundRect(0f, 0f, w * level, h, radius, radius, paint)
            }
        }
    }

    private fun makeBox(fillHex: String, radiusDp: Float, strokeHex: String?, strokeDp: Float): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusDp * density
            setColor(Color.parseColor(fillHex))
            if (strokeHex != null && strokeDp > 0f) {
                setStroke(dp(strokeDp.toInt().coerceAtLeast(1)), Color.parseColor(strokeHex))
            }
        }

    private fun spacer(widthPx: Int): View =
        View(context).apply {
            layoutParams = LinearLayout.LayoutParams(widthPx, 1)
        }

    private fun dp(v: Int): Int = (v * density).toInt()
}
