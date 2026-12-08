package com.classradar.app.service

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.classradar.app.R
import com.classradar.app.core.CoreLogic
import kotlin.math.abs

class FloatingOverlayController(
    private val context: Context,
    private val onCapturePpt: () -> Unit,
    private val onOpenCamera: () -> Unit,
    private val onMarkKey: () -> Unit,
    private val onOpenHome: () -> Unit
) {
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val density = context.resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private var rootView: LinearLayout? = null
    private var collapsedPill: LinearLayout? = null
    private var expandedPanel: LinearLayout? = null
    private var pillLabel: TextView? = null
    private var panelHeaderText: TextView? = null
    private var panelCaptionText: TextView? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var expanded = false

    val isShowing: Boolean
        get() = rootView != null

    fun show(): Boolean {
        if (!Settings.canDrawOverlays(context)) return false
        if (rootView != null) return true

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
            setBackgroundResource(R.drawable.bg_floating_pill)
            elevation = dp(8).toFloat()
        }

        // ── Collapsed Pill ──
        val pill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        val pText = TextView(context).apply {
            text = "🔴 00:00 · 雷达"
            setTextColor(Color.WHITE)
            textSize = 12.5f
            paint.isFakeBoldText = true
        }
        pill.addView(pText)

        // ── Expanded Toolbar ──
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(8))
            visibility = View.GONE
        }

        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val headerTv = TextView(context).apply {
            text = "🔴 00:00 · 录音中"
            setTextColor(Color.WHITE)
            textSize = 12f
            paint.isFakeBoldText = true
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val collapseBtn = makeMiniBtn("收起 —", "#334155") {
            setExpanded(false)
        }
        topRow.addView(headerTv)
        topRow.addView(collapseBtn)

        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(6), 0, dp(6))
        }
        btnRow.addView(makeMiniBtn("🖼️ 截PPT", "#2563EB") { onCapturePpt() })
        btnRow.addView(spacer(dp(5)))
        btnRow.addView(makeMiniBtn("📷 拍板书", "#059669") { onOpenCamera() })
        btnRow.addView(spacer(dp(5)))
        btnRow.addView(makeMiniBtn("🔖 标重点", "#D97706") { onMarkKey() })
        btnRow.addView(spacer(dp(5)))
        btnRow.addView(makeMiniBtn("↙ 主页", "#475569") { onOpenHome() })

        val captionTv = TextView(context).apply {
            text = "等待语音或点击截PPT/拍板书..."
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 11.5f
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = dp(276)
        }

        panel.addView(topRow)
        panel.addView(btnRow)
        panel.addView(captionTv)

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
        layoutParams = lp

        windowManager.addView(container, lp)
        return true
    }

    fun updateStatus(isListening: Boolean, elapsedSec: Int, screenLinked: Boolean, caption: String) {
        val dot = if (isListening) "🔴" else "⚪"
        val clock = CoreLogic.formatClock(elapsedSec)
        val linkTag = if (screenLinked) " · PPT已联动" else ""
        pillLabel?.text = "$dot $clock$linkTag"
        panelHeaderText?.text = "$dot $clock${if (isListening) " · 听课中" else " · 待机"}$linkTag"
        if (caption.isNotBlank()) {
            panelCaptionText?.text = caption
        }
    }

    fun hide() {
        val view = rootView ?: return
        try {
            windowManager.removeView(view)
        } catch (_: Exception) {
        }
        rootView = null
        collapsedPill = null
        expandedPanel = null
        pillLabel = null
        panelHeaderText = null
        panelCaptionText = null
        layoutParams = null
        expanded = false
    }

    private fun setExpanded(open: Boolean) {
        expanded = open
        collapsedPill?.visibility = if (open) View.GONE else View.VISIBLE
        expandedPanel?.visibility = if (open) View.VISIBLE else View.GONE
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
                        } catch (_: Exception) {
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

    private fun makeMiniBtn(label: String, bgHex: String, onClick: () -> Unit): TextView =
        TextView(context).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = 11.5f
            paint.isFakeBoldText = true
            setBackgroundColor(Color.parseColor(bgHex))
            setPadding(dp(8), dp(6), dp(8), dp(6))
            setOnClickListener { onClick() }
        }

    private fun spacer(widthPx: Int): View =
        View(context).apply {
            layoutParams = LinearLayout.LayoutParams(widthPx, 1)
        }

    private fun dp(v: Int): Int = (v * density).toInt()
}
