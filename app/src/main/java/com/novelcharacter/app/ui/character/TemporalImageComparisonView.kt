package com.novelcharacter.app.ui.character

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.util.AttributeSet
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import com.google.android.material.color.MaterialColors
import com.novelcharacter.app.R
import kotlin.math.roundToInt

/**
 * Two images in the same frame, split by a vertical line. The line only chooses how much of each image is visible.
 *
 * Only the handle reacts to dragging, so the surrounding page keeps its vertical scroll. The host pairs this view with
 * a slider, which is what keyboards and accessibility services use.
 */
internal class TemporalImageComparisonView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    ViewGroup(context, attrs) {
    /** An image, or the reason why there is none. */
    data class Side(val image: Bitmap?, val status: String)

    private class Pane(val image: ImageView, val status: TextView)

    private val left = pane()
    private val right = pane()
    private val gripSize = dp(48)

    /** The draggable strip around the line. It stays inside the frame, so it can be grabbed again at either end. */
    private val grip = Rect()
    private var grabOffset = 0f
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = MaterialColors.getColor(this@TemporalImageComparisonView, androidx.appcompat.R.attr.colorPrimary)
        strokeWidth = dp(3).toFloat()
    }
    private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = MaterialColors.getColor(this@TemporalImageComparisonView, com.google.android.material.R.attr.colorOnPrimary)
        strokeWidth = dp(2).toFloat()
        strokeCap = Paint.Cap.ROUND
    }
    /** Wide enough to keep the words clear of the handle. */
    private val statusMargin = dp(28)
    private val minimumStatusWidth = dp(104)

    /** Share of the width that shows the left image, 0 to 1. */
    var divider = 0.5f
        set(value) {
            val next = value.coerceIn(0f, 1f)
            if (field == next) return
            field = next
            requestLayout()
            invalidate()
        }
    var onDividerDragged: (Float) -> Unit = {}

    init {
        setBackgroundColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorSurfaceVariant))
    }

    fun show(leftSide: Side, rightSide: Side) {
        for ((pane, side) in listOf(left to leftSide, right to rightSide)) {
            pane.image.setImageBitmap(side.image)
            pane.image.contentDescription = side.status
            pane.image.isVisible = side.image != null
            pane.status.text = side.status
            pane.status.isVisible = side.image == null
        }
    }

    private fun pane() = Pane(
        ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER },
        TextView(context).apply {
            gravity = Gravity.CENTER
            setTextAppearance(R.style.TextAppearance_App_Body)
        }
    ).also {
        addView(it.image)
        addView(it.status)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = resolveSize(dp(280), heightMeasureSpec)
        fun exactly(size: Int) = MeasureSpec.makeMeasureSpec(size.coerceAtLeast(0), MeasureSpec.EXACTLY)
        val line = (width * divider).roundToInt()
        for ((pane, share) in listOf(left to line, right to width - line)) {
            pane.image.measure(exactly(width), exactly(height))
            pane.status.measure(exactly(share - statusMargin * 2), exactly(height))
        }
        setMeasuredDimension(width, height)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val width = r - l
        val height = b - t
        val line = (width * divider).roundToInt()
        left.image.layout(0, 0, width, height)
        left.image.clipBounds = Rect(0, 0, line, height)
        right.image.layout(0, 0, width, height)
        right.image.clipBounds = Rect(line, 0, width, height)
        placeStatus(left.status, 0, line, height)
        placeStatus(right.status, line, width, height)
        val start = (line - gripSize / 2).coerceIn(0, (width - gripSize).coerceAtLeast(0))
        grip.set(start, 0, start + gripSize, height)
        ViewCompat.setSystemGestureExclusionRects(this,
            listOf(Rect(grip.left, (height - gripSize) / 2, grip.right, (height + gripSize) / 2)))
    }

    private fun placeStatus(view: TextView, start: Int, end: Int, height: Int) {
        view.layout(start + statusMargin, 0, (end - statusMargin).coerceAtLeast(start + statusMargin), height)
        view.alpha = if (end - start >= minimumStatusWidth) 1f else 0f
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val line = width * divider
        val middle = height / 2f
        canvas.drawLine(line, 0f, line, height.toFloat(), linePaint)
        canvas.drawCircle(grip.exactCenterX(), middle, gripSize * 0.36f, linePaint)
        val tip = gripSize * 0.1f
        for (side in listOf(-1, 1)) {
            val end = grip.exactCenterX() + side * gripSize * 0.2f
            canvas.drawLine(grip.exactCenterX() + side * tip * 0.4f, middle, end, middle, arrowPaint)
            canvas.drawLine(end, middle, end - side * tip, middle - tip, arrowPaint)
            canvas.drawLine(end, middle, end - side * tip, middle + tip, arrowPaint)
        }
    }

    /** Dragging repeats what the host's slider and buttons do, so a tap has no separate action to announce. */
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (event.x < grip.left || event.x >= grip.right) return false
                grabOffset = width * divider - event.x
                parent.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> {
                divider = (event.x + grabOffset) / width
                onDividerDragged(divider)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> parent.requestDisallowInterceptTouchEvent(false)
        }
        return true
    }
}
