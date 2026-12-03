package com.novelcharacter.app.ui.character

import android.content.Context
import android.graphics.Color
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import com.novelcharacter.app.R
import com.novelcharacter.app.util.ContrastText
import com.novelcharacter.app.util.color.ColorSpace
import com.novelcharacter.app.util.color.ColorValue
import kotlin.math.roundToInt

internal object ColorSwatchDrawable {
    fun selectionIcon(context: Context, value: ColorValue): Drawable {
        val density = context.resources.displayMetrics.density
        val size = (24 * density).roundToInt()
        val swatch = of(context, value)
        if (swatch != null) {
            swatch.shape = GradientDrawable.OVAL
            swatch.setSize(size, size)
            return swatch
        }
        val outline = context.getColor(R.color.outline)
        val ink = context.getColor(R.color.on_surface)
        val marker = if (value.raw.isBlank()) "🎨" else "?"
        return object : Drawable() {
            private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            override fun getIntrinsicWidth() = size
            override fun getIntrinsicHeight() = size

            override fun draw(canvas: Canvas) {
                val x = bounds.exactCenterX()
                val y = bounds.exactCenterY()
                val radius = minOf(bounds.width(), bounds.height()) / 2f - density
                if (radius <= 0) return
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = density
                paint.color = outline
                if (value.raw.isBlank()) paint.pathEffect = android.graphics.DashPathEffect(floatArrayOf(2 * density, 2 * density), 0f)
                canvas.drawCircle(x, y, radius, paint)
                paint.pathEffect = null
                paint.style = Paint.Style.FILL
                paint.color = ink
                paint.textSize = radius * 1.35f
                paint.textAlign = Paint.Align.CENTER
                canvas.drawText(marker, x, y - (paint.ascent() + paint.descent()) / 2, paint)
            }

            override fun setAlpha(alpha: Int) { paint.alpha = alpha }
            override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) { paint.colorFilter = colorFilter }
            @Deprecated("Use the view's opacity")
            override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
        }
    }

    fun of(context: Context, value: ColorValue): GradientDrawable? {
        val rgb = when (value) {
            is ColorValue.Exact -> value.rgb
            is ColorValue.Approximate -> value.rgb
            is ColorValue.Unreadable -> return null
        }
        val density = context.resources.displayMetrics.density
        return GradientDrawable().apply {
            cornerRadius = 6 * density
            setColor(rgb or Color.BLACK)
            if (value is ColorValue.Approximate) {
                setStroke((2 * density).roundToInt(), ContrastText.on(rgb), 3 * density, 2 * density)
            } else {
                val surface = ColorSpace.toLab(context.getColor(R.color.surface))
                val similarToSurface = surface.distanceSquared(ColorSpace.toLab(rgb)) < 0.06 * 0.06
                val width = if (similarToSurface) 2 * density else density
                setStroke(width.roundToInt(), context.getColor(R.color.outline))
            }
        }
    }
}
