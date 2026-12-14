package com.classradar.app.ui

import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.classradar.app.R
import com.classradar.app.core.CoreLogic
import com.classradar.app.core.SpacedRepetitionEngine
import kotlin.math.roundToInt

/**
 * 今日到期跨课 SM-2 复习工作室：翻面闪卡 + 四级毫秒预测 + 完成成就卡。
 */
object DailyReviewDialog {

    fun show(
        context: Context,
        dueItems: List<SpacedRepetitionEngine.DueCardItem>,
        todayEpochDay: Long,
        onCardRated: (sessionId: String, updatedCard: CoreLogic.Flashcard) -> Unit,
        onFinished: (reviewedCount: Int) -> Unit
    ) {
        val dialog = Dialog(context, R.style.Theme_ClassRadar)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val density = context.resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density).toInt()

        val chrome = color(context, R.color.home_chrome)
        val primary = color(context, R.color.home_primary)
        val primaryDark = color(context, R.color.primary_dark)
        val ink = color(context, R.color.home_ink)
        val muted = color(context, R.color.home_muted)
        val border = color(context, R.color.home_border)
        val mint = color(context, R.color.home_mint)
        val readwisePaper = color(context, R.color.readwise_paper)
        val readwiseBorder = color(context, R.color.readwise_border)
        val deck1Color = color(context, R.color.readwise_deck_1)
        val deck2Color = color(context, R.color.readwise_deck_2)
        val highlighter = color(context, R.color.highlighter)
        val isBraun = UiStyle.isBraun(context)
        val onPrimary = if (isBraun) UiStyle.BRAUN_INK else readableOn(primary, chrome, Color.WHITE)
        val ctaBg = if (isBraun) UiStyle.BRAUN_YELLOW else primary
        val cardCorner = if (isBraun) 10f else 14f

        fun markerBackground(fillColor: Int): android.graphics.drawable.Drawable =
            object : android.graphics.drawable.Drawable() {
                private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                    color = fillColor
                }

                override fun draw(canvas: android.graphics.Canvas) {
                    val b = bounds
                    val top = b.top + b.height() * 0.45f
                    val radius = dp(3).toFloat()
                    canvas.drawRoundRect(
                        b.left.toFloat(),
                        top,
                        b.right.toFloat(),
                        b.bottom.toFloat(),
                        radius,
                        radius,
                        paint
                    )
                }

                override fun setAlpha(alpha: Int) {
                    paint.alpha = alpha
                }

                override fun setColorFilter(cf: android.graphics.ColorFilter?) {
                    paint.colorFilter = cf
                }

