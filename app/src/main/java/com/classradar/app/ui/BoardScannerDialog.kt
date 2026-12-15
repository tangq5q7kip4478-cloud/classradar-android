package com.classradar.app.ui

import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.classradar.app.R
import com.classradar.app.core.BoardPerspectiveEngine
import com.classradar.app.core.BoardPerspectiveEngine.EnhanceMode
import com.classradar.app.core.BoardPerspectiveEngine.Point2D
import com.classradar.app.core.BoardPerspectiveEngine.Quad
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.hypot
import kotlin.math.roundToInt

class BoardScannerDialog(
    context: Context,
    private val original: Bitmap,
    private val onSave: suspend (Bitmap) -> Unit
) : Dialog(context, R.style.Theme_ClassRadar) {
    private val scope = MainScope()
    private var worker: Job? = null
    private val braun = UiStyle.isBraun(context)
    private val accent = if (braun) UiStyle.BRAUN_YELLOW else context.getColor(R.color.home_primary)
    private val onAccent = if (braun) UiStyle.BRAUN_INK else context.getColor(R.color.surface)
    private val ink = context.getColor(R.color.home_ink)
    private val board = BoardPerspectiveView(context)
    private var source = original
    private var initial = BoardPerspectiveEngine.defaultQuad()
    private var mode = EnhanceMode.ORIGINAL
    private var preview: Bitmap? = null
    private val controls = mutableListOf<TextView>()
    private val filters = linkedMapOf<EnhanceMode, TextView>()
    private val status = TextView(context)
    private val toggle = button("预览拉直") {
        if (preview == null) preview(mode) else edit(board.quad)
    }
    private val skip = button("跳过原图") { save(skipEdits = true) }
    private val close = button("取消") { dismiss() }

    init {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        setCanceledOnTouchOutside(false)
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(context.getColor(R.color.home_chrome))
            setPadding(dp(10), dp(6), dp(10), dp(12))
        }
        val header = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        status.apply {
            setTextColor(ink)
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(6), 0, 0, 0)
        }
        header.addView(status, LinearLayout.LayoutParams(0, dp(42), 1f))
        header.addView(close, dp(64), dp(38))
        root.addView(header)
        root.addView(board, LinearLayout.LayoutParams(-1, 0, 1f))
        fun row(vararg buttons: TextView) {
            val line = LinearLayout(context)
            for (button in buttons) {
                line.addView(button, LinearLayout.LayoutParams(0, dp(42), 1f).apply {
                    setMargins(dp(3), dp(6), dp(3), 0)
                })
            }
            root.addView(line)
        }
        for ((filter, label) in listOf(
            EnhanceMode.ORIGINAL to "原图", EnhanceMode.WHITEBOARD to "增白扫描",
            EnhanceMode.CHALKBOARD to "黑板清晰"
        )) {
            filters[filter] = button(label) { preview(filter) }
        }
        row(*filters.values.toTypedArray())
        row(toggle, button("旋转 90°") { rotate() }, button("重置") {
            source = original
            mode = EnhanceMode.ORIGINAL
            edit(initial)
        })
        row(skip, button("确认保存") { save(skipEdits = false) }.also { style(it, true) })
        setContentView(root)
        edit(initial)
    }

    override fun onStart() {
        super.onStart()
        window?.apply {
            setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
            WindowInsetsControllerCompat(this, decorView).apply {
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsetsCompat.Type.systemBars())
            }
        }
        process("正在定位板书…") {
            initial = withContext(Dispatchers.Default) {
                val scale = minOf(1f, 320f / maxOf(original.width, original.height))
                val w = (original.width * scale).roundToInt().coerceAtLeast(1)
                val h = (original.height * scale).roundToInt().coerceAtLeast(1)
                val small = Bitmap.createScaledBitmap(original, w, h, true)
                val luma = IntArray(w * h)
                small.getPixels(luma, 0, w, 0, 0, w, h)
                for (i in luma.indices) luma[i] = BoardPerspectiveEngine.luminance(luma[i])
                BoardPerspectiveEngine.detectInitialQuad(luma, w, h)
            }
            edit(initial)
        }
    }

    override fun onStop() {
        scope.cancel()
        super.onStop()
    }

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).roundToInt()

    private fun button(label: String, click: () -> Unit) = TextView(context).apply {
        text = label
        textSize = 13f
        gravity = Gravity.CENTER
        setTypeface(null, Typeface.BOLD)
        isFocusable = true
        style(this, false)
        setOnClickListener { click() }
        controls.add(this)
    }

    private fun style(button: TextView, active: Boolean) {
        button.isSelected = active
        button.setTextColor(if (active) onAccent else ink)
        button.background = GradientDrawable().apply {
            cornerRadius = dp(if (braun) 6 else 22).toFloat()
            setColor(if (active) accent else context.getColor(R.color.home_card))
            if (!active) setStroke(dp(1), context.getColor(R.color.home_border))
        }
    }

    private fun updateControls() {
        for ((filter, button) in filters) style(button, mode == filter)
        toggle.text = if (preview == null) "预览拉直" else "调四角"
        status.text = if (preview == null) "拖动四角，对齐板书边缘" else "拉直预览"
    }

    private fun edit(quad: Quad) {
        preview = null
        board.show(source, quad, editable = true)
        updateControls()
    }

    private fun process(message: String, saving: Boolean = false, block: suspend () -> Unit) {
        worker?.cancel()
        worker = scope.launch {
            status.text = message
            board.isEnabled = false
            for (button in controls) {
                button.isEnabled = !saving && (button === close || button === skip)
                button.alpha = if (button.isEnabled) 1f else 0.55f
            }
            setCancelable(!saving)
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                Toast.makeText(context, "处理失败，请重试", Toast.LENGTH_SHORT).show()
            } finally {
                if (isShowing && currentCoroutineContext()[Job]?.isActive == true) {
                    setCancelable(true)
                    board.isEnabled = true
                    for (button in controls) {
                        button.isEnabled = true
                        button.alpha = 1f
                    }
                    updateControls()
                }
            }
        }
    }

    private fun rotate() = process("正在旋转…") {
        val input = source
        source = withContext(Dispatchers.Default) {
            Bitmap.createBitmap(input, 0, 0, input.width, input.height, Matrix().apply { setRotate(90f) }, true)
        }
        edit(BoardPerspectiveEngine.rotateQuadCw90(board.quad))
    }

    private fun preview(filter: EnhanceMode) = process("正在拉直…") {
        val output = render(source, board.quad, filter)
        mode = filter
        preview = output
        board.show(output, board.quad, editable = false)
    }

    private fun save(skipEdits: Boolean) = process("正在保存…", saving = true) {
        val output = if (skipEdits) original else preview ?: render(source, board.quad, mode)
        currentCoroutineContext().ensureActive()
        onSave(output)
        dismiss()
    }

    // The view, preview and exporter may share a bitmap. Let Android release it after all owners finish.
    private suspend fun render(input: Bitmap, quad: Quad, filter: EnhanceMode): Bitmap =
        withContext(Dispatchers.Default) {
            val (w, h) = BoardPerspectiveEngine.computeOutputSize(input.width, input.height, quad)
            val src = FloatArray(8)
            quad.corners().forEachIndexed { i, p ->
                src[2 * i] = p.x * input.width
                src[2 * i + 1] = p.y * input.height
            }
            val dst = floatArrayOf(0f, 0f, w.toFloat(), 0f, w.toFloat(), h.toFloat(), 0f, h.toFloat())
            val matrix = Matrix()
            check(matrix.setPolyToPoly(src, 0, dst, 0, 4))
            val output = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            Canvas(output).drawBitmap(input, matrix, Paint(Paint.FILTER_BITMAP_FLAG))
            ensureActive()
            if (filter != EnhanceMode.ORIGINAL) {
                val pixels = IntArray(w * h)
                output.getPixels(pixels, 0, w, 0, 0, w, h)
                val enhanced = BoardPerspectiveEngine.enhancePixels(pixels, w, h, filter)
                ensureActive()
                output.setPixels(enhanced, 0, w, 0, 0, w, h)
            }
            output
        }
}

