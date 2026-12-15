package com.classradar.app.ui

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatDialog
import androidx.core.graphics.ColorUtils
import com.classradar.app.R
import com.classradar.app.core.StudyForecastEngine
import com.classradar.app.core.StudyForecastEngine.FocusTimerState
import com.google.android.material.button.MaterialButton
import kotlin.math.roundToInt

class FocusTimerModel : androidx.lifecycle.ViewModel() {
    var countdown: StudyForecastEngine.FocusCountdown? = null
}

class FocusTimerDialog(
    context: Context,
    private val countdown: StudyForecastEngine.FocusCountdown,
    private val onFocusCompleted: (minutes: Int) -> Unit
) : AppCompatDialog(context, R.style.Theme_ClassRadar) {
    private val braun = UiStyle.isBraun(this.context)
    private val paper = if (braun) UiStyle.braunWindowColor(this.context) else this.context.getColor(R.color.readwise_paper)
    private val accent = if (braun) UiStyle.BRAUN_YELLOW else this.context.getColor(R.color.home_primary)
    private val ink = if (braun) 0xFFF2F0EA.toInt() else this.context.getColor(R.color.home_ink)
    private val border = ColorUtils.blendARGB(paper, ink, 0.40f)
    private val onAccent = if (ColorUtils.calculateContrast(paper, accent) >= 4.5) paper else UiStyle.BRAUN_INK
    private val handler = Handler(Looper.getMainLooper())
    private val presets = listOf(15, 25, 45)
    private val presetButtons = mutableListOf<MaterialButton>()
    private lateinit var dial: FocusDial
    private lateinit var status: TextView
    private lateinit var toggle: MaterialButton
    private lateinit var finish: MaterialButton
    private val minutes get() = countdown.state.totalSec / 60
    private val state get() = countdown.state
    private val tick = Runnable { updateCountdown() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportRequestWindowFeature(Window.FEATURE_NO_TITLE)
        setCanceledOnTouchOutside(false)
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(16), dp(16), dp(16), dp(12))
        }
        panel.addView(TextView(context).apply {
            text = "专注复习"
            textSize = 20f
            setTextColor(ink)
            setTypeface(if (braun) Typeface.MONOSPACE else Typeface.SERIF, Typeface.BOLD)
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        status = TextView(context).apply {
            textSize = 13f
            setTextColor(ink)
            gravity = Gravity.CENTER
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        panel.addView(status, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(4) })

        val presetRow = LinearLayout(context)
        for (preset in presets) {
            val button = button("$preset 分") { resetTimer(preset) }.apply { cornerRadius = dp(24) }
            presetButtons.add(button)
            addWeightedButton(presetRow, button)
        }
        panel.addView(presetRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) })

        dial = FocusDial(context, braun, accent, ink, border)
        panel.addView(dial, LinearLayout.LayoutParams(MATCH_PARENT, dp(188)))

        val controls = LinearLayout(context)
        toggle = button("开始") { toggleTimer() }
        styleButton(toggle, filled = true)
        addWeightedButton(controls, toggle)
        addWeightedButton(controls, button("重置") { resetTimer(minutes) })
        addWeightedButton(controls, button("关闭") { dismiss() })
        panel.addView(controls, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        finish = button("提前完成并记录") { finishEarly() }
        panel.addView(finish, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) })

        setContentView(ScrollView(context).apply {
            background = GradientDrawable().apply {
                setColor(paper)
                setStroke(dp(1), border)
                cornerRadius = dp(if (braun) 12 else 22).toFloat()
            }
            addView(panel, MATCH_PARENT, WRAP_CONTENT)
        })
        render(animate = false)
    }

    override fun onStart() {
        super.onStart()
        if (state.running) updateCountdown()
        window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.CENTER)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0.45f)
            setLayout((context.resources.displayMetrics.widthPixels - dp(28)).coerceAtMost(dp(400)), WRAP_CONTENT)
        }
    }

    override fun dismiss() {
        handler.removeCallbacks(tick)
        super.dismiss()
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacks(tick)
        super.onDetachedFromWindow()
    }

    private fun toggleTimer() {
        handler.removeCallbacks(tick)
        countdown.toggle(SystemClock.elapsedRealtime())?.let(onFocusCompleted)
        if (state.running) scheduleTick()
        render(animate = true)
    }

    private fun resetTimer(preset: Int) {
        handler.removeCallbacks(tick)
        countdown.reset(preset)
        render(animate = false)
    }

    private fun updateCountdown() {
        countdown.sync(SystemClock.elapsedRealtime())?.let(onFocusCompleted)
        render(animate = true)
        if (state.running) scheduleTick()
    }

    private fun scheduleTick() {
        handler.removeCallbacks(tick)
        handler.postDelayed(tick, (countdown.nextTickMs - SystemClock.elapsedRealtime()).coerceAtLeast(1L))
    }

    private fun finishEarly() {
        handler.removeCallbacks(tick)
        countdown.finish(SystemClock.elapsedRealtime())?.let(onFocusCompleted)
        render(animate = false)
    }

    private fun render(animate: Boolean) {
        val started = state.running || countdown.remainingMs < state.totalSec * 1000L
        val nextStatus = when {
            state.completed -> "本次专注已记录"
            state.running -> "专注中"
            started -> "已暂停"
            else -> "选择时长，准备开始"
        }
        if (status.text != nextStatus) status.text = nextStatus
        val toggleLabel = if (state.running) "暂停" else if (started) "继续" else "开始"
        if (toggle.text != toggleLabel) toggle.text = toggleLabel
        toggle.isEnabled = !state.completed
        finish.isEnabled = started && !state.completed
        presets.zip(presetButtons).forEach { (preset, button) ->
            val selected = preset == minutes
            if (button.isSelected != selected) {
                button.isSelected = selected
                styleButton(button, filled = selected)
            }
        }
        dial.display(state, animate)
    }

    private fun button(label: String, action: () -> Unit) = MaterialButton(context).apply {
        text = label
        isAllCaps = false
        textSize = 13f
        minimumWidth = 0
        setMinWidth(0)
        minHeight = dp(48)
        insetTop = 0
        insetBottom = 0
        setPadding(dp(4), 0, dp(4), 0)
        cornerRadius = dp(if (braun) 8 else 12)
        strokeWidth = dp(1)
        rippleColor = ColorStateList.valueOf(ColorUtils.setAlphaComponent(ink, 46))
        styleButton(this, filled = false)
        setOnClickListener { action() }
    }

    private fun styleButton(button: MaterialButton, filled: Boolean) {
        val disabled = intArrayOf(-android.R.attr.state_enabled)
        val normal = intArrayOf()
        button.backgroundTintList = ColorStateList.valueOf(if (filled) accent else paper)
        button.strokeColor = ColorStateList.valueOf(if (filled) accent else border)
        val foreground = if (filled) onAccent else ink
        button.setTextColor(ColorStateList(arrayOf(disabled, normal), intArrayOf(
            ColorUtils.blendARGB(foreground, if (filled) accent else paper, 0.44f), foreground
        )))
    }

    private fun addWeightedButton(row: LinearLayout, button: MaterialButton) {
        row.addView(button, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
            if (row.childCount > 0) marginStart = dp(6)
        })
    }

    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).roundToInt()

    private class FocusDial(
        context: Context,
        private val braun: Boolean,
        private val accent: Int,
        private val ink: Int,
        private val track: Int
    ) : View(context) {
        private val density = resources.displayMetrics.density
        private val ring = RectF()
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val digits = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ink
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        private var clock = ""
        private var progress = 0f
        private var target = 0f
        private var animator: ValueAnimator? = null

        fun display(state: FocusTimerState, animate: Boolean) {
            val label = StudyForecastEngine.formatTimerClock(state.remainingSec)
            if (clock != label) {
                clock = label
                contentDescription = "剩余 ${state.remainingSec / 60} 分 ${state.remainingSec % 60} 秒"
            }
            val next = StudyForecastEngine.progressFraction(state)
            if (target != next || !animate) {
                target = next
                animator?.cancel()
                animator = if (animate && isAttachedToWindow) {
                    ValueAnimator.ofFloat(progress, next).apply {
                        duration = 200L
                        addUpdateListener {
                            progress = it.animatedValue as Float
                            invalidate()
                        }
                        start()
                    }
                } else {
                    progress = next
                    null
                }
            }
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val radius = (minOf(cx, cy) - 21f * density).coerceAtLeast(0f)
            if (radius == 0f) return
            ring.set(cx - radius, cy - radius, cx + radius, cy + radius)
            if (braun) {
                paint.color = track
                paint.strokeWidth = density
                canvas.save()
                for (tick in 0 until 36) {
                    val tickLength = if (tick % 3 == 0) 7f else 3f
                    canvas.drawLine(cx, ring.top - 8f * density, cx, ring.top - (8f + tickLength) * density, paint)
                    canvas.rotate(10f, cx, cy)
                }
                canvas.restore()
            }
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 6f * density
            paint.strokeCap = if (braun) Paint.Cap.BUTT else Paint.Cap.ROUND
            paint.color = track
            canvas.drawOval(ring, paint)
            if (progress > 0f) {
                paint.color = accent
                canvas.drawArc(ring, -90f, 360f * progress, false, paint)
            }
            paint.style = Paint.Style.FILL
            digits.textSize = minOf(38f * density, radius * 0.51f)
            canvas.drawText(clock, cx, cy - (digits.ascent() + digits.descent()) / 2f, digits)
        }

        override fun onDetachedFromWindow() {
            animator?.cancel()
            animator = null
            super.onDetachedFromWindow()
        }
    }
}