                @Deprecated("Deprecated in Java")
                override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
            }

        var index = 0
        var reviewed = 0
        var flipped = false
        var notified = false

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(16))
            background = roundedBox(context, chrome, if (isBraun) 16f else 20f, border, 1f)
        }

        val eyebrow = TextView(context).apply {
            text = if (isBraun) "SPEC · REVIEW" else "DAILY REVIEW"
            textSize = 10f
            typeface = if (isBraun) Typeface.MONOSPACE else Typeface.SERIF
            letterSpacing = 0.14f
            setTextColor(muted)
        }
        val counter = TextView(context).apply {
            text = "0 / 0"
            textSize = 15f
            typeface = if (isBraun) Typeface.MONOSPACE else Typeface.SERIF
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(ink)
        }
        val headerLeft = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(eyebrow)
            addView(counter)
        }
        val closeBtn = TextView(context).apply {
            text = "✕"
            textSize = 16f
            setTextColor(muted)
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(2), dp(8), dp(2))
            isClickable = true
            setOnClickListener { dialog.dismiss() }
        }
        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topRow.addView(
            headerLeft,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        topRow.addView(closeBtn)

        val progress = ProgressBar(
            context,
            null,
            android.R.attr.progressBarStyleHorizontal
        ).apply {
            max = 1
            progress = 0
            progressTintList = ColorStateList.valueOf(primary)
            progressBackgroundTintList = ColorStateList.valueOf(border)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(6)
            ).apply { topMargin = dp(8) }
        }

        val courseChip = TextView(context).apply {
            textSize = 11.5f
            setTextColor(ink)
            setTypeface(null, Typeface.BOLD)
            background = roundedBox(context, mint, 8f, null, 0f)
            setPadding(dp(9), dp(4), dp(9), dp(4))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val badge = TextView(context).apply {
            textSize = 10.5f
            setTextColor(muted)
            background = roundedBox(context, readwisePaper, 8f, border, 1f)
            setPadding(dp(9), dp(4), dp(9), dp(4))
            maxLines = 1
        }
        val metaRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }
        metaRow.addView(courseChip)
        metaRow.addView(
            View(context),
            LinearLayout.LayoutParams(0, 1, 1f)
        )
        metaRow.addView(
            badge,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(8) }
        )

        val cardLabel = TextView(context).apply {
            text = "问题"
            textSize = 11.5f
            setTextColor(muted)
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(4), dp(1), dp(4), dp(1))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val separatorDots = TextView(context).apply {
            text = "· · ·"
            textSize = 12f
            typeface = Typeface.SERIF
            setTextColor(muted)
            alpha = 0.7f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
        }
        val cardContent = TextView(context).apply {
            textSize = 18f
            setTextColor(ink)
            setLineSpacing(dp(5).toFloat(), 1f)
        }
        val cardInner = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(18))
        }
        cardInner.addView(cardLabel)
        cardInner.addView(separatorDots)
        cardInner.addView(
            cardContent,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        )
        val cardScroll = ScrollView(context).apply {
            isFillViewport = true
            addView(
                cardInner,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
        val hangingQuote = TextView(context).apply {
            text = "“"
            textSize = 54f
            typeface = Typeface.SERIF
            setTextColor(ink)
            alpha = 0.12f
            includeFontPadding = false
            setPadding(dp(12), dp(2), 0, 0)
            visibility = if (isBraun) View.GONE else View.VISIBLE
        }
        val cardView = FrameLayout(context).apply {
            background = roundedBox(context, readwisePaper, cardCorner, readwiseBorder, 1f)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            ).apply { bottomMargin = dp(14) }
            addView(
                hangingQuote,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP or Gravity.START
                )
            )
            addView(
                cardScroll,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
            isClickable = true
        }
        val deckBack2 = View(context).apply {
            background = roundedBox(context, deck2Color, cardCorner, readwiseBorder, 1f)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            ).apply {
                leftMargin = dp(16)
                rightMargin = dp(16)
                topMargin = dp(14)
            }
        }
        val deckBack1 = View(context).apply {
            background = roundedBox(context, deck1Color, cardCorner, readwiseBorder, 1f)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            ).apply {
                leftMargin = dp(8)
                rightMargin = dp(8)
                topMargin = dp(7)
                bottomMargin = dp(7)
            }
        }
        val deckContainer = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(264)
            ).apply { topMargin = dp(12) }
            addView(deckBack2)
            addView(deckBack1)
            addView(cardView)
        }

        fun ratingButton(label: String, bgColor: Int, foreground: Int): TextView =
            TextView(context).apply {
                text = label
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                setTextColor(foreground)
                background = roundedBox(context, bgColor, 12f, null, 0f)
                setPadding(dp(6), dp(10), dp(6), dp(10))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                isClickable = true
            }

        val ratingButtons = listOf(
            ratingButton("忘了（明天）", border, ink),
            ratingButton("模糊", mint, primaryDark),
            ratingButton("记得", ink, chrome),
            ratingButton("秒懂", primary, onPrimary)
        )
        val ratingRowOne = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        ratingRowOne.addView(
            ratingButtons[0],
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        ratingRowOne.addView(View(context), LinearLayout.LayoutParams(dp(8), 1))
        ratingRowOne.addView(
            ratingButtons[1],
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        val ratingRowTwo = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        ratingRowTwo.addView(
            ratingButtons[2],
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        ratingRowTwo.addView(View(context), LinearLayout.LayoutParams(dp(8), 1))
        ratingRowTwo.addView(
            ratingButtons[3],
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        val ratingContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            addView(ratingRowOne)
            addView(
                ratingRowTwo,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(8) }
            )
        }

        val showAnswerBtn = TextView(context).apply {
            text = "显示答案"
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(onPrimary)
            background = roundedBox(context, ctaBg, if (isBraun) 10f else 14f, null, 0f)
            setPadding(0, dp(13), 0, dp(13))
            isClickable = true
        }
        val actions = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(14) }
        }
        actions.addView(
            showAnswerBtn,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        actions.addView(
            ratingContainer,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4) }
        )

        val completionSubtitle = TextView(context).apply {
            textSize = 13f
            setTextColor(muted)
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(18))
        }
        val doneBtn = TextView(context).apply {
            text = "完成"
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(onPrimary)
            background = roundedBox(context, ctaBg, if (isBraun) 10f else 14f, null, 0f)
            setPadding(dp(28), dp(10), dp(28), dp(10))
            isClickable = true
            setOnClickListener { dialog.dismiss() }
        }
        val completion = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(0, dp(34), 0, dp(18))
        }
        completion.addView(
            TextView(context).apply {
                text = "🎉"
                textSize = 46f
                gravity = Gravity.CENTER
            }
        )
        completion.addView(
            TextView(context).apply {
                text = "今日复习完成"
                textSize = 20f
                setTypeface(null, Typeface.BOLD)
                setTextColor(ink)
                gravity = Gravity.CENTER
                setPadding(0, dp(10), 0, 0)
            }
        )
        completion.addView(completionSubtitle)
        completion.addView(doneBtn)

        root.addView(topRow)
        root.addView(progress)
        root.addView(metaRow)
        root.addView(deckContainer)
        root.addView(actions)
        root.addView(completion)

        fun badgeText(item: SpacedRepetitionEngine.DueCardItem): String {
            val card = item.card
            if (card.lastReviewedEpochDay <= 0L) return "首次复习"
            val percent = (
                SpacedRepetitionEngine.estimateRetention(card, todayEpochDay) * 100.0
                ).roundToInt().coerceIn(0, 100)
            return if (item.overdueDays > 0) {
                "记忆保持率 $percent% · 超期 ${item.overdueDays} 天"
            } else {
                "记忆保持率 $percent% · 今日到期"
            }
        }

        fun updateRatingLabels(card: CoreLogic.Flashcard) {
            ratingButtons[0].text = context.getString(
                R.string.review_rating_inline, context.getString(R.string.review_again), SpacedRepetitionEngine.previewIntervalLabel(card, SpacedRepetitionEngine.QUALITY_AGAIN, todayEpochDay)
            )
            ratingButtons[1].text = context.getString(
                R.string.review_rating_inline, context.getString(R.string.review_hard), SpacedRepetitionEngine.previewIntervalLabel(card, SpacedRepetitionEngine.QUALITY_HARD, todayEpochDay)
            )
            ratingButtons[2].text = context.getString(
                R.string.review_rating_inline, context.getString(R.string.review_good), SpacedRepetitionEngine.previewIntervalLabel(card, SpacedRepetitionEngine.QUALITY_GOOD, todayEpochDay)
            )
            ratingButtons[3].text = context.getString(
                R.string.review_rating_inline, context.getString(R.string.review_easy), SpacedRepetitionEngine.previewIntervalLabel(card, SpacedRepetitionEngine.QUALITY_EASY, todayEpochDay)
            )
        }

        fun showCompletion() {
            topRow.visibility = View.GONE
            progress.visibility = View.GONE
            metaRow.visibility = View.GONE
            deckContainer.visibility = View.GONE
            actions.visibility = View.GONE
            completion.visibility = View.VISIBLE
            completionSubtitle.text = if (reviewed == 0) {
                "今天没有到期的闪卡，保持节奏就好"
            } else {
                "共复习 $reviewed 张卡片"
            }
        }

        fun render() {
            if (index >= dueItems.size) {
                showCompletion()
                return
            }
            topRow.visibility = View.VISIBLE
            progress.visibility = View.VISIBLE
            metaRow.visibility = View.VISIBLE
            deckContainer.visibility = View.VISIBLE
            val remaining = dueItems.size - index
            deckBack1.visibility = if (remaining >= 2) View.VISIBLE else View.GONE
            deckBack2.visibility = if (remaining >= 3) View.VISIBLE else View.GONE
            actions.visibility = View.VISIBLE
            completion.visibility = View.GONE

            val item = dueItems[index]
            counter.text = context.getString(R.string.count_pair, index + 1, dueItems.size)
            progress.max = dueItems.size.coerceAtLeast(1)
            progress.progress = index
            courseChip.text = item.courseTitle.ifBlank { "课堂复习" }
            badge.text = badgeText(item)
            cardLabel.text = if (flipped) "答案" else "问题"
            if (flipped) {
                cardLabel.background = markerBackground(if (isBraun) UiStyle.BRAUN_YELLOW else highlighter)
                cardLabel.setTextColor(Color.parseColor("#22201C"))
            } else {
                cardLabel.background = null
                cardLabel.setTextColor(muted)
            }
            cardContent.text = if (flipped) item.card.back else item.card.front
            cardContent.setTextColor(ink)
            showAnswerBtn.visibility = if (flipped) View.GONE else View.VISIBLE
            ratingContainer.visibility = if (flipped) View.VISIBLE else View.GONE
            if (flipped) {
                updateRatingLabels(item.card)
            }
        }

        fun rate(quality: Int) {
            if (index >= dueItems.size) return
            val item = dueItems[index]
            val updated = SpacedRepetitionEngine.applySm2(
                item.card,
                quality,
                todayEpochDay
            )
            onCardRated(item.sessionId, updated)
            reviewed++
            index++
            flipped = false
            cardView.animate().cancel()
            cardView.alpha = 1f
            cardView.scaleX = 1f
            cardView.scaleY = 1f
            if (index >= dueItems.size) {
                showCompletion()
            } else {
                render()
            }
        }

        fun flipCard() {
            if (index >= dueItems.size || cardView.visibility != View.VISIBLE) return
            cardView.animate().cancel()
            cardView.animate()
                .scaleX(0.94f)
                .scaleY(0.94f)
                .alpha(0.35f)
                .setDuration(110)
                .withEndAction {
                    flipped = !flipped
                    render()
                    cardView.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .alpha(1f)
                        .setDuration(150)
                        .start()
                }
                .start()
        }

        cardView.setOnClickListener { flipCard() }
        cardInner.isClickable = true
        cardInner.setOnClickListener { flipCard() }
        showAnswerBtn.setOnClickListener { flipCard() }
        ratingButtons[0].setOnClickListener {
            rate(SpacedRepetitionEngine.QUALITY_AGAIN)
        }
        ratingButtons[1].setOnClickListener {
            rate(SpacedRepetitionEngine.QUALITY_HARD)
        }
        ratingButtons[2].setOnClickListener {
            rate(SpacedRepetitionEngine.QUALITY_GOOD)
        }
        ratingButtons[3].setOnClickListener {
            rate(SpacedRepetitionEngine.QUALITY_EASY)
        }

        val scroll = ScrollView(context).apply {
            isFillViewport = true
            addView(
                root,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }

        dialog.setContentView(scroll)
        dialog.setCanceledOnTouchOutside(false)
        dialog.setOnDismissListener {
            if (!notified) {
                notified = true
                onFinished(reviewed)
            }
        }
        dialog.show()
        dialog.window?.apply {
            val screenWidth = context.resources.displayMetrics.widthPixels
            val width = (screenWidth - dp(28)).coerceAtLeast(dp(280))
            setLayout(width, WindowManager.LayoutParams.WRAP_CONTENT)
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.CENTER)
        }
        render()
    }

    private fun color(context: Context, resId: Int): Int = ContextCompat.getColor(context, resId)

    private fun roundedBox(
        context: Context,
        fill: Int,
        radiusDp: Float,
        stroke: Int?,
        strokeDp: Float
    ): GradientDrawable {
        val density = context.resources.displayMetrics.density
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusDp * density
            setColor(fill)
            if (stroke != null && strokeDp > 0f) {
                setStroke((strokeDp * density).toInt().coerceAtLeast(1), stroke)
            }
        }
    }

    private fun readableOn(background: Int, darkText: Int, lightText: Int): Int {
        val brightness = (
            0.299 * Color.red(background) +
                0.587 * Color.green(background) +
                0.114 * Color.blue(background)
            ) / 255.0
        return if (brightness > 0.5) darkText else lightText
    }
}
