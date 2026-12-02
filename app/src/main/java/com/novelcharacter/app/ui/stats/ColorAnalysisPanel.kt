package com.novelcharacter.app.ui.stats

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.TypedValue
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import com.novelcharacter.app.R
import com.novelcharacter.app.util.color.ColorAnalytics
import com.novelcharacter.app.util.color.ColorFamily
import kotlin.math.sqrt

internal class ColorAnalysisPanel(
    context: Context, private val result: ColorAnalytics.Result
) : LinearLayout(context) {
    private val panel = LinearLayout(context).apply { orientation = VERTICAL }
    private val density = resources.displayMetrics.density

    init {
        orientation = VERTICAL
        addView(title(context.getString(R.string.color_analysis_title)))
        if (result.slots.isNotEmpty()) {
            val slots = result.slots.keys.toList()
            addView(Spinner(context).apply {
                contentDescription = context.getString(R.string.color_analysis_slot)
                adapter = ArrayAdapter(context, android.R.layout.simple_spinner_item,
                    listOf(context.getString(R.string.color_analysis_all)) + slots).also {
                    it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
                }
                onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                    override fun onNothingSelected(parent: AdapterView<*>?) = render(result.overall)
                    override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                        val slot = slots.getOrNull(position - 1)
                        render(result.slots[slot] ?: result.overall)
                    }
                }
            })
        }
        addView(panel)
        render(result.overall)
    }

    private fun render(data: ColorAnalytics.Distribution) {
        panel.removeAllViews()
        if (data.families.isEmpty()) {
            panel.addView(text(context.getString(R.string.color_analysis_empty)))
        } else {
            panel.addView(title(context.getString(R.string.color_family)))
            val families = ColorFamily.entries.filter { (data.families[it] ?: 0) > 0 }
            val maximum = data.families.values.maxOrNull() ?: 1
            for (family in families) {
                bar(family.label, data.families.getValue(family), maximum, family.representative)
            }
        }
        if (data.approximate + data.unreadable > 0) {
            panel.addView(text(context.getString(R.string.color_analysis_notes, data.approximate, data.unreadable)))
        }
        if (data.lightness.sum() > 0) {
            histogram(context.getString(R.string.color_lightness), data.lightness, listOf("0–0.2", "0.2–0.4", "0.4–0.6", "0.6–0.8", "0.8–1"))
            histogram(context.getString(R.string.color_analysis_chroma), data.chroma, listOf("0–0.06", "0.06–0.12", "0.12–0.18", "0.18–0.24", "0.24+"))
        }
        if (data.points.isNotEmpty()) {
            panel.addView(title(context.getString(R.string.color_analysis_scatter)))
            panel.addView(Scatter(context, data.points), LayoutParams(LayoutParams.MATCH_PARENT, dp(210)))
        }
        val withoutHue = data.withoutDistinctHue
        if (withoutHue > 0) panel.addView(text(context.getString(R.string.color_analysis_no_hue, withoutHue)))
    }

    private fun histogram(title: String, bins: List<Int>, labels: List<String>) {
        panel.addView(title(title))
        val maximum = bins.maxOrNull() ?: 1
        bins.forEachIndexed { i, count ->
            bar(labels[i], count, maximum, 0x4365A1)
        }
    }

    private fun bar(name: String, count: Int, maximum: Int, rgb: Int) {
        val fill = LinearLayout(context)
        val ratio = (count.toFloat() / maximum.coerceAtLeast(1)).coerceIn(0f, 1f)
        fill.weightSum = 1f
        val color = View(context).apply { setBackgroundColor(Color.BLACK or rgb) }
        if (count > 0) fill.addView(color, LayoutParams(0, dp(8), ratio))
        panel.addView(text(context.getString(R.string.color_analysis_count, name, count)))
        panel.addView(fill, LayoutParams(LayoutParams.MATCH_PARENT, dp(8)).apply { bottomMargin = dp(5) })
    }

    private fun text(caption: String) = TextView(context).apply {
        text = caption
        textSize = 13f
    }
    private fun title(caption: String) = text(caption).apply {
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        setPadding(0, dp(8), 0, dp(4))
    }
    private fun dp(value: Int): Int = (value * density).toInt()

    private class Scatter(context: Context, private val points: List<ColorAnalytics.Point>) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val density = resources.displayMetrics.density
        private val ink = run {
            val value = android.util.TypedValue()
            context.theme.resolveAttribute(com.google.android.material.R.attr.colorOnSurface, value, true)
            if (value.resourceId != 0) context.getColor(value.resourceId) else value.data
        }

        init {
            contentDescription = context.getString(R.string.color_analysis_scatter_summary, points.sumOf { it.count })
        }

        override fun onDraw(canvas: Canvas) {
            paint.textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 11f, resources.displayMetrics)
            val labelHeight = paint.fontMetrics.descent - paint.fontMetrics.ascent
            val left = maxOf(24 * density, paint.measureText("0") + 10 * density)
            val top = 10 * density
            val right = width - 8 * density
            val bottom = height - labelHeight - 9 * density
            if (right <= left || bottom <= top) return
            paint.color = ink
            paint.strokeWidth = density
            canvas.drawLine(left, top, left, bottom, paint)
            canvas.drawLine(left, bottom, right, bottom, paint)
            val tickLeft = left - paint.measureText("0") - 5 * density
            val tickBaseline = bottom - paint.fontMetrics.ascent + 4 * density
            canvas.drawText("1", tickLeft, top - paint.fontMetrics.ascent, paint)
            canvas.drawText("0", tickLeft, bottom, paint)
            canvas.drawText("0°", left, tickBaseline, paint)
            canvas.drawText("360°", right - paint.measureText("360°"), tickBaseline, paint)
            for (point in points) {
                val x = left + ((right - left) * point.hue / 360).toFloat()
                val y = bottom - ((bottom - top) * point.lightness).toFloat()
                val radius = (3.25f + sqrt(point.count.toFloat()).coerceAtMost(4f)) * density
                paint.color = ink
                canvas.drawCircle(x, y, radius + density, paint)
                paint.color = Color.BLACK or point.rgb
                canvas.drawCircle(x, y, radius, paint)
            }
        }
    }
}
