package com.classradar.app.ui

import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.pdf.PdfRenderer
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.text.TextUtils
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.widget.AppCompatImageView
import androidx.appcompat.widget.SwitchCompat
import com.classradar.app.R
import com.classradar.app.core.CoreLogic
import com.classradar.app.core.CoreLogic.ClassSession
import com.classradar.app.core.PdfSlideSyncEngine
import com.classradar.app.data.LiveState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

class PdfCoursewareDialog(
    context: Context,
    private val session: ClassSession,
    private val file: File,
    initialPage: Int,
    private var followPlayback: Boolean,
    private val onAnchorPage: suspend (Int, Bitmap, Boolean) -> Unit,
    private val onAnnotatePage: suspend (Int, Bitmap) -> Unit,
    private val onOpenConvolution: suspend (Int, Bitmap) -> Unit,
    private val onSeekToTime: (Int) -> Unit,
    private val onTogglePlayback: () -> Unit,
    private val onClosed: () -> Unit
) : Dialog(context, R.style.Theme_ClassRadar) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val requests = Channel<Int>(Channel.CONFLATED)
    private val pageLock = Mutex()
    private var total = session.pdfPageCount.coerceAtLeast(1)
    private var pageNum = initialPage.coerceIn(1, total)
    private var displayed: Bitmap? = null
    private var exporting: Bitmap? = null
    private var dwell: Job? = null
    private var dragging = false
    private var hasFocus = false
    private var autoMarked = false
    private val braun = UiStyle.isBraun(context)
    private val chrome = context.getColor(R.color.home_chrome)
    private val card = context.getColor(R.color.home_card)
    private val ink = context.getColor(R.color.home_ink)
    private val muted = context.getColor(R.color.home_muted)
    private val border = context.getColor(R.color.home_border)
    private val mint = context.getColor(R.color.home_mint)
    private val primary = if (braun) UiStyle.BRAUN_YELLOW else context.getColor(R.color.home_primary)
    private val onPrimary = if (braun) UiStyle.BRAUN_INK else chrome
    private val canvas = PageCanvas(context)
    private val position = label("", 14f, ink)
    private val coverage = label("", 12f, ink)
    private val status = label("正在加载课件…", 14f, muted)
    private val seek = SeekBar(context)
    private val auto = SwitchCompat(context)
    private val times = row()
    private val timeline = HorizontalScrollView(context)
    private val playback = button("暂停") { onTogglePlayback() }.apply { visibility = View.GONE }
    private val previous = button("上一页") { browse(pageNum - 1) }
    private val next = button("下一页") { browse(pageNum + 1) }
    private val actions = listOf(
        button("📌 锚定本页", true) { export { page, bitmap -> onAnchorPage(page, bitmap, false) } },
        button("✏️ 批注本页") { export(action = onAnnotatePage) },
        button("🔬 卷积实验") { export(marksPage = false, action = onOpenConvolution) }
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        setContentView(buildContent())
        window?.setLayout(MATCH_PARENT, MATCH_PARENT)
        setOnDismissListener {
            dwell?.cancel()
            requests.cancel()
            scope.cancel() // The single IO worker exits both use blocks, even mid-render.
            detachPage()
            onClosed()
        }
        scope.launch {
            LiveState.currentSession.collect { current ->
                if (current.id != session.id || current.pdfPath != session.pdfPath) {
                    dismiss()
                } else {
                    updateTimeline(current)
                }
            }
        }
        scope.launch { LiveState.isListening.collect { armAutoAnchor() } }
        scope.launch(Dispatchers.IO) { renderLoop() }
        selectPage(pageNum)
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        hasFocus = hasWindowFocus
        armAutoAnchor()
    }

    private fun buildContent(): View {
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(chrome)
            setPadding(dp(12), dp(6), dp(12), dp(10))
        }
        val title = label(session.pdfTitle.ifBlank { file.name }, 17f, ink).apply {
            setTypeface(null, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
        }
        root.addView(row().apply {
            addView(title, weight())
            addView(button("关闭") { dismiss() })
        })
        position.setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
        coverage.background = box(mint)
        coverage.setPadding(dp(10), dp(5), dp(10), dp(5))
        root.addView(row().apply {
            setPadding(0, dp(4), 0, dp(8))
            addView(position, weight())
            addView(coverage)
        })
        root.addView(FrameLayout(context).apply {
            background = box(card)
            setPadding(dp(1), dp(1), dp(1), dp(1))
            clipToOutline = true
            addView(canvas, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(status, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
        }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        seek.apply {
            contentDescription = "选择 PDF 页码"
            minimumHeight = dp(42)
            progressTintList = ColorStateList.valueOf(primary)
            thumbTintList = ColorStateList.valueOf(primary)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(bar: SeekBar) {
                    dragging = true
                    followPlayback = false
                    dwell?.cancel()
                    updateActions()
                }

                override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    if (dragging) position.text = context.getString(R.string.pdf_page_position, progress + 1, total)
                    else browse(progress + 1)
                }

                override fun onStopTrackingTouch(bar: SeekBar) {
                    dragging = false
                    selectPage(bar.progress + 1)
                }
            })
        }
        root.addView(row().apply {
            setPadding(0, dp(8), 0, 0)
            addView(previous)
            addView(seek, weight())
            addView(next)
        })
        auto.apply {
            text = "翻页自动锚定"
            textSize = 13f
            setTextColor(ink)
            switchPadding = dp(6)
            val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
            thumbTintList = ColorStateList(states, intArrayOf(primary, muted))
            trackTintList = ColorStateList(states, intArrayOf(mint, border))
            isChecked = true
            setOnCheckedChangeListener { _, _ -> armAutoAnchor() }
        }
        root.addView(row().apply {
            minimumHeight = dp(42)
            addView(label("轻触缩放 · 放大后拖动", 12f, muted), weight())
            addView(auto)
        })
        timeline.isHorizontalScrollBarEnabled = false
        timeline.addView(times)
        root.addView(row().apply {
            minimumHeight = dp(44)
            addView(label("本页录音", 12f, muted))
            addView(timeline, weight(8))
            addView(playback)
        })
        root.addView(row().apply {
            setPadding(0, dp(6), 0, 0)
            actions.forEachIndexed { index, action -> addView(action, weight(if (index == 0) 0 else 6)) }
        })
        return root
    }

    private fun browse(number: Int) {
        followPlayback = false
        selectPage(number)
    }

    fun onPlayback(timeSec: Int, playing: Boolean) {
        playback.visibility = View.VISIBLE
        playback.text = if (playing) "暂停 ${CoreLogic.formatClock(timeSec)}" else "播放"
        if (!playing || !followPlayback || dragging || !hasFocus || exporting != null) return
        val page = PdfSlideSyncEngine.findActivePageForTime(LiveState.currentSession.value.anchors, timeSec)
        if (page != null && page != pageNum) selectPage(page)
    }

    private fun selectPage(number: Int) {
        if (number !in 1..total) return
        dwell?.cancel()
        detachPage()
        pageNum = number
        autoMarked = false
        seek.max = total - 1
        seek.progress = number - 1
        position.text = context.getString(R.string.pdf_page_position, number, total)
        setEnabled(previous, number > 1)
        setEnabled(next, number < total)
        status.text = context.getString(R.string.pdf_page_loading, number)
        status.visibility = View.VISIBLE
        updateActions()
        updateTimeline(LiveState.currentSession.value)
        timeline.scrollTo(0, 0)
        requests.trySend(number)
    }

    private fun updateTimeline(current: ClassSession) {
        val summary = PdfSlideSyncEngine.summarizeCoverage(total, current.anchors)
        coverage.text = context.getString(R.string.pdf_page_coverage, summary.anchoredPages, total, summary.coveragePercent)
        val marks = PdfSlideSyncEngine.buildPageTimelineIndex(current.anchors)[pageNum].orEmpty()
        times.removeAllViews()
        if (marks.isEmpty()) times.addView(label("暂无锚点", 12f, muted))
        for (mark in marks) {
            times.addView(button("[${CoreLogic.formatClock(mark.timeSec)}]") {
                followPlayback = true
                onSeekToTime(mark.timeSec)
            }.apply {
                background = box(mint, 20)
                setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(6) })
        }
    }

    private fun armAutoAnchor() {
        dwell?.cancel()
        val bitmap = displayed ?: return
        if (!hasFocus || dragging || !auto.isChecked || !LiveState.isListening.value || autoMarked) return
        val page = pageNum
        dwell = scope.launch {
            delay(2500L)
            val current = LiveState.currentSession.value
            if (!isShowing || !hasFocus || !auto.isChecked || !LiveState.isListening.value ||
                current.id != session.id || current.pdfPath != session.pdfPath || bitmap !== displayed ||
                !PdfSlideSyncEngine.shouldAutoAnchor(page, total, LiveState.elapsedSec.value, current.anchors)
            ) return@launch
            export { number, image -> onAnchorPage(number, image, true) }
        }
    }

    // Callbacks borrow the bitmap until their IO work returns. Navigation may detach it meanwhile.
    private fun export(marksPage: Boolean = true, action: suspend (Int, Bitmap) -> Unit) {
        val bitmap = displayed ?: return
        if (exporting != null || dragging) return
        val page = pageNum
        exporting = bitmap
        updateActions()
        scope.launch {
            try {
                action(page, bitmap)
                if (marksPage && bitmap === displayed) {
                    autoMarked = true
                    dwell?.cancel()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Toast.makeText(context, "保存课件快照失败，请检查可用空间", Toast.LENGTH_SHORT).show()
            } finally {
                exporting = null
                if (bitmap !== displayed) {
                    bitmap.recycle()
                    if (dwell?.isActive != true) armAutoAnchor()
                }
                updateActions()
            }
        }
    }

    private fun detachPage() {
        val old = displayed
        canvas.setImageDrawable(null)
        displayed = null
        if (old != null && old !== exporting) old.recycle()
    }

    private fun updateActions() {
        actions.forEach { setEnabled(it, displayed != null && exporting == null && !dragging) }
    }

    // Only this IO worker owns the descriptor and renderer. Cancellation cannot close an open page.
    private suspend fun renderLoop() {
        try {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                PdfRenderer(fd).use { renderer ->
                    val count = renderer.pageCount
                    require(count > 0)
                    withContext(Dispatchers.Main.immediate) {
                        if (count != total) {
                            total = count
                            selectPage(pageNum.coerceAtMost(count))
                        }
                    }
                    for (number in requests) renderPage(renderer, number)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            withContext(Dispatchers.Main.immediate) {
                Toast.makeText(context, "课件无法读取，请重新导入可用的 PDF", Toast.LENGTH_LONG).show()
                dismiss()
            }
        }
    }

    private suspend fun renderPage(renderer: PdfRenderer, number: Int) {
        var pending: Bitmap? = null
        try {
            pageLock.withLock {
                renderer.openPage(number - 1).use { page ->
                    val scale = 2048f / maxOf(page.width, page.height).coerceAtLeast(1)
                    val bitmap = Bitmap.createBitmap(
                        (page.width * scale).roundToInt().coerceAtLeast(1),
                        (page.height * scale).roundToInt().coerceAtLeast(1),
                        Bitmap.Config.ARGB_8888
                    )
                    pending = bitmap
                    bitmap.eraseColor(Color.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                }
            }
            withContext(Dispatchers.Main.immediate) {
                if (pageNum != number || dragging || !isShowing) return@withContext
                detachPage()
                displayed = pending
                pending = null
                canvas.showPage(displayed!!, number)
                status.visibility = View.GONE
                updateActions()
                armAutoAnchor()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            withContext(Dispatchers.Main.immediate) {
                if (pageNum == number) status.text = "此页无法显示，请尝试其他页"
            }
        } finally {
            pending?.recycle()
        }
    }

    private fun row() = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun weight(start: Int = 0) =
        LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(start) }

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).roundToInt()

    private fun box(fill: Int, radius: Int = if (braun) 6 else 14) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radius).toFloat()
        if (fill == card) setStroke(dp(1), border)
    }

    private fun label(value: String, size: Float, color: Int) = TextView(context).apply {
        text = value
        textSize = size
        setTextColor(color)
    }

    private fun button(value: String, main: Boolean = false, click: () -> Unit) =
        label(value, 13f, if (main) onPrimary else ink).apply {
            background = box(if (main) primary else card)
            gravity = Gravity.CENTER
            setTypeface(null, Typeface.BOLD)
            minimumHeight = dp(42)
            minimumWidth = dp(52)
            setPadding(dp(6), dp(6), dp(6), dp(6))
            isFocusable = true
            setOnClickListener { click() }
        }

    private fun setEnabled(view: View, enabled: Boolean) {
        view.isEnabled = enabled
        view.alpha = if (enabled) 1f else 0.45f
    }

    private class PageCanvas(context: Context) : AppCompatImageView(context) {
        private var zoom = 1f
        private var offsetX = 0f
        private var offsetY = 0f
        private var singleTap = false
        private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapUp(e: MotionEvent): Boolean {
                singleTap = true
                return true
            }
            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
                offsetX -= dx
                offsetY -= dy
                fit()
                return true
            }
        })

        init {
            scaleType = ScaleType.MATRIX
            isFocusable = true
            setOnClickListener {
                zoom = if (zoom == 1f) 1.8f else 1f
                fit()
            }
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            singleTap = false
            val handled = gestures.onTouchEvent(event)
            if (singleTap) performClick()
            return handled
        }

        override fun performClick(): Boolean = super.performClick()

        fun showPage(bitmap: Bitmap, page: Int) {
            contentDescription = "课件第 $page 页，轻触切换缩放"
            zoom = 1f
            setImageBitmap(bitmap)
            fit()
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            fit()
        }

        private fun fit() {
            val image = drawable ?: return
            val w = image.intrinsicWidth.toFloat()
            val h = image.intrinsicHeight.toFloat()
            val scale = minOf(width / w, height / h) * zoom
            val left = (width - w * scale) / 2f
            val top = (height - h * scale) / 2f
            val limitX = (-left).coerceAtLeast(0f)
            val limitY = (-top).coerceAtLeast(0f)
            offsetX = offsetX.coerceIn(-limitX, limitX)
            offsetY = offsetY.coerceIn(-limitY, limitY)
            imageMatrix = Matrix().apply {
                setScale(scale, scale)
                postTranslate(left + offsetX, top + offsetY)
            }
        }
    }
}
