package com.classradar.app.ui

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.media.ExifInterface
import android.net.Uri
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.appcompat.widget.AppCompatImageView
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

object ConvolutionImages {
    /** Row-major luminance values in the range 0..255. */
    data class GrayImage(val width: Int, val height: Int, val pixels: IntArray)

    fun sample(): GrayImage {
        val width = 96
        val height = 64
        val pixels = IntArray(width * height) { i ->
            val x = i % width
            val y = i / width
            when {
                x in 12..36 && y in 14..49 -> 220
                x >= 48 -> 36 + (x - 48) * 204 / 47
                else -> 36
            }
        }
        return GrayImage(width, height, pixels)
    }

    fun decode(contentResolver: ContentResolver, uri: Uri, maxSide: Int = 480): GrayImage? {
        if (maxSide <= 0) return null
        val limit = maxSide.coerceAtMost(2048)
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val longest = max(bounds.outWidth, bounds.outHeight)
            val options = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inSampleSize = 1
                while (longest.toLong() >= 2L * inSampleSize * limit) inSampleSize *= 2
            }
            val decoded = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
                ?: return null
            try {
                val orientation = try {
                    contentResolver.openInputStream(uri)?.use {
                        ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
                    } ?: ExifInterface.ORIENTATION_NORMAL
                } catch (_: Exception) {
                    ExifInterface.ORIENTATION_NORMAL
                }
                toGray(decoded, limit, orientation)
            } finally {
                decoded.recycle()
            }
        } catch (_: Exception) {
            null
        } catch (_: OutOfMemoryError) {
            null
        }
    }

    private fun toGray(source: Bitmap, limit: Int, orientation: Int): GrayImage {
        val ratio = minOf(1.0, limit.toDouble() / max(source.width, source.height))
        val w = max(1, (source.width * ratio).roundToInt())
        val h = max(1, (source.height * ratio).roundToInt())
        val scaled = Bitmap.createScaledBitmap(source, w, h, true)
        val swapAxes = orientation in ExifInterface.ORIENTATION_TRANSPOSE..ExifInterface.ORIENTATION_ROTATE_270
        val outputWidth = if (swapAxes) h else w
        val outputHeight = if (swapAxes) w else h
        try {
            val pixels = IntArray(w * h)
            val row = IntArray(w)
            for (y in 0 until h) {
                scaled.getPixels(row, 0, w, 0, y, w, 1)
                for (x in 0 until w) {
                    val p = row[x]
                    val luminance = (299 * Color.red(p) + 587 * Color.green(p) + 114 * Color.blue(p) + 500) / 1000
                    val alpha = Color.alpha(p)
                    val i = when (orientation) {
                        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> y * w + w - 1 - x
                        ExifInterface.ORIENTATION_ROTATE_180 -> (h - 1 - y) * w + w - 1 - x
                        ExifInterface.ORIENTATION_FLIP_VERTICAL -> (h - 1 - y) * w + x
                        ExifInterface.ORIENTATION_TRANSPOSE -> x * h + y
                        ExifInterface.ORIENTATION_ROTATE_90 -> x * h + h - 1 - y
                        ExifInterface.ORIENTATION_TRANSVERSE -> (w - 1 - x) * h + h - 1 - y
                        ExifInterface.ORIENTATION_ROTATE_270 -> (w - 1 - x) * h + y
                        else -> y * w + x
                    }
                    pixels[i] = (luminance * alpha + 255 * (255 - alpha) + 127) / 255
                }
            }
            return GrayImage(outputWidth, outputHeight, pixels)
        } finally {
            if (scaled !== source) scaled.recycle()
        }
    }

    /** Converts an upright camera preview. The bitmap remains owned by its caller. */
    fun fromBitmap(bitmap: Bitmap): GrayImage =
        toGray(bitmap, 480, ExifInterface.ORIENTATION_NORMAL)

    fun bitmap(image: GrayImage): Bitmap {
        val colors = IntArray(image.pixels.size) { i ->
            val v = image.pixels[i].coerceIn(0, 255)
            Color.rgb(v, v, v)
        }
        return Bitmap.createBitmap(colors, image.width, image.height, Bitmap.Config.ARGB_8888)
    }
}

