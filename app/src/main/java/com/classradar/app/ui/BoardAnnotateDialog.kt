package com.classradar.app.ui

import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.classradar.app.R
import java.io.File
import java.io.FileOutputStream

/**
 * 全屏沉浸式板书批注画室：加载图片 -> 手写批注 -> JPEG 写回原路径。
 */
object BoardAnnotateDialog {

    fun show(context: Context, imagePath: String, title: String, onSaved: () -> Unit) {
        val source = decodeSampledBitmap(imagePath, 1800)
        if (source == null) {
            Toast.makeText(context, "图片加载失败", Toast.LENGTH_SHORT).show()
            return
        }

        val dialog = Dialog(context, R.style.Theme_ClassRadar)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val density = context.resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density).toInt()

        val chrome = color(context, R.color.home_chrome)
        val card = color(context, R.color.home_card)
        val braun = UiStyle.isBraun(context)
        val primary = if (braun) UiStyle.BRAUN_YELLOW else color(context, R.color.home_primary)
        val ink = color(context, R.color.home_ink)
        val border = color(context, R.color.home_border)
        val onPrimary = if (braun) UiStyle.BRAUN_INK else color(context, R.color.surface)
        val toolRadius = if (braun) 6f else 14f

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(chrome)
        }

        val canvasView = BoardAnnotateCanvasView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        fun pillButton(label: String, bgColor: Int, foreground: Int, onClick: () -> Unit): TextView =
            TextView(context).apply {
                text = label
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                setTextColor(foreground)
                background = roundedBox(
                    context,
                    bgColor,
                    if (braun) 6f else 10f,
                    if (bgColor == primary) null else border,
                    1f
                )
                setPadding(dp(12), dp(7), dp(12), dp(7))
                isClickable = true
                setOnClickListener { onClick() }
            }

        val topBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(8))
        }
        val cancelBtn = pillButton("取消", card, ink) { dialog.dismiss() }
        val titleView = TextView(context).apply {
            text = title.ifBlank { "板书批注" }
            textSize = 15f
            setTextColor(ink)
            setTypeface(null, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            ).apply {
                marginStart = dp(8)
                marginEnd = dp(8)
            }
        }
        val undoBtn = pillButton("撤销", card, ink) { canvasView.undo() }
        val clearBtn = pillButton("清空", card, ink) { canvasView.clearStrokes() }
        val saveBtn = pillButton("保存", primary, onPrimary) {}
        saveBtn.setOnClickListener {
            if (!canvasView.hasChanges()) {
                dialog.dismiss()
                return@setOnClickListener
            }
            val rendered = canvasView.renderAnnotatedBitmap()
            if (rendered == null) {
                Toast.makeText(context, "暂无可保存的批注", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            saveBtn.isEnabled = false
            Thread {
                val ok = try {
                    FileOutputStream(File(imagePath)).use { output ->
                        rendered.compress(Bitmap.CompressFormat.JPEG, 90, output)
                    }
                } catch (_: Throwable) {
                    false
                } finally {
                    if (!rendered.isRecycled) rendered.recycle()
                }
                Handler(Looper.getMainLooper()).post {
                    if (ok) {
                        dialog.dismiss()
                        onSaved()
                    } else {
                        saveBtn.isEnabled = true
                        Toast.makeText(context, "保存失败，请重试", Toast.LENGTH_SHORT).show()
                    }
                }
            }.start()
        }

        fun rowParams(startDp: Int): LinearLayout.LayoutParams =
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(startDp) }

        topBar.addView(cancelBtn)
        topBar.addView(titleView)
        topBar.addView(undoBtn, rowParams(6))
        topBar.addView(clearBtn, rowParams(6))
        topBar.addView(saveBtn, rowParams(6))

        val toolButtons = ArrayList<Pair<BoardAnnotateCanvasView.ToolMode, TextView>>()
        fun toolButton(label: String): TextView = TextView(context).apply {
            text = label
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(ink)
            setPadding(dp(9), dp(8), dp(9), dp(8))
            isClickable = true
        }

        val toolbarWrap = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(8), dp(10), dp(18))
        }
        val toolbar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedBox(context, card, if (braun) 9f else 22f, border, 1f)
            setPadding(dp(6), dp(6), dp(6), dp(6))
        }

        val tools = listOf(
            BoardAnnotateCanvasView.ToolMode.HIGHLIGHT to "🖍 荧光",
            BoardAnnotateCanvasView.ToolMode.RED_PEN to "🔴 红笔",
            BoardAnnotateCanvasView.ToolMode.BLUE_PEN to "🔵 蓝笔",
            BoardAnnotateCanvasView.ToolMode.PAN to "✋ 移动"
        )
        tools.forEachIndexed { index, pair ->
            val button = toolButton(pair.second)
            toolButtons.add(pair.first to button)
            val params = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                if (index > 0) marginStart = dp(4)
            }
            toolbar.addView(button, params)
        }

        fun applyTool(mode: BoardAnnotateCanvasView.ToolMode) {
            canvasView.setToolMode(mode)
            for ((buttonMode, button) in toolButtons) {
                val selected = buttonMode == mode
                button.background = roundedBox(
                    context,
                    if (selected) primary else card,
                    toolRadius,
                    if (selected) primary else border,
                    1f
                )
                button.setTextColor(if (selected) onPrimary else ink)
            }
        }

        for ((mode, button) in toolButtons) {
            button.setOnClickListener { applyTool(mode) }
        }

        val resetBtn = toolButton("1:1").apply {
            setOnClickListener { canvasView.resetZoom() }
            background = roundedBox(context, card, toolRadius, border, 1f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(4) }
        }
        toolbar.addView(resetBtn)

        toolbarWrap.addView(HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(toolbar)
        })

        root.addView(topBar)
        root.addView(canvasView)
        root.addView(toolbarWrap)

        dialog.setContentView(root)
        dialog.setCanceledOnTouchOutside(false)
        dialog.setOnDismissListener {
            canvasView.visibility = View.GONE
            if (!source.isRecycled) source.recycle()
        }
        dialog.show()
        dialog.window?.apply {
            setLayout(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT
            )
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            WindowInsetsControllerCompat(this, decorView).apply {
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsetsCompat.Type.systemBars())
            }
            statusBarColor = chrome
            navigationBarColor = chrome
        }

        canvasView.setBitmap(source)
        applyTool(BoardAnnotateCanvasView.ToolMode.HIGHLIGHT)
    }

    private fun decodeSampledBitmap(path: String, maxSide: Int): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            val longest = maxOf(bounds.outWidth, bounds.outHeight)
            while (longest / sample > maxSide) {
                sample *= 2
            }
            BitmapFactory.decodeFile(
                path,
                BitmapFactory.Options().apply { inSampleSize = sample }
            )
        } catch (_: Throwable) {
            null
        }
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

}
