package com.classradar.app.ui

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import com.classradar.app.core.CoreLogic.ClassSession
import com.classradar.app.core.HandoutLayoutEngine
import com.classradar.app.core.HandoutLayoutEngine.BlockKind
import com.classradar.app.core.HandoutLayoutEngine.HandoutBlock
import com.classradar.app.core.HandoutLayoutEngine.HandoutPage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.OutputStream

object StudySheetPdfExporter {
    private const val WIDTH = 595
    private const val HEIGHT = 842
    private const val LEFT = 42f
    private const val RIGHT = WIDTH - LEFT
    private const val LINE_HEIGHT = 16f

    suspend fun exportSessionPdf(
        context: Context, session: ClassSession, output: OutputStream,
        extras: HandoutLayoutEngine.Extras = HandoutLayoutEngine.Extras()
    ): Int =
        withContext(Dispatchers.IO) {
            require(HandoutLayoutEngine.hasBody(session, extras))
            val pages = HandoutLayoutEngine.paginate(session, extras = extras)
            val renderer = PageRenderer(UiStyle.isBraun(context), File(context.filesDir, "captures").canonicalFile)
            val pdf = PdfDocument()
            try {
                for (content in pages) {
                    ensureActive()
                    val page = pdf.startPage(PdfDocument.PageInfo.Builder(WIDTH, HEIGHT, content.pageNumber).create())
                    try {
                        renderer.draw(page.canvas, content)
                    } finally {
                        pdf.finishPage(page)
                    }
                }
                ensureActive()
                pdf.writeTo(output)
                pages.size
            } finally {
                pdf.close()
            }
        }

    private class PageRenderer(private val braun: Boolean, private val captures: File) {
        // Print colors deliberately stay light regardless of the device's display mode.
        private val paper = if (braun) 0xFFFAF9F6.toInt() else 0xFFF8F5EB.toInt()
        private val ink = if (braun) UiStyle.BRAUN_INK else 0xFF272B20.toInt()
        private val accent = if (braun) UiStyle.BRAUN_YELLOW else 0xFF526610.toInt()
        private val rule = if (braun) 0xFFAAA8A0.toInt() else 0xFFD4D7BD.toInt()
        private val fill = if (braun) 0xFFEFEDE7.toInt() else 0xFFECEFDC.toInt()
        private val shapes = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val type = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)

        fun draw(canvas: Canvas, page: HandoutPage) {
            canvas.drawColor(paper)
            drawHeader(canvas)
            var y = 100f
            for (block in page.blocks) {
                drawBlock(canvas, block, y)
                y += block.lineCost * LINE_HEIGHT
            }
            bar(canvas, LEFT, 792f, RIGHT, 793f, rule)
            text(canvas, "ClassRadar · 第 ${page.pageNumber} / ${page.totalPages} 页", LEFT, 813f, RIGHT - LEFT, 10f)
        }

        private fun drawHeader(canvas: Canvas) {
            if (braun) {
                bar(canvas, LEFT, 37f, RIGHT, 83f, rule)
                bar(canvas, LEFT + 1f, 38f, RIGHT - 1f, 82f, fill)
                bar(canvas, RIGHT - 105f, 38f, RIGHT - 104f, 82f, rule)
                bar(canvas, LEFT, 37f, LEFT + 6f, 83f, accent)
                text(canvas, "课堂复习讲义", LEFT + 16f, 66f, 320f, 19f, bold = true)
                text(canvas, "CLASSRADAR", RIGHT - 93f, 57f, 80f, 9f, mono = true)
                text(canvas, "A4 / 595×842", RIGHT - 93f, 72f, 80f, 9f, mono = true)
            } else {
                shapes.color = accent
                canvas.drawRoundRect(LEFT, 38f, LEFT + 146f, 78f, 10f, 10f, shapes)
                text(canvas, "课堂复习讲义", LEFT + 14f, 64f, 120f, 19f, Color.WHITE, bold = true)
                text(canvas, "ClassRadar · A4", RIGHT - 100f, 64f, 100f, 10f, accent)
                bar(canvas, LEFT, 86f, RIGHT, 87f, rule)
            }
        }

        private fun drawBlock(canvas: Canvas, block: HandoutBlock, top: Float) {
            var left = LEFT
            var right = RIGHT
            val bottom = top + block.lineCost * LINE_HEIGHT
            when (block.kind) {
                BlockKind.SECTION, BlockKind.CARD -> {
                    bar(canvas, LEFT, top + 1f, RIGHT, bottom - 1f, fill)
                    bar(canvas, LEFT, top + 1f, LEFT + 3f, bottom - 1f, accent)
                    left += 10f
                    right -= 8f
                }
                BlockKind.BULLET -> left += 10f
                BlockKind.ANCHOR -> {
                    bar(canvas, LEFT, top, RIGHT, top + 0.5f, rule)
                    left += 5f
                    if (block.imagePath.isNotBlank() && drawThumbnail(canvas, block.imagePath, top, bottom)) {
                        right -= 136f
                    }
                }
                else -> Unit
            }
            block.lines.forEachIndexed { index, line ->
                val size = when (block.kind) {
                    BlockKind.HEADING -> 14f
                    BlockKind.SECTION -> 12f
                    else -> 11f
                }
                val bold = block.kind == BlockKind.HEADING || block.kind == BlockKind.SECTION ||
                    (index == 0 && block.kind == BlockKind.ANCHOR && line.startsWith("[${block.timeLabel}]"))
                text(canvas, line, left, top + index * LINE_HEIGHT + 12f, right - left, size, bold = bold)
            }
        }

        private fun drawThumbnail(canvas: Canvas, path: String, top: Float, bottom: Float): Boolean {
            val file = try {
                File(path).canonicalFile
            } catch (_: IOException) {
                return false
            }
            if (file.parentFile != captures || !file.isFile || !file.canRead()) return false
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return false
            val maxSide = maxOf(bounds.outWidth, bounds.outHeight)
            var sample = 1
            while (maxSide / sample > 480) sample *= 2
            val bitmap = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
                ?: return false
            try {
                val maxHeight = minOf(88f, bottom - top - 8f)
                val scale = minOf(126f / bitmap.width, maxHeight / bitmap.height)
                val left = RIGHT - 126f + (126f - bitmap.width * scale) / 2f
                val y = top + 4f + (maxHeight - bitmap.height * scale) / 2f
                canvas.drawBitmap(bitmap, null, RectF(left, y, left + bitmap.width * scale, y + bitmap.height * scale), shapes)
            } finally {
                bitmap.recycle()
            }
            return true
        }

        private fun bar(canvas: Canvas, left: Float, top: Float, right: Float, bottom: Float, color: Int) {
            shapes.color = color
            canvas.drawRect(left, top, right, bottom, shapes)
        }

        private fun text(
            canvas: Canvas,
            value: String,
            x: Float,
            baseline: Float,
            width: Float,
            size: Float,
            color: Int = ink,
            bold: Boolean = false,
            mono: Boolean = false
        ) {
            type.color = color
            type.textSize = size
            type.textScaleX = 1f
            type.typeface = when {
                mono -> Typeface.MONOSPACE
                bold -> Typeface.DEFAULT_BOLD
                else -> Typeface.DEFAULT
            }
            val measured = type.measureText(value)
            if (measured > width) type.textScaleX = width / measured
            canvas.drawText(value, x, baseline, type)
        }
    }
}