private class BoardPerspectiveView(context: Context) : View(context) {
    private val accent = if (UiStyle.isBraun(context)) UiStyle.BRAUN_YELLOW else context.getColor(R.color.home_primary)
    private val onAccent = if (UiStyle.isBraun(context)) UiStyle.BRAUN_INK else context.getColor(R.color.surface)
    private val density = resources.displayMetrics.density
    private val frame = RectF()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val path = Path()
    private var bitmap: Bitmap? = null
    private var editable = true
    private var active = -1
    private var selectedCorner = 0
    private var adjusting = false
    private var tappedCorner: Int? = null
    private var movedCorner = false
    private val touchSlop = android.view.ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var offsetX = 0f
    private var offsetY = 0f
    var quad = BoardPerspectiveEngine.defaultQuad()
        private set

    init {
        isFocusable = true
        isClickable = true
        updateCornerDescription()
    }

    private fun updateCornerDescription() {
        contentDescription = if (editable) {
            context.getString(if (adjusting) R.string.board_corner_adjust else R.string.board_corner_control, selectedCorner + 1)
        } else {
            context.getString(R.string.board_corner_preview)
        }
    }

    fun show(image: Bitmap, selection: Quad, editable: Boolean) {
        bitmap = image
        quad = selection
        this.editable = editable
        adjusting = false
        isClickable = editable
        active = -1
        updateCornerDescription()
        invalidate()
    }

