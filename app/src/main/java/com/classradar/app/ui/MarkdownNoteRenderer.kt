package com.classradar.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import android.text.style.ReplacementSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import com.classradar.app.R
import com.classradar.app.core.NoteFormatter
import com.classradar.app.core.NoteFormatter.NoteBlock
import kotlin.math.roundToInt

object MarkdownNoteRenderer {

    private data class Palette(
        val ink: Int,
        val inkSecondary: Int,
        val primary: Int,
        val muted: Int,
        val headingBg: Int,
        val codeBg: Int,
        val codeInk: Int,
        val checkBorder: Int,
        val checkFill: Int,
        val onPrimary: Int
    )

    private fun palette(context: Context): Palette {
        val night = UiStyle.isNight(context)
        if (UiStyle.isBraun(context)) {
            return if (night) {
                Palette(
                    ink = Color.parseColor("#EDEBE6"),
                    inkSecondary = Color.parseColor("#C9C7C0"),
                    primary = Color.parseColor("#EDEBE6"),
                    muted = Color.parseColor("#A9A7A1"),
                    headingBg = Color.parseColor("#2E2E2B"),
                    codeBg = UiStyle.braunWindowColor(context),
                    codeInk = Color.parseColor("#EDEBE6"),
                    checkBorder = Color.parseColor("#706E67"),
                    checkFill = Color.parseColor("#1C1C1B"),
                    onPrimary = Color.parseColor("#1C1C1B")
                )
            } else {
                Palette(
                    ink = Color.parseColor("#222221"),
                    inkSecondary = Color.parseColor("#5C5B57"),
                    primary = Color.parseColor("#222221"),
                    muted = Color.parseColor("#5C5B57"),
                    headingBg = Color.parseColor("#E8E6DF"),
                    codeBg = UiStyle.braunWindowColor(context),
                    codeInk = Color.parseColor("#EDEBE6"),
                    checkBorder = Color.parseColor("#827F77"),
                    checkFill = Color.WHITE,
                    onPrimary = Color.WHITE
                )
            }
        }
        return if (night) {
            Palette(
                ink = Color.parseColor("#EFEFE8"),
                inkSecondary = Color.parseColor("#C9C8BE"),
                primary = Color.parseColor("#A8BE30"),
                muted = Color.parseColor("#9D9D93"),
                headingBg = Color.parseColor("#252A1B"),
                codeBg = Color.parseColor("#1C1E17"),
                codeInk = Color.parseColor("#D1E043"),
                checkBorder = Color.parseColor("#6C705E"),
                checkFill = Color.parseColor("#151612"),
                onPrimary = Color.parseColor("#151612")
            )
        } else {
            Palette(
                ink = Color.parseColor("#292929"),
                inkSecondary = Color.parseColor("#4E4D4B"),
                primary = Color.parseColor("#5B6F00"),
                muted = Color.parseColor("#72726E"),
                headingBg = Color.parseColor("#F2F6E1"),
                codeBg = Color.parseColor("#F2F2EC"),
                codeInk = Color.parseColor("#434625"),
                checkBorder = Color.parseColor("#827F72"),
                checkFill = Color.WHITE,
                onPrimary = Color.WHITE
            )
        }
    }

    fun render(
        context: Context,
        container: LinearLayout,
        markdown: String,
        emptyPlaceholder: String = "课后点击上方按钮，自动提炼核心知识点、作业截止时间与 3 分钟复盘清单。",
        onToggleChecklist: ((Int) -> Unit)? = null
    ) {
        container.removeAllViews()
        val colors = palette(context)
        val blocks = NoteFormatter.parseBlocks(markdown)
        if (blocks.isEmpty()) {
            val emptyTv = TextView(context).apply {
                text = emptyPlaceholder
                setTextColor(colors.muted)
                textSize = 13.5f
                setLineSpacing(0f, 1.4f)
                setPadding(dp(context, 4), dp(context, 10), dp(context, 4), dp(context, 10))
            }
            container.addView(emptyTv)
            return
        }

        blocks.forEachIndexed { idx, block ->
            when (block) {
                is NoteBlock.Heading -> container.addView(buildHeadingView(context, colors, block, isFirst = idx == 0))
                is NoteBlock.Bullet -> container.addView(buildBulletView(context, colors, block))
                is NoteBlock.Checklist -> container.addView(buildChecklistView(context, colors, block, onToggleChecklist))
                is NoteBlock.Paragraph -> container.addView(buildParagraphView(context, colors, block))
            }
        }
    }

