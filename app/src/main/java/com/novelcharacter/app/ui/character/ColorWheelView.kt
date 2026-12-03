package com.novelcharacter.app.ui.character

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.SweepGradient
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import com.novelcharacter.app.util.color.ColorHarmony
import com.novelcharacter.app.util.color.ColorSpace
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

internal class ColorWheelView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val hueColors = intArrayOf(Color.RED, Color.YELLOW, Color.GREEN, Color.CYAN, Color.BLUE, Color.MAGENTA, Color.RED)
    private val hsv = floatArrayOf(0f, 0f, 1f)
    private var hueShader: SweepGradient? = null
    private var radialShader: RadialGradient? = null
    private var approximate = false
    private var hasSelection = false
    private var lastRelation: ColorHarmony.Relation? = null
    private var lastHapticAt = 0L
    private var markers: List<ColorHarmony.WheelGuide> = emptyList()
    private var markersFor: Pair<Int?, Float>? = null
    var reference: Pair<String, Int>? = null
        set(value) { field = value; invalidate() }
    var otherColors: List<Pair<String, Int>> = emptyList()
        set(value) { field = value; invalidate() }
    var onPick: (Int, Boolean) -> Unit = { _, _ -> }
    var onShowGroup: (List<String>) -> Unit = {}

    private data class ColorDot(val x: Float, val y: Float, val name: String, val rgb: Int)
    private var groupedDots = emptyList<List<ColorDot>>()
    private var pressedGroup: List<ColorDot>? = null
    private var touchDownX = 0f
    private var touchDownY = 0f
    private val dp = resources.displayMetrics.density
    private val guideDashes = DashPathEffect(floatArrayOf(3 * dp, 3 * dp), 0f)

    init {
        isFocusable = true
        contentDescription = context.getString(com.novelcharacter.app.R.string.color_wheel_tab)
    }

    val brightness get() = hsv[2]
    val rgb get() = ColorSpace.fromHsv(hsv[0], hsv[1], hsv[2])
    val isGuideHiddenByBrightness: Boolean get() {
        val base = reference?.second ?: return false
        return ColorHarmony.isChromatic(ColorSpace.toLch(base)) && guides().isEmpty()
    }

    fun showColor(rgb: Int?, isApproximate: Boolean) {
        if (rgb != null) Color.colorToHSV(Color.BLACK or rgb, hsv)
        approximate = isApproximate
        hasSelection = rgb != null
        invalidate()
    }

    /**
     * 밝기를 바꾼다. **고르기는 값을 바꾼 조작만 만든다** — 막대에 손을 댔다 뗀 것(터치 사건)은
     * 고르기가 아니다(설계 10-4-a v0.22). 끄는 도중 값이 한 번도 안 바뀌었으면 끝 처리도 부르지 않는다.
     * 웹 목업의 `change` 사건은 값이 바뀔 때만 오지만 안드로이드의 터치 끝 사건은 언제나 온다.
     */
    fun changeBrightness(value: Float, finished: Boolean) {
        val changed = value != hsv[2]
        if (changed) {
            hsv[2] = value
            approximate = false
            hasSelection = true
            brightnessMoved = true
            if (!finished) notifyRelationChange()
            invalidate()
        }
        if (finished) {
            val moved = brightnessMoved
            brightnessMoved = false
            if (moved) onPick(rgb, true)
        } else if (changed) {
            onPick(rgb, false)
        }
    }

    fun startBrightnessDrag() {
        lastRelation = currentRelation()
        brightnessMoved = false
    }

    private var brightnessMoved = false

    private val radius get() = (minOf(width, height) / 2f - 12 * resources.displayMetrics.density).coerceAtLeast(1f)

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val x = w / 2f
        val y = h / 2f
        hueShader = SweepGradient(x, y, hueColors, null)
        radialShader = RadialGradient(x, y, radius, Color.WHITE, Color.TRANSPARENT, Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val radius = radius
        paint.style = Paint.Style.FILL
        paint.shader = hueShader
        canvas.drawCircle(cx, cy, radius, paint)
        paint.shader = radialShader
        canvas.drawCircle(cx, cy, radius, paint)
        paint.shader = null
        paint.color = Color.argb(((1f - hsv[2]) * 255).toInt(), 0, 0, 0)
        canvas.drawCircle(cx, cy, radius, paint)

        val relation = currentRelation()
        val markers = guides()
        val activeGuide = markers.filter { it.relation == relation }
            .minByOrNull { ColorHarmony.hueDistance(it.hue.toDouble(), hsv[0].toDouble()) }
        val dot = 5f * dp
        for (marker in markers) {
            val (x, y) = point(marker.hue, marker.saturation)
            paint.strokeWidth = dp
            paint.color = Color.argb(170, 255, 255, 255)
            paint.pathEffect = guideDashes
            canvas.drawLine(cx, cy, x, y, paint)
            paint.pathEffect = null
            drawGuide(canvas, marker.relation, x, y, dot, marker == activeGuide)
        }

        val scratch = FloatArray(3)
        paint.style = Paint.Style.FILL
        val dotGroups = ArrayList<List<ColorDot>>()
        for ((name, color) in otherColors.filter { it != reference }) {
            Color.colorToHSV(Color.BLACK or color, scratch)
            val (x, y) = point(scratch[0], scratch[1])
            val neighbors = dotGroups.filter { group -> group.any { hypot(it.x - x, it.y - y) <= 12 * dp } }
            dotGroups.removeAll(neighbors.toSet())
            dotGroups.add(neighbors.flatten() + ColorDot(x, y, name, color))
        }
        groupedDots = dotGroups
        for (group in dotGroups) {
            val first = group.first()
            drawColorDot(canvas, first.x, first.y, first.rgb, dot * 0.75f)
            if (group.size > 1) drawLabel(canvas, group.size.toString(), first.x + dot, first.y - dot)
        }
        reference?.let { (name, rgb) ->
            Color.colorToHSV(Color.BLACK or rgb, scratch)
            val (x, y) = point(scratch[0], scratch[1])
            drawColorDot(canvas, x, y, rgb, dot)
            drawLabel(canvas, name, x + dot, y - dot)
        }
        activeGuide?.let { marker ->
            val (x, y) = point(marker.hue, marker.saturation)
            drawLabel(canvas, marker.relation.label, x + dot, y - dot)
        }
        if (hasSelection) {
            val (x, y) = point(hsv[0], hsv[1])
            paint.color = Color.WHITE
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2 * dp
            if (approximate) paint.pathEffect = guideDashes
            canvas.drawCircle(x, y, dot * 1.5f, paint)
            paint.color = Color.BLACK
            canvas.drawCircle(x, y, dot * 1.2f, paint)
            paint.pathEffect = null
        }
    }

    private fun drawGuide(canvas: Canvas, relation: ColorHarmony.Relation, x: Float, y: Float, size: Float, active: Boolean) {
        val path = Path()
        when (relation) {
            ColorHarmony.Relation.COMPLEMENT, ColorHarmony.Relation.ANALOGOUS ->
                path.addCircle(x, y, size, Path.Direction.CW)
            ColorHarmony.Relation.TRIAD -> {
                path.moveTo(x, y - size)
                path.lineTo(x + size, y + size)
                path.lineTo(x - size, y + size)
                path.close()
            }
            ColorHarmony.Relation.SPLIT_COMPLEMENT -> {
                path.moveTo(x, y - size)
                path.lineTo(x + size, y)
                path.lineTo(x, y + size)
                path.lineTo(x - size, y)
                path.close()
            }
            else -> return
        }
        paint.color = Color.BLACK
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 3 * dp
        canvas.drawPath(path, paint)
        paint.color = Color.WHITE
        paint.style = if (active) Paint.Style.FILL else Paint.Style.STROKE
        paint.strokeWidth = dp
        canvas.drawPath(path, paint)
        if (relation == ColorHarmony.Relation.COMPLEMENT) {
            paint.color = if (active) Color.BLACK else Color.WHITE
            paint.style = Paint.Style.FILL
            canvas.drawCircle(x, y, size / 2.5f, paint)
        }
    }

    private fun drawColorDot(canvas: Canvas, x: Float, y: Float, rgb: Int, size: Float) {
        paint.style = Paint.Style.FILL
        paint.color = Color.WHITE
        canvas.drawCircle(x, y, size, paint)
        paint.color = Color.BLACK or rgb
        canvas.drawCircle(x, y, (size - dp).coerceAtLeast(0f), paint)
    }

    private fun drawLabel(canvas: Canvas, name: String, x: Float, y: Float) {
        paint.textSize = 12 * resources.displayMetrics.scaledDensity
        val text = android.text.TextUtils.ellipsize(name, android.text.TextPaint(paint), width * 0.45f,
            android.text.TextUtils.TruncateAt.END).toString()
        val left = x.coerceIn(dp, (width - paint.measureText(text) - dp).coerceAtLeast(dp))
        val baseline = y.coerceIn(paint.textSize, (height - dp).coerceAtLeast(paint.textSize))
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 3 * dp
        paint.color = Color.BLACK
        canvas.drawText(text, left, baseline, paint)
        paint.style = Paint.Style.FILL
        paint.color = Color.WHITE
        canvas.drawText(text, left, baseline, paint)
    }

    private fun point(hue: Float, saturation: Float): Pair<Float, Float> {
        val angle = Math.toRadians(hue.toDouble())
        val distance = radius * saturation
        return width / 2f + cos(angle).toFloat() * distance to height / 2f + sin(angle).toFloat() * distance
    }

    private fun currentRelation(): ColorHarmony.Relation? {
        val base = reference?.second ?: return null
        if (!hasSelection || approximate) return null
        return ColorHarmony.relationOf(ColorSpace.toLch(base), ColorSpace.toLch(rgb))
    }

    private fun notifyRelationChange() {
        val next = currentRelation()
        val now = SystemClock.elapsedRealtime()
        if (next != null && next != lastRelation && now - lastHapticAt >= 800) {
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            lastHapticAt = now
        }
        lastRelation = next
    }

    private fun guides(): List<ColorHarmony.WheelGuide> {
        val base = reference?.second
        val key = base to hsv[2]
        if (markersFor != key) {
            markers = base?.let { ColorHarmony.wheelGuides(it, hsv[2]) }.orEmpty()
            markersFor = key
        }
        return markers
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val nearGuide = guides().any {
                    val (x, y) = point(it.hue, it.saturation)
                    hypot(event.x - x, event.y - y) <= 5 * dp
                }
                if (!nearGuide && hypot(event.x - width / 2f, event.y - height / 2f) > radius) return false
                parent?.requestDisallowInterceptTouchEvent(true)
                lastRelation = currentRelation()
                touchDownX = event.x
                touchDownY = event.y
                pressedGroup = if (nearGuide) null else groupedDots.firstOrNull { group ->
                    group.size > 1 && hypot(event.x - group.first().x, event.y - group.first().y) <= 10 * dp
                }
                if (pressedGroup != null) return true
            }
            MotionEvent.ACTION_CANCEL -> {
                pressedGroup = null
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> Unit
            else -> return super.onTouchEvent(event)
        }
        val group = pressedGroup
        if (group != null) {
            val moved = hypot(event.x - touchDownX, event.y - touchDownY) >= ViewConfiguration.get(context).scaledTouchSlop
            if (!moved) {
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    pressedGroup = null
                    parent?.requestDisallowInterceptTouchEvent(false)
                    onShowGroup(group.map { it.name })
                    performClick()
                }
                return true
            }
            pressedGroup = null
        }
        val x = event.x - width / 2f
        val y = event.y - height / 2f
        hsv[0] = ColorSpace.normalizeHue(Math.toDegrees(atan2(y.toDouble(), x.toDouble()))).toFloat()
        hsv[1] = (hypot(x, y) / radius).coerceIn(0f, 1f)
        hasSelection = true
        approximate = false
        val finished = event.actionMasked == MotionEvent.ACTION_UP
        if (event.actionMasked == MotionEvent.ACTION_MOVE) notifyRelationChange() else lastRelation = currentRelation()
        invalidate()
        onPick(rgb, finished)
        if (finished) {
            parent?.requestDisallowInterceptTouchEvent(false)
            performClick()
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()
}