class ConvolutionPixelView(context: Context) : AppCompatImageView(context) {
    var onPixelSelected: ((Int, Int) -> Unit)? = null
    private var displayed: Bitmap? = null
    private var column: Int? = null
    private var row: Int? = null
    private val imageRect = RectF()
    private val density = resources.displayMetrics.density
    private val marker = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var tapping = false

    init {
        scaleType = ScaleType.FIT_CENTER
        isFocusable = true
        isClickable = true
        contentDescription = "选择图像中的像素"
    }

    fun show(bitmap: Bitmap?, selectedX: Int? = null, selectedY: Int? = null) {
        if (bitmap !== displayed) setImageBitmap(bitmap)
        displayed = bitmap
        val valid = bitmap != null && selectedX != null && selectedY != null &&
            selectedX in 0 until bitmap.width && selectedY in 0 until bitmap.height
        column = if (valid) selectedX else null
        row = if (valid) selectedY else null
        invalidate()
    }

    private fun updateImageRect(): Boolean {
        val bounds = drawable?.bounds ?: return false
        imageRect.set(bounds)
        imageMatrix.mapRect(imageRect)
        imageRect.offset(paddingLeft.toFloat(), paddingTop.toFloat())
        return !imageRect.isEmpty
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bitmap = displayed ?: return
        val x = column ?: return
        val y = row ?: return
        if (!updateImageRect()) return
        val cx = imageRect.left + (x + 0.5f) * imageRect.width() / bitmap.width
        val cy = imageRect.top + (y + 0.5f) * imageRect.height() / bitmap.height
        val radius = 7f * density
        for (pass in 0..1) {
            marker.color = if (pass == 0) Color.BLACK else Color.WHITE
            marker.strokeWidth = (if (pass == 0) 4f else 2f) * density
            canvas.drawCircle(cx, cy, radius, marker)
            canvas.drawLine(cx - radius / 2, cy, cx + radius / 2, cy, marker)
            canvas.drawLine(cx, cy - radius / 2, cx, cy + radius / 2, marker)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val bitmap = displayed ?: return super.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                tapping = updateImageRect() && imageRect.contains(downX, downY)
                return tapping
            }
            MotionEvent.ACTION_MOVE -> {
                if (abs(event.x - downX) > slop || abs(event.y - downY) > slop) tapping = false
            }
            MotionEvent.ACTION_UP -> {
                if (tapping && updateImageRect() && imageRect.contains(event.x, event.y)) {
                    column = ((event.x - imageRect.left) / imageRect.width() * bitmap.width).toInt().coerceIn(0, bitmap.width - 1)
                    row = ((event.y - imageRect.top) / imageRect.height() * bitmap.height).toInt().coerceIn(0, bitmap.height - 1)
                    performClick()
                }
                tapping = false
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> tapping = false
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        val bitmap = displayed ?: return false
        val x = column ?: (bitmap.width / 2)
        val y = row ?: (bitmap.height / 2)
        column = x
        row = y
        invalidate()
        onPixelSelected?.invoke(x, y)
        return true
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val bitmap = displayed ?: return super.onKeyDown(keyCode, event)
        val x = column ?: (bitmap.width / 2)
        val y = row ?: (bitmap.height / 2)
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> column = (x - 1).coerceAtLeast(0)
            KeyEvent.KEYCODE_DPAD_RIGHT -> column = (x + 1).coerceAtMost(bitmap.width - 1)
            KeyEvent.KEYCODE_DPAD_UP -> row = (y - 1).coerceAtLeast(0)
            KeyEvent.KEYCODE_DPAD_DOWN -> row = (y + 1).coerceAtMost(bitmap.height - 1)
            else -> return super.onKeyDown(keyCode, event)
        }
        return performClick()
    }
}