    fun formatInline(context: Context, raw: String): CharSequence {
        val colors = palette(context)
        val runs = NoteFormatter.parseInline(raw)
        if (runs.isEmpty()) return raw
        val ssb = SpannableStringBuilder()
        val density = context.resources.displayMetrics.density
        for (run in runs) {
            val start = ssb.length
            ssb.append(run.text)
            val end = ssb.length
            when {
                run.code -> {
                    ssb.setSpan(
                        InlineCodeSpan(
                            bgColor = colors.codeBg,
                            textColor = colors.codeInk,
                            cornerRadius = 5f * density,
                            padH = 5f * density
                        ),
                        start,
                        end,
                        Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                }
                run.bold -> {
                    ssb.setSpan(StyleSpan(Typeface.BOLD), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                    ssb.setSpan(ForegroundColorSpan(colors.ink), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
        }
        return ssb
    }

    private fun buildHeadingView(
        context: Context,
        colors: Palette,
        block: NoteBlock.Heading,
        isFirst: Boolean
    ): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                setColor(colors.headingBg)
                cornerRadius = dp(context, 10).toFloat()
            }
            setPadding(dp(context, 10), dp(context, 8), dp(context, 12), dp(context, 8))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = if (isFirst) 0 else dp(context, 14)
                bottomMargin = dp(context, 6)
            }
        }

        val accent = View(context).apply {
            background = GradientDrawable().apply {
                setColor(colors.primary)
                cornerRadius = dp(context, 3).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(dp(context, 4), dp(context, 16)).apply {
                marginEnd = dp(context, 8)
            }
        }

        val tv = TextView(context).apply {
            ViewCompat.setAccessibilityHeading(this, true)
            text = formatInline(context, block.text)
            setTextColor(colors.ink)
            textSize = if (block.level <= 2) 15.5f else 14.5f
            setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
            setTextIsSelectable(true)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        row.addView(accent)
        row.addView(tv)
        return row
    }

    private fun buildBulletView(context: Context, colors: Palette, block: NoteBlock.Bullet): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            val indentPx = if (block.indent > 0) dp(context, 16) else dp(context, 2)
            setPadding(indentPx, dp(context, 3), dp(context, 2), dp(context, 3))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val dot = TextView(context).apply {
            text = if (block.indent > 0) "◦" else "•"
            setTextColor(if (block.indent > 0) colors.muted else colors.primary)
            textSize = if (block.indent > 0) 13f else 15f
            setTypeface(null, Typeface.BOLD)
            setPadding(0, if (block.indent > 0) dp(context, 1) else 0, dp(context, 7), 0)
        }

        val body = TextView(context).apply {
            text = formatInline(context, block.text)
            setTextColor(if (block.indent > 0) colors.inkSecondary else colors.ink)
            textSize = if (block.indent > 0) 13.5f else 14f
            setLineSpacing(0f, 1.42f)
            setTextIsSelectable(true)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        row.addView(dot)
        row.addView(body)
        return row
    }

    private fun buildChecklistView(
        context: Context,
        colors: Palette,
        block: NoteBlock.Checklist,
        onToggleChecklist: ((Int) -> Unit)?
    ): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(context, 4), dp(context, 6), dp(context, 4), dp(context, 6))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            if (onToggleChecklist != null) {
                minimumHeight = dp(context, 48)
                isFocusable = true
                setOnClickListener { onToggleChecklist(block.lineIndex) }
            }
        }

        val box = TextView(context).apply {
            text = if (block.checked) "✓" else ""
            setTextColor(colors.onPrimary)
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                cornerRadius = dp(context, 5).toFloat()
                if (block.checked) {
                    setColor(colors.primary)
                } else {
                    setColor(colors.checkFill)
                    setStroke(dp(context, 1).coerceAtLeast(2), colors.checkBorder)
                }
            }
            layoutParams = LinearLayout.LayoutParams(dp(context, 19), dp(context, 19)).apply {
                marginEnd = dp(context, 9)
            }
        }

        val label = TextView(context).apply {
            text = formatInline(context, block.text)
            setTextColor(if (block.checked) colors.muted else colors.ink)
            textSize = 13.5f
            setLineSpacing(0f, 1.38f)
            if (block.checked) {
                paintFlags = paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
            }
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        row.contentDescription = context.getString(
            if (block.checked) R.string.note_task_done else R.string.note_task_open, label.text
        )
        row.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        box.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        label.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        row.addView(box)
        row.addView(label)
        return row
    }

    private fun buildParagraphView(context: Context, colors: Palette, block: NoteBlock.Paragraph): View =
        TextView(context).apply {
            text = formatInline(context, block.text)
            setTextColor(colors.ink)
            textSize = 14f
            setLineSpacing(0f, 1.42f)
            setTextIsSelectable(true)
            setPadding(dp(context, 2), dp(context, 4), dp(context, 2), dp(context, 4))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

    private class InlineCodeSpan(
        private val bgColor: Int,
        private val textColor: Int,
        private val cornerRadius: Float,
        private val padH: Float
    ) : ReplacementSpan() {
        private val rect = RectF()

        override fun getSize(
            paint: Paint,
            text: CharSequence,
            start: Int,
            end: Int,
            fm: Paint.FontMetricsInt?
        ): Int {
            val savedTypeface = paint.typeface
            val savedSize = paint.textSize
            paint.typeface = Typeface.MONOSPACE
            paint.textSize = savedSize * 0.88f
            val w = (paint.measureText(text, start, end) + padH * 2f).roundToInt()
            paint.typeface = savedTypeface
            paint.textSize = savedSize
            return w
        }

        override fun draw(
            canvas: Canvas,
            text: CharSequence,
            start: Int,
            end: Int,
            x: Float,
            top: Int,
            y: Int,
            bottom: Int,
            paint: Paint
        ) {
            val savedColor = paint.color
            val savedTypeface = paint.typeface
            val savedSize = paint.textSize

            paint.typeface = Typeface.MONOSPACE
            paint.textSize = savedSize * 0.88f
            val textW = paint.measureText(text, start, end)
            val fm = paint.fontMetrics
            val boxTop = y + fm.ascent - 2f
            val boxBottom = y + fm.descent + 2f

            paint.color = bgColor
            rect.set(x, boxTop, x + textW + padH * 2f, boxBottom)
            canvas.drawRoundRect(rect, cornerRadius, cornerRadius, paint)

            paint.color = textColor
            canvas.drawText(text, start, end, x + padH, y.toFloat(), paint)

            paint.color = savedColor
            paint.typeface = savedTypeface
            paint.textSize = savedSize
        }
    }

    private fun dp(context: Context, v: Int): Int =
        (v * context.resources.displayMetrics.density).roundToInt()
}