    private fun x(p: Point2D) = frame.left + p.x * frame.width()
    private fun y(p: Point2D) = frame.top + p.y * frame.height()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val image = bitmap ?: return
        val pad = if (editable) 17f * density else 0f
        val scale = minOf((width - 2 * pad) / image.width, (height - 2 * pad) / image.height)
        if (scale <= 0f) return
        val left = (width - image.width * scale) / 2f
        val top = (height - image.height * scale) / 2f
        frame.set(left, top, width - left, height - top)
        canvas.drawBitmap(image, null, frame, bitmapPaint)
        if (!editable) return
        val points = quad.corners()
        path.reset()
        path.fillType = Path.FillType.EVEN_ODD
        path.moveTo(x(quad.tl), y(quad.tl))
        for (i in 1..3) path.lineTo(x(points[i]), y(points[i]))
        path.close()
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 4f * density
        paint.color = onAccent
        canvas.drawPath(path, paint)
        paint.strokeWidth = 2f * density
        paint.color = accent
        canvas.drawPath(path, paint)
        path.addRect(frame, Path.Direction.CW)
        paint.style = Paint.Style.FILL
        paint.color = 0x88000000.toInt()
        canvas.drawPath(path, paint)
        points.forEachIndexed { i, p ->
            val radius = (if (i == active || (isFocused && i == selectedCorner)) 13f else 10f) * density
            paint.color = onAccent
            canvas.drawCircle(x(p), y(p), radius + 2f * density, paint)
            paint.color = accent
            canvas.drawCircle(x(p), y(p), radius, paint)
            paint.color = onAccent
            canvas.drawCircle(x(p), y(p), 3f * density, paint)
        }
        if (active >= 0) drawLoupe(canvas, image, points[active])
        else if (adjusting) drawLoupe(canvas, image, points[selectedCorner])
    }

    private fun drawLoupe(canvas: Canvas, image: Bitmap, p: Point2D) {
        val r = minOf(57f * density, width / 5f, height / 4f)
        val cy = r + 8f * density
        val cx = if (x(p) < width / 2f) width - cy else cy
        path.reset()
        path.addCircle(cx, cy, r, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(path)
        canvas.drawColor(Color.BLACK)
        canvas.translate(cx, cy)
        canvas.scale(2.2f, 2.2f)
        canvas.translate(-x(p), -y(p))
        canvas.drawBitmap(image, null, frame, bitmapPaint)
        canvas.restore()
        paint.style = Paint.Style.STROKE
        for (color in intArrayOf(onAccent, accent)) {
            paint.color = color
            paint.strokeWidth = (if (color == accent) 1.5f else 4f) * density
            canvas.drawCircle(cx, cy, r, paint)
            canvas.drawLine(cx - r / 4, cy, cx + r / 4, cy, paint)
            canvas.drawLine(cx, cy - r / 4, cx, cy + r / 4, paint)
        }
    }

    override fun performClick(): Boolean {
        if (!isEnabled || !editable) return super.performClick()
        super.performClick()
        if (tappedCorner != null) {
            adjusting = false
        } else {
            if (adjusting) selectedCorner = (selectedCorner + 1) % 4
            adjusting = !adjusting
        }
        updateCornerDescription()
        invalidate()
        return true
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        if (!gainFocus && adjusting) {
            adjusting = false
            updateCornerDescription()
        }
        invalidate()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (!isEnabled || !editable || !adjusting) return super.onKeyDown(keyCode, event)
        val p = quad.corners()[selectedCorner]
        val step = 0.015f
        val target = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> p.copy(x = p.x - step)
            KeyEvent.KEYCODE_DPAD_RIGHT -> p.copy(x = p.x + step)
            KeyEvent.KEYCODE_DPAD_UP -> p.copy(y = p.y - step)
            KeyEvent.KEYCODE_DPAD_DOWN -> p.copy(y = p.y + step)
            else -> return super.onKeyDown(keyCode, event)
        }
        quad = BoardPerspectiveEngine.clampMoveCorner(quad, selectedCorner, target)
        invalidate()
        return true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled || !editable || frame.isEmpty) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val points = quad.corners()
                fun distance(p: Point2D) = hypot(event.x - x(p), event.y - y(p))
                val index = points.indices.minBy { distance(points[it]) }
                if (distance(points[index]) > 44f * density) return false
                adjusting = false
                active = index
                selectedCorner = index
                movedCorner = false
                downX = event.x
                downY = event.y
                offsetX = x(points[index]) - event.x
                offsetY = y(points[index]) - event.y
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                if (active < 0) return false
                movedCorner = movedCorner || hypot(event.x - downX, event.y - downY) > touchSlop
                if (movedCorner) {
                    val target = Point2D(
                        (event.x + offsetX - frame.left) / frame.width(),
                        (event.y + offsetY - frame.top) / frame.height()
                    )
                    quad = BoardPerspectiveEngine.clampMoveCorner(quad, active, target)
                }
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    if (movedCorner) {
                        updateCornerDescription()
                    } else {
                        tappedCorner = active
                        performClick()
                        tappedCorner = null
                    }
                    active = -1
                }
            }
            MotionEvent.ACTION_CANCEL -> active = -1
        }
        if (active < 0) parent?.requestDisallowInterceptTouchEvent(false)
        invalidate()
        return true
    }
}
