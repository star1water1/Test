package com.novelcharacter.app.ui.character

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import com.novelcharacter.app.util.ExifOrientation
import com.novelcharacter.app.util.ImageOrientationIo
import com.novelcharacter.app.util.ImagePathMatch
import com.novelcharacter.app.util.color.ColorSpace
import java.io.File
import kotlin.math.roundToInt

internal class ColorImageSampler(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val destination = RectF()
    private var sample: Pair<Int, Int>? = null
    var bitmap: Bitmap? = null
        set(value) { field = value; sample = null; invalidate() }
    var onPick: (Float, Float) -> Unit = { _, _ -> }

    override fun onDraw(canvas: Canvas) {
        val image = bitmap ?: return
        val fit = minOf(width.toFloat() / image.width, height.toFloat() / image.height)
        val w = image.width * fit
        val h = image.height * fit
        destination.set((width - w) / 2, (height - h) / 2, (width + w) / 2, (height + h) / 2)
        canvas.drawBitmap(image, null, destination, paint)
        val (x, y) = sample ?: return
        val diameter = 76 * resources.displayMetrics.density
        val targetX = destination.left + (x + 0.5f) * fit
        val targetY = destination.top + (y + 0.5f) * fit
        val margin = diameter / 2 + 4
        val cx = targetX.coerceIn(margin, (width - margin).coerceAtLeast(margin))
        val cy = (targetY - diameter).coerceIn(margin, (height - margin).coerceAtLeast(margin))
        val lens = RectF(cx - diameter / 2, cy - diameter / 2, cx + diameter / 2, cy + diameter / 2)
        val source = Rect(maxOf(0, x - 7), maxOf(0, y - 7), minOf(image.width, x + 8), minOf(image.height, y + 8))
        val clip = android.graphics.Path().apply { addOval(lens, android.graphics.Path.Direction.CW) }
        canvas.save()
        canvas.clipPath(clip)
        paint.isFilterBitmap = false
        canvas.drawBitmap(image, source, lens, paint)
        paint.isFilterBitmap = true
        canvas.restore()
        paint.color = Color.WHITE
        paint.strokeWidth = 3f
        paint.style = Paint.Style.STROKE
        canvas.drawOval(lens, paint)
        canvas.drawCircle(cx, cy, diameter / 6, paint)
        paint.style = Paint.Style.FILL
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val image = bitmap ?: return false
        if (destination.isEmpty) return false
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            if (!destination.contains(event.x, event.y)) return false
            parent?.requestDisallowInterceptTouchEvent(true)
        }
        if (event.actionMasked == MotionEvent.ACTION_CANCEL) {
            parent?.requestDisallowInterceptTouchEvent(false)
            return true
        }
        val horizontal = ((event.x - destination.left) / destination.width()).coerceIn(0f, 1f)
        val vertical = ((event.y - destination.top) / destination.height()).coerceIn(0f, 1f)
        val x = (horizontal * image.width).toInt().coerceAtMost(image.width - 1)
        val y = (vertical * image.height).toInt().coerceAtMost(image.height - 1)
        sample = x to y
        invalidate()
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            onPick(horizontal, vertical)
            parent?.requestDisallowInterceptTouchEvent(false)
            performClick()
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    companion object {
        /** Reads at source resolution. The preview can be downsampled independently. Run on IO. */
        @Suppress("DEPRECATION")
        fun sampleSource(path: String, filesDir: File, horizontal: Float, vertical: Float): Int? {
            if (!ImagePathMatch.isInside(path, filesDir)) return null
            val options = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inPreferredColorSpace = android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB)
            }
            val transform = ExifOrientation.transformOf(ImageOrientationIo.readOrientation(path))
            val decoder = runCatching { BitmapRegionDecoder.newInstance(path, false) }.getOrNull()
            if (decoder != null) {
                val region = try {
                    val area = sampleArea(decoder.width, decoder.height, transform, horizontal, vertical)
                    runCatching { decoder.decodeRegion(area, options) }.getOrNull()
                } finally {
                    decoder.recycle()
                }
                if (region != null) {
                    return try { average(region, Rect(0, 0, region.width, region.height)) } finally { region.recycle() }
                }
            }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || bounds.outWidth.toLong() * bounds.outHeight > 4_000_000) return null
            val original = BitmapFactory.decodeFile(path, options) ?: return null
            return try {
                average(original, sampleArea(original.width, original.height, transform, horizontal, vertical))
            } finally {
                original.recycle()
            }
        }

        private fun sampleArea(width: Int, height: Int, transform: ExifOrientation.Transform, h: Float, v: Float): Rect {
            val rotated = transform.degrees == 90 || transform.degrees == 270
            val displayWidth = if (rotated) height else width
            val displayHeight = if (rotated) width else height
            val displayX = (h * displayWidth).toInt().coerceIn(0, displayWidth - 1)
            val displayY = (v * displayHeight).toInt().coerceIn(0, displayHeight - 1)
            val (unmirroredX, y) = when (transform.degrees) {
                90 -> displayY to (height - 1 - displayX)
                180 -> (width - 1 - displayX) to (height - 1 - displayY)
                270 -> (width - 1 - displayY) to displayX
                else -> displayX to displayY
            }
            val x = if (transform.mirrored) width - 1 - unmirroredX else unmirroredX
            return Rect(maxOf(0, x - 2), maxOf(0, y - 2), minOf(width, x + 3), minOf(height, y + 3))
        }

        private fun average(image: Bitmap, area: Rect): Int? {
            var red = 0L
            var green = 0L
            var blue = 0L
            var weight = 0
            for (y in area.top until area.bottom) for (x in area.left until area.right) {
                val pixel = image.getPixel(x, y)
                val alpha = Color.alpha(pixel)
                weight += alpha
                red += Color.red(pixel) * alpha
                green += Color.green(pixel) * alpha
                blue += Color.blue(pixel) * alpha
            }
            if (weight == 0) return null
            return ColorSpace.rgb(
                (red.toDouble() / weight).roundToInt(), (green.toDouble() / weight).roundToInt(),
                (blue.toDouble() / weight).roundToInt()
            )
        }
    }
}
