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
import com.classradar.app.core.BoardOcclusionEngine
import com.classradar.app.core.BoardOcclusionEngine.OcclusionBox
import com.classradar.app.ui.BoardAnnotateCanvasView.ToolMode
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

object BoardAnnotateDialog {
    private const val MAX_SIDECAR_BYTES = 1_048_576L

    fun show(context: Context, imagePath: String, title: String, onSaved: () -> Unit) {
        val dialog = Dialog(context, R.style.Theme_ClassRadar)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val main = Handler(Looper.getMainLooper())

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
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        }

        fun pillButton(label: String, bgColor: Int, foreground: Int, onClick: () -> Unit): TextView =
            TextView(context).apply {
                text = label
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                setTextColor(foreground)
                background = roundedBox(context, bgColor, if (braun) 6f else 10f, if (bgColor == primary) null else border)
                setPadding(dp(12), dp(7), dp(12), dp(7))
                setOnClickListener { onClick() }
            }

        fun rowParams(startDp: Int = 0): LinearLayout.LayoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(startDp) }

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
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(8)
                marginEnd = dp(8)
            }
        }
        val undoBtn = pillButton("撤销", card, ink) { canvasView.undo() }
        val clearBtn = pillButton("清空", card, ink) { canvasView.clearStrokes() }
        val saveBtn = pillButton("保存", primary, onPrimary) {}
        topBar.addView(cancelBtn)
        topBar.addView(titleView)
        topBar.addView(undoBtn, rowParams(6))
        topBar.addView(clearBtn, rowParams(6))
        topBar.addView(saveBtn, rowParams(6))

        val toolbarWrap = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(8), dp(10), dp(18))
        }
        val toolbar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedBox(context, card, if (braun) 9f else 22f, border)
            setPadding(dp(6), dp(6), dp(6), dp(6))
        }
        fun toolButton(label: String): TextView = TextView(context).apply {
            text = label
            textSize = 11.5f
            maxLines = 1
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(ink)
            setPadding(dp(9), dp(8), dp(9), dp(8))
            background = roundedBox(context, card, toolRadius, border)
        }

        val tools = listOf(
            ToolMode.HIGHLIGHT to "🖍 荧光",
            ToolMode.RED_PEN to "🔴 红笔",
            ToolMode.BLUE_PEN to "🔵 蓝笔",
            ToolMode.RECT to "▭ 方框",
            ToolMode.ARROW to "↗ 箭头",
            ToolMode.OCCLUDE to "🙈 遮挡",
            ToolMode.QUIZ to "👁 背诵自测",
            ToolMode.PAN to "✋ 移动"
        )
        val toolButtons = tools.mapIndexed { index, (mode, label) ->
            val button = toolButton(label)
            if (mode == ToolMode.OCCLUDE) button.tooltipText = "拖动创建遮挡；按住再拖动可平移"
            toolbar.addView(button, rowParams(if (index == 0) 0 else 4))
            mode to button
        }
        val undoOcclusionBtn = toolButton("撤销遮挡").apply {
            setOnClickListener { canvasView.undoOcclusion() }
        }
        val resetBtn = toolButton("1:1").apply {
            setOnClickListener { canvasView.resetZoom() }
        }
        toolbar.addView(undoOcclusionBtn, rowParams(4))
        toolbar.addView(resetBtn, rowParams(4))
        toolbarWrap.addView(HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(toolbar)
        })

        val reviewRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(4), dp(12), 0)
        }
        val reviewStatus = TextView(context).apply {
            textSize = 12f
            setTextColor(ink)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val hideAllBtn = pillButton("全部盖住", card, ink) { canvasView.setAllOcclusionsRevealed(false) }
        val revealAllBtn = pillButton("全部掀开", card, ink) { canvasView.setAllOcclusionsRevealed(true) }
        reviewRow.addView(reviewStatus, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        reviewRow.addView(hideAllBtn, rowParams(6))
        reviewRow.addView(revealAllBtn, rowParams(6))

        var selectedMode = ToolMode.HIGHLIGHT
        var busy = true
        fun updateReview(boxes: List<OcclusionBox>) {
            val hidden = BoardOcclusionEngine.countHidden(boxes)
            reviewRow.visibility = if (boxes.isNotEmpty() || selectedMode == ToolMode.QUIZ) View.VISIBLE else View.GONE
            reviewStatus.text = context.getString(R.string.board_revealed_count, boxes.size - hidden, boxes.size)
            hideAllBtn.isEnabled = !busy && hidden < boxes.size
            revealAllBtn.isEnabled = !busy && hidden > 0
            undoOcclusionBtn.isEnabled = !busy && boxes.isNotEmpty()
            for (button in listOf(hideAllBtn, revealAllBtn, undoOcclusionBtn)) {
                button.alpha = if (button.isEnabled) 1f else 0.55f
            }
        }
        canvasView.onOcclusionChanged = ::updateReview

        fun applyTool(mode: ToolMode) {
            selectedMode = mode
            canvasView.setToolMode(mode)
            for ((buttonMode, button) in toolButtons) {
                val selected = buttonMode == mode
                button.isSelected = selected
                button.background = roundedBox(context, if (selected) primary else card, toolRadius, if (selected) primary else border)
                button.setTextColor(if (selected) onPrimary else ink)
            }
            updateReview(canvasView.getOcclusionBoxes())
        }
        for ((mode, button) in toolButtons) button.setOnClickListener { applyTool(mode) }

        fun setBusy(value: Boolean) {
            busy = value
            for (view in listOf(canvasView, undoBtn, clearBtn, saveBtn, resetBtn) + toolButtons.map { it.second }) {
                view.isEnabled = !value
            }
            updateReview(canvasView.getOcclusionBoxes())
        }

        root.addView(topBar)
        root.addView(canvasView)
        root.addView(reviewRow)
        root.addView(toolbarWrap)
        dialog.setContentView(root)
        dialog.setCanceledOnTouchOutside(false)
        var source: Bitmap? = null
        dialog.setOnDismissListener {
            canvasView.visibility = View.GONE
            source?.recycle()
            source = null
        }
        applyTool(ToolMode.HIGHLIGHT)
        setBusy(true)
        dialog.show()
        dialog.window?.apply {
            setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            WindowInsetsControllerCompat(this, decorView).apply {
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsetsCompat.Type.systemBars())
            }
        }

        Thread {
            val image = runCatching {
                val rootDir = File(context.filesDir, "captures").canonicalFile
                val file = File(imagePath).canonicalFile
                check(file.path.startsWith(rootDir.path + File.separator) && file.isFile)
                file
            }.getOrNull()
            val decoded = image?.let { decodeSampledBitmap(it.path, 1800) }
            val boxes = if (image != null && decoded != null) loadOcclusions(image) else emptyList()
            main.post {
                if (!dialog.isShowing) {
                    decoded?.recycle()
                    return@post
                }
                if (image == null || decoded == null) {
                    dialog.dismiss()
                    Toast.makeText(context, "图片加载失败", Toast.LENGTH_SHORT).show()
                    return@post
                }
                source = decoded
                canvasView.setBitmap(decoded)
                canvasView.setOcclusionBoxes(boxes)
                setBusy(false)

                saveBtn.setOnClickListener {
                    if (!canvasView.hasChanges()) {
                        dialog.dismiss()
                        return@setOnClickListener
                    }
                    val bitmapChanged = canvasView.hasBitmapChanges()
                    val rendered = if (bitmapChanged) canvasView.renderAnnotatedBitmap() else null
                    if (bitmapChanged && rendered == null) {
                        Toast.makeText(context, "暂无可保存的批注", Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    val latest = canvasView.getOcclusionBoxes()
                    setBusy(true)
                    cancelBtn.isEnabled = false
                    dialog.setCancelable(false)
                    Thread {
                        val ok = try {
                            saveChanges(image, rendered, latest)
                            true
                        } catch (_: Exception) {
                            false
                        } finally {
                            rendered?.recycle()
                        }
                        main.post saveResult@{
                            if (!dialog.isShowing) return@saveResult
                            if (ok) {
                                dialog.dismiss()
                                onSaved()
                            } else {
                                setBusy(false)
                                cancelBtn.isEnabled = true
                                dialog.setCancelable(true)
                                Toast.makeText(context, "保存失败，请重试", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }.start()
                }
            }
        }.start()
    }

    private fun sidecarFile(image: File): File = File("${image.path}.occ.json").also { sidecar ->
        check(!Files.isSymbolicLink(sidecar.toPath()) && sidecar.canonicalFile == sidecar)
    }

    private fun loadOcclusions(image: File): List<OcclusionBox> = runCatching {
        val file = sidecarFile(image)
        if (file.isFile && file.length() <= MAX_SIDECAR_BYTES) {
            BoardOcclusionEngine.fromJson(file.readText())
        } else {
            emptyList()
        }
    }.getOrDefault(emptyList())

    private fun saveChanges(image: File, rendered: Bitmap?, boxes: List<OcclusionBox>) {
        check(image.isFile && image.canonicalFile == image)
        val sidecar = sidecarFile(image)
        val imageTemp = rendered?.let { File.createTempFile("board-", ".jpg", image.parentFile) }
        try {
            if (rendered != null && imageTemp != null) {
                FileOutputStream(imageTemp).use {
                    check(rendered.compress(Bitmap.CompressFormat.JPEG, 90, it))
                    it.fd.sync()
                }
            }
            if (boxes.isEmpty()) {
                check(!sidecar.exists() || sidecar.isFile)
                Files.deleteIfExists(sidecar.toPath())
            } else {
                val bytes = BoardOcclusionEngine.toJson(boxes).toByteArray(Charsets.UTF_8)
                check(bytes.size <= MAX_SIDECAR_BYTES)
                val temp = File.createTempFile("board-", ".json", image.parentFile)
                try {
                    FileOutputStream(temp).use {
                        it.write(bytes)
                        it.fd.sync()
                    }
                    Files.move(temp.toPath(), sidecar.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
                } finally {
                    temp.delete()
                }
            }
            if (imageTemp != null) Files.move(imageTemp.toPath(), image.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            imageTemp?.delete()
        }
    }

    private fun decodeSampledBitmap(path: String, maxSide: Int): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            val longest = maxOf(bounds.outWidth, bounds.outHeight)
            while (longest / sample > maxSide) sample *= 2
            BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
        } catch (_: Exception) {
            null
        } catch (_: OutOfMemoryError) {
            null
        }
    }

    private fun color(context: Context, resId: Int): Int = ContextCompat.getColor(context, resId)

    private fun roundedBox(context: Context, fill: Int, radiusDp: Float, stroke: Int?): GradientDrawable {
        val density = context.resources.displayMetrics.density
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusDp * density
            setColor(fill)
            stroke?.let { setStroke(density.toInt().coerceAtLeast(1), it) }
        }
    }
}
