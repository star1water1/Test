package com.novelcharacter.app.ui.character

import android.content.Context
import android.graphics.Rect
import android.text.InputType
import android.view.DragEvent
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.ColorFieldConfig
import com.novelcharacter.app.data.model.ColorFieldConfig.Mode
import com.novelcharacter.app.data.model.FieldValueEntry
import com.novelcharacter.app.util.color.ColorDictionary
import com.novelcharacter.app.util.color.ColorNames
import com.novelcharacter.app.util.color.ColorPickerState
import com.novelcharacter.app.util.color.ColorValue
import kotlin.math.roundToInt

internal class ColorFieldInput(
    context: Context,
    private val title: String,
    private val config: ColorFieldConfig,
    private val openPicker: (Int) -> Unit,
    private val onValue: (changedByUser: Boolean) -> Unit
) : LinearLayout(context) {
    private data class Editor(val layout: TextInputLayout, val input: TextInputEditText)
    private data class DraggedChip(val owner: ColorFieldInput, val index: Int)

    private val editors = ArrayList<Editor>()
    private val chips = ChipGroup(context)
    private val unassigned = ChipGroup(context)
    private val actions = LinearLayout(context).apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL }
    private var writing = false
    private var catalog: ColorDictionary? = null
    private var ownedNames = emptyMap<String, Int>()
    private var colorLabels = emptyMap<Int, String>()
    private var draftNames = emptyMap<String, String>()
    private val catalogLabels = HashMap<Int, String>()
    /** 이 캐릭터의 이 필드 짝(저장된 것 + 저장 전 편집) — 견본은 주인의 색을 먼저 본다(설계 6-1·6-2). */
    private var ownerRows = emptyList<com.novelcharacter.app.data.model.ColorOverrideRow>()
    private var resolution = com.novelcharacter.app.util.color.ColorResolution.withoutOwner(config.mode) { null }

    private var editState = ColorPickerState("", config)

    var raw: String = ""
        private set

    init {
        orientation = VERTICAL
        isFocusableInTouchMode = true
        when (config.mode) {
            Mode.SINGLE -> addEditorRow(title, 0, last = true)
            Mode.LIST -> {
                addView(TextView(context).apply { text = title })
                addView(chips)
                addView(actions)
                chips.setOnDragListener { _, event -> handleListDrag(event) }
            }
            Mode.SLOTS -> {
                addView(TextView(context).apply { text = title })
                for ((index, name) in config.slots.withIndex()) addEditorRow(name, index, index == config.slots.lastIndex)
                addView(unassigned)
                if (config.slots.isEmpty()) addView(actions)
            }
        }
        render()
    }

    fun addActions(views: List<View>) { views.forEach(actions::addView) }

    fun setValue(value: String, changedByUser: Boolean = false) {
        if (raw == value) return
        raw = value
        editState = ColorPickerState(value, config)
        render()
        onValue(changedByUser)
    }

    fun currentState(): ColorPickerState = if (config.mode == Mode.SLOTS) editState else ColorPickerState(raw, config)

    fun editorSnapshot(): String? = if (config.mode == Mode.SLOTS && editState.drafts.isNotEmpty()) editState.snapshot() else null

    fun restoreEditorSnapshot(encoded: String?) {
        val restored = ColorPickerState.restore(encoded, config) ?: return
        if (restored.apply().raw != raw) return
        editState = restored
        render()
        onValue(false)
    }

    fun setPresentation(dictionary: ColorDictionary?, entries: List<FieldValueEntry>) {
        catalog = dictionary
        ownedNames = ColorNames.owned(entries)
        colorLabels = buildMap {
            for (entry in entries) {
                val rgb = ColorValue.exactRgb(entry.value) ?: continue
                if (entry.displayLabel.isNotBlank()) putIfAbsent(rgb, entry.displayLabel)
            }
        }
        catalogLabels.clear()
        rebuildResolution()
        render()
    }

    fun setOwnerRows(rows: List<com.novelcharacter.app.data.model.ColorOverrideRow>) {
        if (rows == ownerRows) return
        ownerRows = rows
        rebuildResolution()
        render()
    }

    private fun rebuildResolution() {
        resolution = com.novelcharacter.app.util.color.ColorResolution.of(config.mode, ownerRows) { name ->
            ownedNames[ColorNames.key(name)] ?: catalog?.named(name)?.entry?.rgb
        }
    }

    fun setDraftNames(names: Map<String, String>) {
        draftNames = names
        render()
    }

    fun firstEmptySlot(): Int? = config.slots.indices
        .indexOfFirst { editState.current(it).isBlank() }.takeIf { it >= 0 }

    fun focusTarget(): View = editors.firstOrNull()?.input ?: chips.getChildAt(0) ?: unassigned.getChildAt(0) ?: this

    private fun addEditorRow(label: String, index: Int, last: Boolean) {
        val input = TextInputEditText(context).apply {
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        val layout = TextInputLayout(context).apply {
            hint = label
            addView(input)
            setStartIconOnClickListener { openPicker(index) }
            startIconMinSize = dp(48)
        }
        editors.add(Editor(layout, input))
        val row = LinearLayout(context).apply {
            gravity = Gravity.TOP
            addView(layout, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            if (last) addView(actions)
        }
        addView(row)
        input.doAfterTextChanged { text ->
            if (writing) return@doAfterTextChanged
            val value = text?.toString().orEmpty()
            raw = if (config.mode == Mode.SINGLE) value else {
                editState.type(index, value)
                editState.apply().raw
            }
            present(editors[index], value, slotOf(index))
            if (config.mode == Mode.SLOTS) renderUnassigned()
            onValue(true)
        }
    }

    private fun render() {
        writing = true
        try {
            if (config.mode == Mode.LIST) renderList() else {
                val state = editState
                for ((index, editor) in editors.withIndex()) {
                    val value = if (config.mode == Mode.SINGLE) raw else state.current(index)
                    if (editor.input.text?.toString() != value) editor.input.setText(value)
                    present(editor, value, slotOf(index))
                }
                if (config.mode == Mode.SLOTS) renderUnassigned()
            }
        } finally {
            writing = false
        }
    }

    /** 칸 방식의 칸 이름 — 다른 방식은 null(짝의 칸은 `""`). */
    private fun slotOf(index: Int): String? =
        if (config.mode == Mode.SLOTS) editState.targets.getOrNull(index)?.slot else null

    private fun present(editor: Editor, raw: String, slot: String?) {
        val resolved = resolution.resolveWithSource(slot, raw)
        val value = resolved.value
        editor.layout.startIconDrawable = ColorSwatchDrawable.selectionIcon(context, value)
        editor.layout.setStartIconTintList(null)
        editor.layout.startIconContentDescription = context.getString(R.string.color_picker_full_spectrum)
        editor.layout.helperText = when {
            resolved.source == com.novelcharacter.app.util.color.ColorResolution.Source.OWNER ->
                ownerHelp(raw, (value as ColorValue.Exact).rgb)
            value is ColorValue.Exact -> nameOf(value).takeUnless { it == ColorValue.format(value.rgb) }
            value is ColorValue.Approximate -> context.getString(R.string.color_input_approximate_help, value.family.label)
            else -> if (raw.isBlank()) context.getString(R.string.color_input_empty_help)
                else context.getString(R.string.color_input_unreadable_help)
        }
    }

    /** '이 캐릭터만의 색 · 기본은 #EBD999' — 기본(공통 기본색·사전)이 없으면 앞 구절만(설계 6-2). */
    private fun ownerHelp(raw: String, rgb: Int): String {
        val base = when (val shared = parse(raw)) {
            is ColorValue.Exact -> ColorValue.format(shared.rgb)
            is ColorValue.Approximate -> ColorValue.format(shared.rgb)
            is ColorValue.Unreadable -> null
        }
        return if (base == null) context.getString(R.string.color_owner_help, ColorValue.format(rgb))
        else context.getString(R.string.color_owner_help_with_base, ColorValue.format(rgb), base)
    }

    private fun parse(raw: String) = ColorValue.parse(raw) { name ->
        ownedNames[ColorNames.key(name)] ?: catalog?.named(name)?.entry?.rgb
    }

    private fun nameOf(value: ColorValue.Exact): String {
        val code = ColorValue.format(value.rgb)
        val own = draftNames[code] ?: colorLabels[value.rgb]
        if (!own.isNullOrBlank()) return own
        return catalogLabels.getOrPut(value.rgb) {
            val entry = catalog?.nearest(value.rgb)?.entry ?: return@getOrPut code
            if (entry.rgb == value.rgb) entry.name else "≈ " + entry.name
        }
    }

    private fun colorChip(value: ColorValue, label: String) = Chip(context).apply {
        text = label
        chipIcon = ColorSwatchDrawable.selectionIcon(context, value)
        chipIconSize = dp(16).toFloat()
        setEnsureMinTouchTargetSize(true)
    }

    private fun renderList() {
        chips.removeAllViews()
        for ((index, token) in ColorValue.parseList(raw, Mode.LIST).withIndex()) {
            val resolved = resolution.resolveWithSource(null, token.raw)
            val value = resolved.value
            val owned = resolved.source == com.novelcharacter.app.util.color.ColorResolution.Source.OWNER
            // 주인의 색도 '정확'이라 출처를 먼저 본다 — 값은 말 그대로 보인다(색 이름으로 바꿔 보이지 않는다).
            val label = if (owned) token.raw + " ●" else if (value is ColorValue.Exact) nameOf(value) else token.raw
            chips.addView(colorChip(value, label).apply {
                isCloseIconVisible = true
                closeIconContentDescription = context.getString(R.string.color_remove_item, label)
                setOnClickListener { openPicker(index) }
                setOnCloseIconClickListener {
                    val tokens = ColorValue.parseList(raw, Mode.LIST).toMutableList()
                    tokens.removeAt(index)
                    setValue(ColorValue.joinList(tokens, Mode.LIST), changedByUser = true)
                }
                setOnLongClickListener { chip -> chip.startDragAndDrop(null, DragShadowBuilder(chip), DraggedChip(this@ColorFieldInput, index), 0) }
            })
        }
        chips.addView(Chip(context).apply {
            setText(R.string.color_input_add_chip)
            setEnsureMinTouchTargetSize(true)
            setOnClickListener { openPicker(chips.childCount - 1) }
        })
    }

    private fun handleListDrag(event: DragEvent): Boolean {
        val dragged = event.localState as? DraggedChip ?: return false
        if (dragged.owner !== this) return false
        if (event.action == DragEvent.ACTION_DROP) {
            val tokens = ColorValue.parseList(raw, Mode.LIST).toMutableList()
            if (dragged.index !in tokens.indices) return false
            val bounds = Rect()
            val destination = tokens.indices.firstOrNull { index ->
                chips.getChildAt(index).getHitRect(bounds)
                bounds.contains(event.x.toInt(), event.y.toInt())
            } ?: tokens.lastIndex
            tokens.add(destination, tokens.removeAt(dragged.index))
            setValue(ColorValue.joinList(tokens, Mode.LIST), changedByUser = true)
        }
        return true
    }

    private fun renderUnassigned() {
        unassigned.removeAllViews()
        val state = editState
        val orphaned = state.targets.withIndex().filter { (index, target) -> index >= config.slots.size && target.originalIndex != null && state.current(index).isNotBlank() }
        if (orphaned.isEmpty()) return
        unassigned.addView(TextView(context).apply {
            text = context.resources.getQuantityString(R.plurals.color_input_unassigned, orphaned.size, orphaned.size)
        })
        for ((index, target) in orphaned) {
            val current = state.current(index)
            val label = target.slot?.let { it + " · " + current } ?: current
            unassigned.addView(colorChip(resolution.resolve(target.slot, current), label).apply {
                setOnClickListener {
                    val choices = state.availableSlotsFor(index)
                    if (choices.isEmpty()) openPicker(index)
                    else MaterialAlertDialogBuilder(context).setTitle(R.string.color_assign_slot)
                        .setItems(choices.map { config.slots[it] }.toTypedArray()) { _, selection ->
                            state.assignSlot(index, choices[selection])
                            raw = state.apply().raw
                            render()
                            onValue(true)
                        }.setNegativeButton(R.string.cancel, null).show()
                }
            })
        }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
}
