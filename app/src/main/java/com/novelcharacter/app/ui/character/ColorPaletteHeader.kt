package com.novelcharacter.app.ui.character

import android.content.Context
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.ColorFieldConfig
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.util.color.ColorHarmony
import com.novelcharacter.app.util.color.ColorPickerState
import com.novelcharacter.app.util.color.ColorSpace
import com.novelcharacter.app.util.color.ColorValue

internal class ColorPaletteHeader(
    context: Context,
    group: String,
    private val fields: List<FieldDefinition>,
    recommend: (() -> Unit)? = null,
    private val openColor: ((FieldDefinition, Int) -> Unit)? = null,
    private val stateOf: (FieldDefinition) -> ColorPickerState? = { null },
    /** 이 캐릭터의 짝(저장된 것 + 저장 전 편집) — 견본과 관계가 주인의 색을 먼저 본다(설계 5장). */
    private val ownerRowsOf: (FieldDefinition) -> List<com.novelcharacter.app.data.model.ColorOverrideRow> = { emptyList() }
) : LinearLayout(context) {
    private data class Swatch(val field: FieldDefinition, val index: Int, val name: String, val value: ColorValue)
    private val swatches = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
    private val relationships = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
    private val size = (context.resources.displayMetrics.density * 16).toInt()
    private val touch = (context.resources.displayMetrics.density * 48).toInt()
    // scroll-cap-exempt: 관계 칩 한 줄을 가로로 스크롤한다.
    private val relationsLine = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        addView(relationships)
    }

    init {
        orientation = VERTICAL
        val heading = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        heading.addView(TextView(context).apply {
            text = group.ifBlank { context.getString(R.string.color_palette_title) }
            textSize = 14f
        }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        if (recommend != null) heading.addView(MaterialButton(context).apply {
            text = context.getString(R.string.color_palette_button)
            val secondary = com.google.android.material.R.attr.colorSecondaryContainer
            val ink = com.google.android.material.R.attr.colorOnSecondaryContainer
            backgroundTintList = ColorStateList.valueOf(com.google.android.material.color.MaterialColors.getColor(this, secondary))
            setTextColor(com.google.android.material.color.MaterialColors.getColor(this, ink))
            setOnClickListener { recommend() }
        })
        addView(heading)
        // scroll-cap-exempt: 견본 한 줄을 가로로 스크롤한다.
        addView(HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(swatches)
        })
        addView(relationsLine)
    }

    private var presentation: Map<Long, (String) -> Int?> = emptyMap()
    private var values: ((FieldDefinition) -> String)? = null

    fun setPresentation(
        dictionary: com.novelcharacter.app.util.color.ColorDictionary?,
        entries: Map<Long, List<com.novelcharacter.app.data.model.FieldValueEntry>>
    ) {
        presentation = fields.associate { it.id to com.novelcharacter.app.util.color.ColorNames.resolver(entries[it.id].orEmpty(), dictionary) }
        values?.let(::bind)
    }

    fun bind(valueOf: (FieldDefinition) -> String) {
        this.values = valueOf
        val values = fields.flatMap { field ->
            val config = ColorFieldConfig.fromConfig(field.config)
            val state = stateOf(field) ?: ColorPickerState(valueOf(field), config)
            state.targets.mapIndexedNotNull { index, target ->
                if (index >= config.slots.size && target.originalIndex != null && state.current(index).isBlank()) return@mapIndexedNotNull null
                if (index > 0 && target.originalIndex == null && target.slot == null) return@mapIndexedNotNull null
                val label = if (target.slot != null) field.name + " · " + target.slot
                    else if (config.mode == ColorFieldConfig.Mode.LIST) field.name + " " + (index + 1)
                    else field.name
                val named = presentation[field.id] ?: { null }
                val raw = state.current(index)
                val slot = if (config.mode == ColorFieldConfig.Mode.SLOTS) target.slot else null
                // 주인의 색은 사용자가 고른 정확한 색이다(설계 6-2) — 관계 계산에도 든다.
                val own = com.novelcharacter.app.util.color.ColorResolution.of(config.mode, ownerRowsOf(field), named).ownerRgb(slot, raw)
                Swatch(field, index, label, own?.let { ColorValue.Exact(raw, it) } ?: ColorValue.parse(raw, named))
            }
        }
        swatches.removeAllViews()
        relationships.removeAllViews()
        for ((field, index, name, value) in values) {
            swatches.addView(TextView(context).apply {
                text = name
                textSize = 12f
                gravity = Gravity.CENTER_VERTICAL
                setPaddingRelative(size / 3, size / 2, size, size / 2)
                val icon = (ColorSwatchDrawable.of(context, value) ?: android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setStroke(size / 12, context.getColor(R.color.outline))
                }).apply { setBounds(0, 0, size, size) }
                compoundDrawablePadding = size / 3
                setCompoundDrawablesRelative(icon, null, null, null)
                if (openColor != null) {
                    minHeight = touch
                    minWidth = touch
                    setOnClickListener { openColor.invoke(field, index) }
                }
            })
        }
        val exact = values.mapNotNull { swatch ->
            (swatch.value as? ColorValue.Exact)?.let { swatch.name to ColorSpace.toLch(it.rgb) }
        }
        for ((index, first) in exact.withIndex()) {
            for (second in exact.subList(index + 1, exact.size)) {
                val relation = ColorHarmony.relationOf(first.second, second.second) ?: continue
                relationships.addView(TextView(context).apply {
                    text = context.getString(R.string.color_pair_relation, first.first, second.first, relation.label)
                    setPaddingRelative(0, size / 3, size, size / 3)
                    textSize = 12f
                })
            }
        }
        relationsLine.visibility = if (relationships.childCount > 0) View.VISIBLE else View.GONE
    }
}
