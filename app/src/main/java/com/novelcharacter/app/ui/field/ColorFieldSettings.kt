package com.novelcharacter.app.ui.field

import android.content.Context
import android.graphics.Rect
import android.view.DragEvent
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputEditText
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.ColorFieldConfig
import com.novelcharacter.app.ui.character.colorRangeLabel
import com.novelcharacter.app.ui.common.HelpDialog
import com.novelcharacter.app.util.color.ColorPack
import com.novelcharacter.app.util.color.ColorRandom

internal class ColorFieldSettings(
    private val context: Context,
    private val initial: ColorFieldConfig,
    private val originalSlots: List<String>,
    private val restoredSlots: ArrayList<String>?,
    private val fieldName: () -> String
) {
    private var packs = initial.packs?.toList()
    private var availablePacks: List<ColorPack> = emptyList()
    private var rangeWasSet = initial.random.enabled || initial.random.range != ColorFieldConfig.Range.ALL
    private val ranges = ColorFieldConfig.Range.entries
    private val range = Spinner(context).apply {
        adapter = ArrayAdapter(context, android.R.layout.simple_spinner_item, ranges.map { colorRangeLabel(context, it) })
            .also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        setSelection(initial.random.range.ordinal)
        contentDescription = context.getString(R.string.color_random_range_label)
    }
    private val randomSwitch = MaterialSwitch(context).apply {
        setText(R.string.color_random_enabled)
        isChecked = initial.random.enabled
    }
    private val customEditors = listOf(
        R.string.color_l_min to initial.random.custom.lMin,
        R.string.color_l_max to initial.random.custom.lMax,
        R.string.color_c_min to initial.random.custom.cMin,
        R.string.color_c_max to initial.random.custom.cMax,
        R.string.color_h_from to initial.random.custom.hFrom,
        R.string.color_h_to to initial.random.custom.hTo
    ).map { (hint, initialValue) ->
        TextInputEditText(context).apply {
            this.hint = context.getString(hint)
            contentDescription = this.hint
            setSingleLine(true)
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(initialValue.toString())
        }
    }
    private val customRows = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        addView(TextView(context).apply { setText(R.string.color_custom_range_help) })
        for (pair in customEditors.chunked(2)) {
            addView(LinearLayout(context).apply {
                for (editor in pair) addView(editor, LinearLayout.LayoutParams(0, -2, 1f))
            })
        }
    }
    private val packPicker = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
        setText(R.string.color_match_packs)
        setOnClickListener { openPacks() }
    }
    private val missing = TextView(context)
    private val modes = ColorFieldConfig.Mode.entries
    private val mode = Spinner(context).apply {
        adapter = ArrayAdapter(context, android.R.layout.simple_spinner_item, listOf(
            context.getString(R.string.color_mode_single),
            context.getString(R.string.color_mode_list),
            context.getString(R.string.color_mode_slots)
        )).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        contentDescription = context.getString(R.string.color_settings_mode)
        setSelection(initial.mode.ordinal)
    }
    private data class SlotRow(val original: String?, var name: String)
    private val slots = mutableListOf<SlotRow>()
    private val slotRows = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setOnDragListener { _, event -> handleSlotDrag(event) }
    }
    private val slotError = TextView(context)
    private val slotInput = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        addView(slotRows)
        addView(slotError)
        addView(slotButton(context.getString(R.string.color_add_slot)) {
            slots.add(SlotRow(null, ""))
            renderSlots()
        })
        addView(slotButton(context.getString(R.string.color_slot_presets)) { chooseSlotPreset() })
    }
    /** 값 모양을 보고 담는 방식을 골랐을 때 그 이유 한 줄 ([applySuggestion]). */
    private val suggestionNote = TextView(context).apply { visibility = View.GONE }
    private val snap = MaterialSwitch(context).apply {
        setText(R.string.color_settings_snap)
        isChecked = initial.snapDefault
    }
    val root = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        visibility = View.GONE
        // 머리글은 이 창의 다른 도움말 자리와 **같은 모양**이다 — 이름표 끝의 ⓘ 아이콘을 누른다
        // (`dialog_field_edit.xml`의 `drawableEnd="@drawable/ic_help"`). 종전에는 테두리 단추 `?`가
        // 이름표에 붙어 있어 실기기에서 혼자 다른 부품처럼 보였다(2026.12.04).
        addView(TextView(context).apply {
            setText(R.string.color_settings_title)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, R.drawable.ic_help, 0)
            compoundDrawablePadding = dp(4)
            gravity = android.view.Gravity.CENTER_VERTICAL
            minHeight = dp(48)
            setBackgroundResource(selectableBackground())
            contentDescription = context.getString(R.string.color_settings_title) + ", " +
                context.getString(R.string.help_icon_desc)
            setOnClickListener { HelpDialog.showHelp(context, HelpDialog.Topic.COLOR_FIELD) }
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(8) })
        addView(suggestionNote)
        addView(mode)
        addView(slotInput)
        addView(snap)
        addView(TextView(context).apply { setText(R.string.color_settings_snap_help) })
        addView(packPicker)
        addView(missing)
        addView(randomSwitch)
        addView(TextView(context).apply { setText(R.string.color_random_enabled_help) })
        addView(range)
        addView(customRows)
    }

    init {
        if (restoredSlots != null) {
            restoredSlots.chunked(2).filter { it.size == 2 }.forEach {
                slots.add(SlotRow(it[0].ifBlank { null }, it[1]))
            }
        } else {
            initial.slots.forEach { slots.add(SlotRow(it.takeIf { name -> name in originalSlots }, it)) }
        }
        renderSlots()
        fun updateVisibility() {
            slotInput.visibility = if (mode.selectedItemPosition == ColorFieldConfig.Mode.SLOTS.ordinal) {
                View.VISIBLE
            } else View.GONE
        }
        updateVisibility()
        mode.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                updateVisibility()
            }
        }
        fun showRandomSettings() {
            range.visibility = if (randomSwitch.isChecked) View.VISIBLE else View.GONE
            customRows.visibility = if (randomSwitch.isChecked && range.selectedItemPosition == ColorFieldConfig.Range.CUSTOM.ordinal) {
                View.VISIBLE
            } else View.GONE
        }
        showRandomSettings()
        randomSwitch.setOnCheckedChangeListener { _, checked ->
            if (checked && !rangeWasSet) {
                rangeWasSet = true
                range.setSelection(ColorRandom.defaultRange(fieldName()).ordinal)
            }
            showRandomSettings()
        }
        range.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) = showRandomSettings()
        }
        updatePacks(emptyList(), ready = false)
    }

    fun read(): ColorFieldConfig = initial.copy(
        mode = modes.getOrElse(mode.selectedItemPosition) { ColorFieldConfig.Mode.SINGLE },
        slots = slots.map { it.name.trim() },
        snapDefault = snap.isChecked,
        // 기본값을 바꾼 저장만 시각을 새로 적는다 — 그 앞의 창 기억은 이 시각보다 이르므로 버려진다(설계 3-C).
        snapDefaultChangedAt = if (snap.isChecked != initial.snapDefault) System.currentTimeMillis() else initial.snapDefaultChangedAt,
        packs = packs,
        random = initial.random.copy(
            enabled = randomSwitch.isChecked,
            range = ranges.getOrElse(range.selectedItemPosition) { ColorFieldConfig.Range.ALL },
            custom = readBounds() ?: initial.random.custom
        )
    )

    fun validate(): Boolean {
        val config = read()
        if (config.random.enabled && config.random.range == ColorFieldConfig.Range.CUSTOM && readBounds() == null) {
            customEditors.first().error = context.getString(R.string.color_invalid_range)
            customEditors.first().requestFocus()
            return false
        }
        if (config.mode != ColorFieldConfig.Mode.SLOTS) return true
        val error = when {
            config.slots.isEmpty() || config.slots.any(String::isBlank) -> R.string.color_settings_slots_required
            config.slots.any { !ColorFieldConfig.isValidSlot(it) } -> R.string.color_settings_slots_punctuation
            config.slots.distinct().size != config.slots.size -> R.string.color_settings_slots_duplicate
            else -> null
        }
        slotError.text = error?.let { context.getString(it) }.orEmpty()
        slotError.visibility = if (error == null) View.GONE else View.VISIBLE
        return error == null
    }

    fun slotState(): ArrayList<String> = ArrayList(slots.flatMap { listOf(it.original.orEmpty(), it.name) })

    /**
     * 지금 쓰는 값의 모양에서 고른 방식을 미리 골라 둔다([com.novelcharacter.app.util.color.ColorModeSuggestion]).
     * 칸 방식이면 칸이 비어 있을 때만 쓰인 이름으로 채운다 — 사용자가 적어 둔 칸을 덮지 않는다.
     */
    fun applySuggestion(suggested: ColorFieldConfig.Mode, slotNames: List<String>, note: String) {
        mode.setSelection(suggested.ordinal)
        if (suggested == ColorFieldConfig.Mode.SLOTS && slots.all { it.name.isBlank() }) {
            slots.clear()
            slotNames.forEach { slots.add(SlotRow(null, it)) }
            renderSlots()
        }
        suggestionNote.text = note
        suggestionNote.visibility = View.VISIBLE
    }

    fun slotEdits(): com.novelcharacter.app.util.color.ColorSlotEdits {
        val remaining = slots.mapNotNull { it.original }.toSet()
        val renames = slots.mapNotNull { row ->
            val original = row.original ?: return@mapNotNull null
            val next = row.name.trim()
            if (next == original) null else original to next
        }.toMap()
        return com.novelcharacter.app.util.color.ColorSlotEdits(renames, originalSlots.toSet() - remaining)
    }

    private fun renderSlots() {
        slotRows.removeAllViews()
        slotError.visibility = View.GONE
        for ((index, slot) in slots.withIndex()) {
            val line = LinearLayout(context)
            val input = TextInputEditText(context).apply {
                hint = context.getString(R.string.color_settings_slot_names)
                setSingleLine(true)
                setText(slot.name)
                addTextChangedListener(object : android.text.TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { slot.name = s.toString() }
                    override fun afterTextChanged(s: android.text.Editable?) = Unit
                })
            }
            line.gravity = android.view.Gravity.CENTER_VERTICAL
            // 끌기 손잡이·지우기는 앱의 다른 목록과 같은 **아이콘**이다(`item_ai_provider.xml`의
            // 손잡이 모양). 종전의 테두리 단추 `≡`·`×`는 칸 이름보다 눈에 띄었다.
            line.addView(iconButton(R.drawable.ic_drag_handle) { chooseSlotPosition(index) }.apply {
                isEnabled = slots.size > 1
                alpha = if (slots.size > 1) 1f else 0.38f
                contentDescription = context.getString(R.string.color_slot_reorder, slot.name)
                setOnLongClickListener { handle -> handle.startDragAndDrop(null, View.DragShadowBuilder(line), slot, 0) }
            })
            line.addView(input, LinearLayout.LayoutParams(0, -2, 1f))
            line.addView(iconButton(R.drawable.ic_close) {
                slots.removeAt(index)
                renderSlots()
            }.apply { contentDescription = context.getString(R.string.color_slot_remove) })
            slotRows.addView(line)
        }
    }

    private fun chooseSlotPosition(index: Int) {
        val options = listOf(index - 1 to R.string.color_slot_up, index + 1 to R.string.color_slot_down)
            .filter { it.first in slots.indices }
        if (options.isEmpty()) return
        val title = context.getString(R.string.color_slot_reorder, slots[index].name)
        MaterialAlertDialogBuilder(context).setTitle(title)
            .setItems(options.map { context.getString(it.second) }.toTypedArray()) { _, selected ->
                moveSlot(index, options[selected].first)
            }.show()
    }

    private fun handleSlotDrag(event: DragEvent): Boolean {
        val slot = event.localState as? SlotRow ?: return false
        val from = slots.indexOfFirst { it === slot }
        if (from < 0) return false
        if (event.action == DragEvent.ACTION_DROP) {
            val bounds = Rect()
            val target = slots.indices.firstOrNull {
                slotRows.getChildAt(it).getHitRect(bounds)
                event.y.toInt() in bounds.top until bounds.bottom
            } ?: return false
            moveSlot(from, target)
        }
        return true
    }

    private fun moveSlot(from: Int, target: Int) {
        if (from == target) return
        slots.add(target, slots.removeAt(from))
        renderSlots()
    }

    private fun chooseSlotPreset() {
        val keys = listOf(R.string.color_slots_eyes, R.string.color_slots_hair, R.string.color_slots_clothes)
        MaterialAlertDialogBuilder(context).setTitle(R.string.color_slot_presets)
            .setItems(keys.map { context.getString(it) }.toTypedArray()) { _, i ->
                val names = context.resources.getStringArray(listOf(
                    R.array.color_slots_eyes_names, R.array.color_slots_hair_names, R.array.color_slots_clothes_names
                )[i])
                for (name in names) if (slots.none { it.name.trim() == name }) slots.add(SlotRow(null, name))
                renderSlots()
            }.show()
    }

    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).toInt()

    private fun selectableBackground(): Int {
        val out = android.util.TypedValue()
        context.theme.resolveAttribute(android.R.attr.selectableItemBackground, out, true)
        return out.resourceId
    }

    /** 48dp 터치 자리의 아이콘 단추 — 목록의 손잡이·지우기 자리. */
    private fun iconButton(icon: Int, action: () -> Unit) = android.widget.ImageButton(context).apply {
        setImageResource(icon)
        val out = android.util.TypedValue()
        context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, out, true)
        setBackgroundResource(out.resourceId)
        val tint = android.util.TypedValue()
        context.theme.resolveAttribute(com.google.android.material.R.attr.colorOnSurfaceVariant, tint, true)
        imageTintList = android.content.res.ColorStateList.valueOf(tint.data)
        minimumWidth = dp(48)
        minimumHeight = dp(48)
        setOnClickListener { action() }
    }

    private fun slotButton(label: String, action: () -> Unit) =
        MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = label
            minimumWidth = 0
            minWidth = 0
            setOnClickListener { action() }
        }

    private fun readBounds(): ColorFieldConfig.Bounds? {
        val values = customEditors.map { it.text?.toString()?.replace(',', '.')?.toDoubleOrNull() ?: return null }
        if (values[0] !in 0.0..1.0 || values[1] !in values[0]..1.0 ||
            values[2] !in 0.0..0.4 || values[3] !in values[2]..0.4 ||
            values[4] !in 0.0..360.0 || values[5] !in 0.0..360.0
        ) return null
        return ColorFieldConfig.Bounds(values[0], values[1], values[2], values[3], values[4], values[5])
    }

    fun updatePacks(available: List<ColorPack>, ready: Boolean = true) {
        availablePacks = available
        packPicker.isEnabled = ready && available.isNotEmpty()
        val current = packs
        packPicker.text = if (current == null) context.getString(R.string.color_packs_default)
            else context.getString(R.string.color_packs_count, available.count { it.id in current })
        val unavailable = if (ready && current != null) current.count { id -> available.none { it.id == id } } else 0
        missing.visibility = if (unavailable == 0) View.GONE else View.VISIBLE
        missing.text = context.getString(R.string.color_packs_missing, unavailable)
    }

    private fun openPacks() {
        val previous = packs
        val known = availablePacks
        val selected = BooleanArray(known.size) { i ->
            if (previous == null) !known[i].id.startsWith("imported-") else known[i].id in previous
        }
        val absent = previous.orEmpty().filter { id -> known.none { it.id == id } }
        MaterialAlertDialogBuilder(context).setTitle(R.string.color_match_packs)
            .setMultiChoiceItems(known.map { it.name }.toTypedArray(), selected) { _, i, isChecked -> selected[i] = isChecked }
            .setNeutralButton(R.string.color_packs_default) { _, _ ->
                packs = null
                updatePacks(known)
            }
            .setPositiveButton(R.string.confirm) { _, _ ->
                packs = known.filterIndexed { i, _ -> selected[i] }.map { it.id } + absent
                updatePacks(known)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }
}
