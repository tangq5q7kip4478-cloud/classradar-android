package com.classradar.app.service

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.classradar.app.core.CoreLogic
import kotlin.math.abs

class FloatingOverlayController(
    private val context: Context,
    private val onCapturePpt: () -> Unit,
    private val onOpenCamera: () -> Unit,
    private val onMarkKey: () -> Unit,
    private val onOpenHome: () -> Unit,
    private val onCloseOverlay: () -> Unit,
    private val onMarkConfused: () -> Unit = {}
) {
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val density = context.resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private var rootView: LinearLayout? = null
    private var collapsedPill: LinearLayout? = null
    private var expandedPanel: LinearLayout? = null
    private var pillLabel: TextView? = null
    private var panelHeaderText: TextView? = null
    private var panelCaptionText: TextView? = null
    private var panelChapterText: TextView? = null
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
                gravity = Gravity.TOP or Gravity.START
                x = dp(16)
                y = dp(140)
            }

            val container = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = makeBox("#F0102A26", 24f, "#2E4F48", 1.5f)
                elevation = dp(10).toFloat()
            }

            // ── Collapsed Pill ──
            val pill = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(9), dp(14), dp(9))
            }
            val pText = TextView(context).apply {
                text = "⚪ 00:00 · 展开 ▾"
                setTextColor(Color.parseColor("#E8F6F0"))
                textSize = 12.5f
                paint.isFakeBoldText = true
            }
            pill.addView(pText)

            // ── Expanded Card ──
            val panel = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
                visibility = View.GONE
            }

            val topRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val headerTv = TextView(context).apply {
                text = "⚪ 00:00 · 待机"
                setTextColor(Color.parseColor("#E8F6F0"))
                textSize = 12.5f
                paint.isFakeBoldText = true
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val collapseBtn = makeMiniBtn("收起", "#2E4F48", heightDp = 28) {
                setExpanded(false)
            }
            val closeBtn = makeMiniBtn("✕", "#4B3A3A", heightDp = 28) {
                onCloseOverlay()
            }
            topRow.addView(headerTv)
            topRow.addView(collapseBtn)
            topRow.addView(spacer(dp(6)))
            topRow.addView(closeBtn)

            val btnRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(8), 0, dp(8))
                layoutParams = LinearLayout.LayoutParams(dp(316), LinearLayout.LayoutParams.WRAP_CONTENT)
            }
            val actionBtnParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            val actionLabels = listOf(
                Triple("🖼️PPT", "#1D6F63", onCapturePpt),
                Triple("📷板书", "#0D9488", onOpenCamera),
                Triple("🔖重点", "#D97706", onMarkKey),
                Triple("❓不懂", "#7C3AED", onMarkConfused),
                Triple("↙主页", "#33534D", onOpenHome)
            )
            actionLabels.forEachIndexed { index, item ->
                if (index > 0) btnRow.addView(spacer(dp(4)))
                val btn = makeMiniBtn(
                    label = item.first,
                    bgHex = item.second,
                    heightDp = 36,
                    hPadDp = 2,
                    textSize = 10.5f,
                    onClick = item.third
                )
                btn.layoutParams = LinearLayout.LayoutParams(
                    actionBtnParams.width,
                    actionBtnParams.height,
                    actionBtnParams.weight
                )
                btnRow.addView(btn)
            }

            val captionTv = TextView(context).apply {
                text = "等待语音或点击截PPT/拍板书..."
                setTextColor(Color.parseColor("#E8F6F0"))
                textSize = 11.5f
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                maxWidth = dp(296)
                background = makeBox("#163630", 10f, "#28544B", 1f)
                setPadding(dp(10), dp(7), dp(10), dp(7))
            }

            val chapterTv = TextView(context).apply {
                text = ""
                setTextColor(Color.parseColor("#7CE8D3"))
                textSize = 11f
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                maxWidth = dp(296)
                background = makeBox("#123B34", 10f, "#28544B", 1f)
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
            panel.addView(btnRow)
            panel.addView(captionTv)
            panel.addView(chapterTv)

            container.addView(pill)
            container.addView(panel)

            attachDragListener(pill) { setExpanded(true) }
            attachDragListener(headerTv, null)

            rootView = container
            collapsedPill = pill
            expandedPanel = panel
            pillLabel = pText
            panelHeaderText = headerTv
            panelCaptionText = captionTv
            panelChapterText = chapterTv
            layoutParams = lp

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
                val spike = rhythmLabel == "高能强调"
                val dot = when {
                    !isListening -> "⚪"
                    deskGuard -> "🛡️"
                    spike -> "🔥"
                    else -> "🟢"
                }
                val detail = when {
                    !isListening -> ""
                    deskGuard -> " · 护盾"
                    else -> " · ${liveDb}dB"
                }
                val rhythmPart = if (isListening && rhythmLabel.isNotBlank() && rhythmLabel != "待机") {
                    " · $rhythmLabel"
                } else {
                    ""
                }

                pillLabel?.text = if (isListening) {
                    "$dot $clock$detail$linkTag · 展开 ▾"
                } else {
                    "⚪ $clock$linkTag · 展开 ▾"
                }
                panelHeaderText?.text = if (isListening) {
                    "$dot $clock$detail$rhythmPart$linkTag"
                } else {
                    "⚪ $clock · 待机$linkTag"
                }

                if (listeningActive != isListening) {
                    listeningActive = isListening
                    applyRootBackground()
                }

                if (caption.isNotBlank()) {
                    panelCaptionText?.text = caption
                }
                if (liveChapter.isNotBlank()) {
                    panelChapterText?.text = liveChapter
                    panelChapterText?.visibility = View.VISIBLE
                } else {
                    panelChapterText?.visibility = View.GONE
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
        try {
            windowManager.removeView(view)
        } catch (_: Throwable) {
        }
        rootView = null
        collapsedPill = null
        expandedPanel = null
        pillLabel = null
        panelHeaderText = null
        panelCaptionText = null
        panelChapterText = null
        layoutParams = null
        expanded = false
    }

    private fun setExpanded(open: Boolean) {
        expanded = open
        collapsedPill?.visibility = if (open) View.GONE else View.VISIBLE
        expandedPanel?.visibility = if (open) View.VISIBLE else View.GONE
        applyRootBackground()
    }

    private fun applyRootBackground() {
        val border = if (listeningActive) "#2EB8A0" else "#2E4F48"
        rootView?.background = if (expanded) {
            makeBox("#F0102A26", 16f, border, 1f)
        } else {
            makeBox("#F0102A26", 24f, border, 1.5f)
        }
    }

    private fun attachDragListener(target: View, onTap: (() -> Unit)?) {
        var startX = 0
        var startY = 0
        var downRawX = 0f
        var downRawY = 0f
        var moved = false

        target.setOnTouchListener { _, event ->
            val lp = layoutParams ?: return@setOnTouchListener false
            val rv = rootView ?: return@setOnTouchListener false
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = lp.x
                    startY = lp.y
                    downRawX = event.rawX
                    downRawY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downRawX).toInt()
                    val dy = (event.rawY - downRawY).toInt()
                    if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                        moved = true
                        lp.x = startX + dx
                        lp.y = startY + dy
                        try {
                            windowManager.updateViewLayout(rv, lp)
                        } catch (_: Throwable) {
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        onTap?.invoke()
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun makeMiniBtn(
        label: String,
        bgHex: String,
        heightDp: Int,
        hPadDp: Int = 10,
        textSize: Float = 11.5f,
        onClick: () -> Unit
    ): TextView =
        TextView(context).apply {
            text = label
            setTextColor(Color.WHITE)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, textSize)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            paint.isFakeBoldText = true
            gravity = Gravity.CENTER
            minHeight = dp(heightDp)
            background = makeBox(bgHex, 10f, null, 0f)
            setPadding(dp(hPadDp), dp(4), dp(hPadDp), dp(4))
            setOnClickListener { onClick() }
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
