package com.novelcharacter.app.ui.character

import android.content.Context
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.slider.Slider
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.FieldFilter
import com.novelcharacter.app.data.model.FieldType
import com.novelcharacter.app.util.color.ColorAnalytics
import com.novelcharacter.app.util.color.ColorFamily
import com.novelcharacter.app.util.color.ColorValue
import kotlin.math.roundToInt

internal class ColorFilterEditor(
    context: Context,
    private val normalValues: View,
    restored: FieldFilter?,
    private vararg val normalMatchControls: View
) : LinearLayout(context) {
    private var field: FieldDefinition? = null
    private var pending: FieldFilter? = restored
    private val notice = TextView(context)
    private val actions = LinearLayout(context)
    private val clear = button(context.getString(R.string.color_filter_clear)) {
        pending = null
        update()
    }
    init {
        orientation = VERTICAL
        visibility = GONE
        // scroll-cap-exempt: 검색 필터 버튼 한 줄을 가로로 스크롤한다.
        addView(HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(actions)
        })
        actions.addView(button(context.getString(R.string.color_family)) { pickFamilies() })
        actions.addView(button(context.getString(R.string.color_filter_near)) { pickNear() })
        actions.addView(clear)
        addView(notice)
    }

    fun bind(field: FieldDefinition?) {
        this.field = field
        if (pending?.fieldId != field?.id) pending = null
        visibility = if (field?.fieldType == FieldType.COLOR) VISIBLE else GONE
        update()
    }

    fun condition(): FieldFilter? = pending

    private fun update() {
        val color = pending
        normalValues.visibility = if (color == null) VISIBLE else GONE
        normalMatchControls.forEach { it.visibility = normalValues.visibility }
        notice.visibility = if (color == null) GONE else VISIBLE
        clear.visibility = notice.visibility
        notice.text = color?.let { colorFilterCaption(context, it) }.orEmpty()
    }

    private fun pickFamilies() {
        val field = field ?: return
        val families = ColorFamily.entries
        val chosen = pending?.takeIf { it.matchMode == ColorAnalytics.FILTER_FAMILY }?.values.orEmpty()
        val checks = BooleanArray(families.size) { families[it].name in chosen }
        MaterialAlertDialogBuilder(context).setTitle(R.string.color_family)
            .setMultiChoiceItems(families.map { it.label }.toTypedArray(), checks) { _, i, checked -> checks[i] = checked }
            .setPositiveButton(R.string.confirm) { _, _ ->
                val names = families.filterIndexed { i, _ -> checks[i] }.map { it.name }
                pending = if (names.isEmpty()) null else condition(field, names, ColorAnalytics.FILTER_FAMILY)
                update()
            }.setNegativeButton(R.string.cancel, null).show()
    }

    private fun pickNear() {
        val field = field ?: return
        val existing = pending?.takeIf { it.matchMode == ColorAnalytics.FILTER_NEAR }
        val input = TextInputEditText(context).apply {
            isSingleLine = true
            setText(existing?.values?.firstOrNull().orEmpty())
        }
        val codeField = TextInputLayout(context).apply {
            hint = context.getString(R.string.color_filter_code_label)
            addView(input)
            fun updateSwatch(raw: CharSequence?) {
                val rgb = ColorValue.exactRgb(raw?.toString().orEmpty())
                startIconDrawable = rgb?.let { ColorSwatchDrawable.of(context, ColorValue.Exact(ColorValue.format(it), it)) }
                setStartIconTintList(null)
                error = null
            }
            input.doAfterTextChanged(::updateSwatch)
            updateSwatch(input.text)
        }
        val slider = Slider(context).apply {
            valueFrom = 0.02f
            valueTo = 0.30f
            stepSize = 0.01f
            val restored = existing?.values?.getOrNull(1)?.toFloatOrNull()?.takeIf(Float::isFinite)
            value = restored?.coerceIn(valueFrom, valueTo)?.let { (it * 100).roundToInt() / 100f } ?: 0.08f
            contentDescription = context.getString(R.string.color_filter_tolerance)
        }
        val content = LinearLayout(context).apply {
            orientation = VERTICAL
            val pad = (context.resources.displayMetrics.density * 16).toInt()
            setPadding(pad, 0, pad, 0)
            addView(codeField)
            addView(TextView(context).apply { setText(R.string.color_filter_tolerance) })
            addView(slider)
        }
        val dialog = MaterialAlertDialogBuilder(context).setTitle(R.string.color_filter_near).setView(content)
            .setPositiveButton(R.string.confirm, null).setNegativeButton(R.string.cancel, null).show()
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val code = ColorValue.exactRgb(input.text?.toString().orEmpty())
            if (code == null) {
                codeField.error = context.getString(R.string.color_filter_code_hint)
            } else {
                val tolerance = "%.2f".format(java.util.Locale.ROOT, slider.value)
                pending = condition(field, listOf(ColorValue.format(code), tolerance), ColorAnalytics.FILTER_NEAR)
                update()
                dialog.dismiss()
            }
        }
    }

    private fun condition(field: FieldDefinition, values: List<String>, mode: String) =
        FieldFilter(field.id, field.name, values, mode, field.key)

    private fun button(caption: String, action: () -> Unit) =
        Chip(context).apply {
            text = caption
            isCheckable = false
            setEnsureMinTouchTargetSize(true)
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginEnd = (8 * resources.displayMetrics.density).roundToInt()
            }
            setOnClickListener { action() }
        }
}

internal fun colorFilterCaption(context: Context, filter: FieldFilter): String = when (filter.matchMode) {
    ColorAnalytics.FILTER_FAMILY -> filter.values.mapNotNull { token ->
        ColorFamily.entries.firstOrNull { it.name == token }?.label
    }.joinToString(", ") { context.getString(R.string.color_family_restriction, it) }
    ColorAnalytics.FILTER_NEAR -> context.getString(R.string.color_filter_near_caption, filter.values.firstOrNull().orEmpty())
    else -> filter.values.joinToString(", ")
}
