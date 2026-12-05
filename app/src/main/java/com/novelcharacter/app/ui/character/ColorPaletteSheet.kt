package com.novelcharacter.app.ui.character

import android.app.Dialog
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.os.bundleOf
import androidx.core.view.doOnLayout
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.novelcharacter.app.NovelCharacterApp
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.ColorFieldConfig
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.util.cappedScrollView
import com.novelcharacter.app.util.color.ColorHarmony
import com.novelcharacter.app.util.color.ColorNames
import com.novelcharacter.app.util.color.ColorPalette
import com.novelcharacter.app.util.color.ColorPickerState
import com.novelcharacter.app.util.color.ColorRandom
import com.novelcharacter.app.util.color.ColorSpace
import com.novelcharacter.app.util.color.ColorValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt
import kotlin.random.Random
import com.novelcharacter.app.ui.common.filterChip

class ColorPaletteSheet : BottomSheetDialogFragment() {
    /**
     * 배색의 한 칸. [word]가 있으면 말로 적힌 칸이다 — 적용하면 값은 그대로, 이 캐릭터의 색이 붙는다(결정 ②).
     * [owned]는 그 말에 이미 붙은 주인의 색. [repeat]는 같은 (필드, 칸, 말)이 몇 번 나오는지(하나로 묶었다, 6-5).
     */
    private data class Target(
        val fieldId: Long, val index: Int, val label: String, val state: ColorPickerState,
        val slotKey: String = "", val word: String? = null, val owned: Int? = null, val repeat: Int = 1
    ) {
        val key = fieldId.toString() + "/" + index
        val raw get() = state.current(index)
        /** 지금 보이는 색 — 코드, 아니면 주인의 색. */
        val current: Int? get() = ColorValue.exactRgb(raw) ?: owned
    }

    private val locks = linkedSetOf<String>()
    private var lockOverrides = Bundle()
    private val ranges = linkedMapOf<String, ColorFieldConfig.Range>()
    private var relationIndex = 0
    private var drawSeed = Random.nextInt()
    private var generation: Job? = null
    private var nameResolvers: Map<Long, (String) -> Int?> = emptyMap()

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val args = requireArguments()
        val context = requireContext()
        val app = context.applicationContext as NovelCharacterApp
        val controls = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val output = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val refresh = MaterialButton(context).apply { setText(R.string.color_draw_again) }
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (16 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(TextView(context).apply {
                    val group = args.getString("title").orEmpty()
                    text = if (group.isBlank()) getString(R.string.color_palette_title)
                        else getString(R.string.color_palette_group_title, group)
                    textSize = 18f
                }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                    setText(R.string.close)
                    setOnClickListener { dismiss() }
                })
            })
            addView(controls)
            addView(output)
            addView(refresh)
        }
        val settings = args.getBundle("fields") ?: Bundle()
        val ordered = args.getLongArray("ordered") ?: longArrayOf()
        val ownerMode = args.getBoolean("owner")
        val targets = ordered.flatMap { id ->
            val data = settings.getBundle(id.toString()) ?: return@flatMap emptyList()
            val config = ColorFieldConfig.fromConfig(data.getString("config").orEmpty())
            val state = ColorPickerState.restore(data.getString("editor_snapshot"), config)
                ?.takeIf { it.apply().raw == data.getString("raw").orEmpty() }
                ?: ColorPickerState(data.getString("raw").orEmpty(), config)
            val name = data.getString("name").orEmpty()
            val indices = when (config.mode) {
                ColorFieldConfig.Mode.SINGLE -> listOf(0)
                ColorFieldConfig.Mode.LIST -> if (state.targets.size == 1) listOf(0) else state.targets.indices.toList().dropLast(1)
                ColorFieldConfig.Mode.SLOTS -> config.slots.indices.toList()
            }
            val owned = if (ownerMode) ColorPickerSheet.decodeOwnerRows(data.getString("owner_rows")) else emptyMap()
            val made = indices.map { index ->
                val title = state.targets[index].slot?.let { name + " · " + it }
                    ?: if (config.mode != ColorFieldConfig.Mode.LIST) name else name + " " + (index + 1)
                val raw = state.current(index).trim()
                val word = raw.takeIf { ownerMode && it.isNotEmpty() && ColorValue.exactRgb(it) == null }
                val slotKey = com.novelcharacter.app.util.color.OwnerColorEdits.slotKey(config.mode, state.targets[index].slot)
                val wordKey = word?.let(com.novelcharacter.app.data.model.ColorOverrideKeys::wordKey)
                Target(id, index, title, state, slotKey, word, wordKey?.let { owned[slotKey to it] })
            }
            // 같은 말이 여러 번 나오면 한 칸으로 — 짝은 (필드, 칸, 말)마다 하나라 따로 바꿀 수 없다(설계 6-5).
            val groups = made.groupBy { target ->
                target.word?.let { Triple(target.slotKey, com.novelcharacter.app.data.model.ColorOverrideKeys.wordKey(it), "") }
                    ?: Triple(target.key, "", "code")
            }
            groups.values.map { same ->
                val first = same.first()
                if (same.size == 1) first
                else first.copy(label = first.word.orEmpty() + " ×" + same.size, repeat = same.size)
            }
        }
        locks.clear()
        ranges.clear()
        lockOverrides = Bundle(savedInstanceState?.getBundle("lock_overrides") ?: args.getBundle("lock_overrides") ?: Bundle())
        for (target in targets) {
            // 코드 칸과, 이미 이 캐릭터의 색이 붙은 말은 기본으로 잠근다(설계 6-5).
            if (lockOverrides.getBoolean(target.key, target.current != null)) locks.add(target.key)
        }
        savedInstanceState?.getBundle("ranges")?.let { saved ->
            for (key in saved.keySet()) {
                ColorFieldConfig.Range.entries.firstOrNull { it.name == saved.getString(key) }?.let { ranges[key] = it }
            }
        }
        relationIndex = savedInstanceState?.getInt("relation") ?: 0
        drawSeed = savedInstanceState?.getInt("seed") ?: drawSeed

        val relationNames = listOf(getString(R.string.color_palette_auto)) + ColorHarmony.Relation.entries.map { it.label } +
            getString(R.string.color_palette_free)
        val lockSwitches = linkedMapOf<String, MaterialSwitch>()
        for (target in targets) {
            controls.addView(MaterialSwitch(context).apply {
                lockSwitches[target.key] = this
                val shown = target.raw.ifBlank { getString(R.string.color_current_empty) } +
                    (if (target.owned != null) " · " + getString(R.string.color_owner_tag) else "")
                text = getString(R.string.color_palette_lock, target.label, shown)
                isChecked = target.key in locks
                val icon = ColorSwatchDrawable.of(context, target.owned?.let { ColorValue.Exact(target.raw, it) } ?: ColorValue.parse(target.raw))
                    ?.apply { setBounds(0, 0, dp(18), dp(18)) }
                setCompoundDrawablesRelative(icon, null, null, null)
                compoundDrawablePadding = dp(8)
                minHeight = dp(48)
                setOnCheckedChangeListener { _, checked ->
                    if (checked) locks.add(target.key) else locks.remove(target.key)
                    lockOverrides.putBoolean(target.key, checked)
                    parentFragmentManager.setFragmentResult(lockResultKey(args.getString("key").orEmpty()), Bundle(lockOverrides))
                    drawAgain()
                }
            })
        }
        controls.addView(TextView(context).apply { setText(R.string.color_palette_relation) })
        val selector = ChipGroup(context).apply {
            isSingleLine = true
            isSingleSelection = true
            isSelectionRequired = true
            for (name in relationNames) addView(filterChip(context).apply {
                id = android.view.View.generateViewId()
                text = name
                isCheckable = true
                setEnsureMinTouchTargetSize(true)
            })
            check(getChildAt(relationIndex.coerceIn(relationNames.indices)).id)
        }
        // scroll-cap-exempt: 배색 관계 선택 칩 한 줄을 가로로 스크롤한다.
        controls.addView(HorizontalScrollView(context).apply { addView(selector) })
        if (targets.any { it.word != null }) controls.addView(TextView(context).apply {
            setText(R.string.color_palette_owner_note)
            textSize = 12f
        })
        refresh.setOnClickListener { drawAgain() }
        val byKey = targets.associateBy { it.key }
        var candidateCache: Map<String, List<ColorRandom.Candidate>> = emptyMap()
        var cachedRanges: Map<String, ColorFieldConfig.Range>? = null
        redraw = {
            generation?.cancel()
            output.removeAllViews()
            if (targets.all { it.key in locks }) {
                refresh.isEnabled = false
                output.addView(TextView(context).apply { setText(R.string.color_palette_all_locked) })
            } else {
                refresh.isEnabled = false
                generation = lifecycleScope.launch {
                    val overrides = ranges.toMap()
                    val locked = locks.toSet()
                    val mode = relationIndex
                    val seed = drawSeed
                    val catalog = withContext(Dispatchers.IO) { app.colorPackRepository.dictionary }
                    val pools = if (cachedRanges == overrides) candidateCache else withContext(Dispatchers.IO) {
                        val fieldData = targets.distinctBy { it.fieldId }.associate { target ->
                            val configuration = target.state.config
                            val library = app.fieldValueLibraryRepository.entriesForField(target.fieldId)
                            val colors = catalog.colors(app.colorPackRepository.eligibleIds(configuration.packs)).distinct().toList()
                            target.fieldId to (colors to library)
                        }
                        targets.associate { target ->
                            val (colors, entries) = fieldData.getValue(target.fieldId)
                            val ownNames = ColorNames.owned(entries)
                            val approximate = ColorValue.parse(target.raw) { name ->
                                ownNames[ColorNames.key(name)] ?: catalog.named(name)?.entry?.rgb
                            } as? ColorValue.Approximate
                            val settings = target.state.config.random
                            val range = overrides[target.key] ?: settings.range
                            target.key to ColorRandom.candidates(
                                colors.asSequence(), entries.asSequence().filterNot { it.isHidden }.mapNotNull { ColorValue.exactRgb(it.value) },
                                settings.copy(range = range), approximate?.family
                            )
                        }
                    }
                    candidateCache = pools
                    cachedRanges = overrides
                    val slots = targets.map { target ->
                        ColorPalette.Slot(target.key, target.key in locked, target.current, pools.getValue(target.key))
                    }
                    val relation = ColorHarmony.Relation.entries.getOrNull(mode - 1)
                    val result = withContext(Dispatchers.Default) {
                        ColorPalette.recommend(slots, relation, automatic = mode == 0, random = Random(seed))
                    }
                    val neutral = slots.filter { slot ->
                        if (slot.locked) slot.current?.let { !ColorHarmony.isChromatic(ColorSpace.toLch(it)) } == true
                        else slot.pool.isNotEmpty() && slot.pool.none { ColorHarmony.isChromatic(it.lch) }
                    }.map { byKey.getValue(it.key).label }
                    // 짝이 없을 때는 아래 안내가 무채색 칸까지 함께 말한다 — 같은 말을 두 번 하지 않는다.
                    val noPair = result.emptyReason == ColorPalette.EmptyReason.NO_PAIR
                    if (mode <= ColorHarmony.Relation.entries.size && neutral.isNotEmpty() && !noPair) {
                        output.addView(TextView(context).apply {
                            text = getString(R.string.color_palette_neutral_lock, neutral.joinToString(" · "))
                        })
                    }
                    for (slot in slots.filter { !it.locked && it.pool.isEmpty() }) {
                        val target = byKey.getValue(slot.key)
                        val activeRange = overrides[slot.key] ?: target.state.config.random.range
                        val explanation = listOf(target.raw, colorRangeLabel(context, activeRange)).filter(String::isNotBlank).joinToString(" · ")
                        output.addView(TextView(context).apply {
                            text = getString(R.string.color_palette_skip_slot, target.label, explanation)
                        })
                        output.addView(MaterialButton(context).apply {
                            setText(R.string.color_change_range)
                            setOnClickListener {
                                val allowed = ColorFieldConfig.Range.entries
                                val current = ranges[slot.key] ?: target.state.config.random.range
                                MaterialAlertDialogBuilder(context).setTitle(target.label)
                                    .setSingleChoiceItems(allowed.map { colorRangeLabel(context, it) }.toTypedArray(), current.ordinal) { dialog, index ->
                                        ranges[slot.key] = allowed[index]
                                        dialog.dismiss()
                                        drawAgain()
                                    }.setNegativeButton(R.string.cancel, null).show()
                            }
                        })
                    }
                    when (result.emptyReason) {
                        ColorPalette.EmptyReason.NO_PAIR -> {
                            output.addView(TextView(context).apply {
                                // 이유(무채색 칸 · 남은 색)와 방법을 함께 말한다(설계 3-F '짝이 없으면').
                                val label = relation?.label.orEmpty()
                                val participants = slots.filter { slot ->
                                    if (slot.locked) slot.current?.let { ColorHarmony.isChromatic(ColorSpace.toLch(it)) } == true
                                    else slot.pool.any { ColorHarmony.isChromatic(it.lch) }
                                }.map { byKey.getValue(it.key).label }
                                text = listOfNotNull(
                                    getString(R.string.color_palette_no_pair, label),
                                    neutral.takeIf { it.isNotEmpty() }?.let {
                                        getString(R.string.color_palette_no_pair_neutral, it.joinToString(" · "))
                                    },
                                    participants.singleOrNull()?.let { getString(R.string.color_palette_no_pair_single, it) }
                                        ?: getString(R.string.color_palette_no_pair_none).takeIf { participants.isEmpty() },
                                    getString(R.string.color_palette_no_pair_hint, label)
                                ).joinToString(" ")
                            })
                            output.addView(MaterialButton(context).apply {
                                setText(R.string.color_palette_auto_fallback)
                                setOnClickListener { selector.check(selector.getChildAt(0).id) }
                            })
                        }
                        ColorPalette.EmptyReason.NO_CANDIDATES ->
                            output.addView(TextView(context).apply { setText(R.string.color_palette_no_candidates) })
                        ColorPalette.EmptyReason.NO_CHANGES ->
                            output.addView(TextView(context).apply { setText(R.string.color_palette_no_changes) })
                        else -> Unit
                    }
                    refresh.isEnabled = result.options.isNotEmpty()
                    output.doOnLayout { view ->
                      if (drawSeed != seed) return@doOnLayout
                      val innerWidth = (view.width - dp(24)).coerceAtLeast(dp(52))
                      val columns = ((innerWidth + dp(10)) / dp(62)).coerceAtLeast(1)
                      val cellWidth = (innerWidth - dp(10) * (columns - 1)) / columns
                      for (option in result.options) {
                        val heading = option.relation?.let { chosen ->
                            val anchor = byKey.getValue(requireNotNull(option.baseKey)).label
                            val limited = option.choices.count { it.status == ColorPalette.ResultStatus.LIMITED }
                            val matched = option.choices.count { it.status == ColorPalette.ResultStatus.MATCH }
                            val title = getString(R.string.color_palette_based_on, chosen.label, anchor)
                            title + when {
                                limited == 0 -> ""
                                matched == 0 -> " · " + getString(R.string.color_palette_not_met)
                                else -> " · " + getString(R.string.color_palette_partial)
                            }
                        } ?: getString(if (mode == 0) R.string.color_palette_auto_free else R.string.color_palette_free)
                        val card = MaterialCardView(context).apply {
                            isClickable = true
                            isFocusable = true
                            setOnClickListener { applyOption(option, byKey, args.getString("key").orEmpty()) }
                        }
                        val contents = LinearLayout(context).apply {
                            orientation = LinearLayout.VERTICAL
                            setPadding(dp(12), dp(12), dp(12), dp(12))
                            addView(TextView(context).apply { text = heading; textSize = 16f })
                        }
                        for (row in option.choices.chunked(columns)) {
                            contents.addView(LinearLayout(context).apply {
                                for ((index, choice) in row.withIndex()) {
                                    val target = byKey.getValue(choice.key)
                                    val noCandidates = choice.key !in locked && pools.getValue(choice.key).isEmpty()
                                    addView(paletteCell(choice, option.relation, target, choice.key in locked, noCandidates),
                                        LinearLayout.LayoutParams(cellWidth, -2).apply { marginStart = if (index == 0) 0 else dp(10) })
                                }
                            })
                        }
                        val changes = option.choices.mapNotNull { choice ->
                            val rgb = choice.rgb?.takeIf { choice.replace } ?: return@mapNotNull null
                            val target = byKey.getValue(choice.key)
                            val name = catalog.entry(rgb)?.entry?.name ?: ColorValue.format(rgb)
                            target.label + " " + name
                        }
                        if (changes.isNotEmpty()) contents.addView(TextView(context).apply {
                            text = changes.joinToString(" · ")
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                            textSize = 12f
                        })
                        card.addView(contents)
                        output.addView(card, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
                      }
                    }
                }
            }
        }
        selector.setOnCheckedStateChangeListener { group, checked ->
            val position = group.indexOfChild(group.findViewById(checked.firstOrNull() ?: return@setOnCheckedStateChangeListener))
            if (position >= 0 && position != relationIndex) {
                relationIndex = position
                drawAgain()
            }
        }
        lifecycleScope.launch {
            nameResolvers = withContext(Dispatchers.IO) {
                val dictionary = runCatching { app.colorPackRepository.dictionary }.getOrNull()
                val entries = app.fieldValueLibraryRepository.entriesForFields(targets.mapTo(hashSetOf()) { it.fieldId })
                targets.distinctBy { it.fieldId }.associate {
                    it.fieldId to ColorNames.resolver(entries[it.fieldId].orEmpty(), dictionary)
                }
            }
            for (target in targets) {
                val color = target.owned?.let { ColorValue.Exact(target.raw, it) }
                    ?: ColorValue.parse(target.raw, nameResolvers[target.fieldId] ?: { null })
                val icon = ColorSwatchDrawable.of(context, color)?.apply { setBounds(0, 0, dp(18), dp(18)) }
                lockSwitches[target.key]?.setCompoundDrawablesRelative(icon, null, null, null)
            }
            redraw?.invoke()
        }
        return BottomSheetDialog(context, theme).apply {
            setContentView(cappedScrollView(context).apply { addView(content) })
            setOnShowListener { behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED }
        }
    }

    private var redraw: (() -> Unit)? = null

    private fun drawAgain() {
        drawSeed = Random.nextInt()
        redraw?.invoke()
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

    private fun paletteCell(
        choice: ColorPalette.Choice, relation: ColorHarmony.Relation?, target: Target, locked: Boolean, noCandidates: Boolean
    ): LinearLayout {
        val context = requireContext()
        val rgb = choice.rgb
        val code = rgb?.let(ColorValue::format) ?: target.raw
        val color = rgb?.let { ColorValue.Exact(code, it) } ?: target.owned?.let { ColorValue.Exact(target.raw, it) }
            ?: ColorValue.parse(target.raw, nameResolvers[target.fieldId] ?: { null })
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(8), 0, dp(8))
            addView(TextView(context).apply {
                gravity = Gravity.CENTER
                if (locked) text = "🔒"
                contentDescription = code
                val shape = ColorSwatchDrawable.of(context, color) ?: android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = dp(6).toFloat()
                    setColor(android.graphics.Color.TRANSPARENT)
                    setStroke(dp(1), context.getColor(R.color.outline))
                }
                if (choice.replace) {
                    val primary = com.google.android.material.color.MaterialColors.getColor(this,
                        com.google.android.material.R.attr.colorPrimary, context.getColor(R.color.outline))
                    shape.setStroke(dp(3), primary)
                }
                background = shape
            }, LinearLayout.LayoutParams(dp(28), dp(28)))
            addView(TextView(context).apply {
                text = target.label
                textSize = 12f
                gravity = Gravity.CENTER
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            })
            val status = if (noCandidates) getString(R.string.color_palette_slot_no_candidates) else when (choice.status) {
                ColorPalette.ResultStatus.BASE -> getString(R.string.color_palette_base)
                ColorPalette.ResultStatus.MATCH -> "✓ " + relation?.label.orEmpty()
                ColorPalette.ResultStatus.LIMITED -> getString(R.string.color_palette_limited)
                ColorPalette.ResultStatus.OUTSIDE -> getString(R.string.color_palette_outside)
                ColorPalette.ResultStatus.UNCHANGED, ColorPalette.ResultStatus.FREE -> ""
            }
            if (status.isNotBlank()) addView(TextView(context).apply {
                text = status
                textSize = 11f
                gravity = Gravity.CENTER
                if (noCandidates || choice.status == ColorPalette.ResultStatus.LIMITED) setTextColor(context.getColor(R.color.error))
            })
        }
    }

    private fun applyOption(option: ColorPalette.Option, byKey: Map<String, Target>, key: String) {
        val changed = linkedMapOf<Long, ColorPickerState>()
        val owned = linkedMapOf<Long, ArrayList<String>>()
        for (choice in option.choices) {
            val rgb = choice.rgb?.takeIf { choice.replace } ?: continue
            val target = byKey.getValue(choice.key)
            val code = ColorValue.format(rgb)
            val word = target.word
            if (word != null) {
                // 말은 그대로 두고 이 캐릭터의 색으로 붙인다(결정 ②).
                owned.getOrPut(target.fieldId) { arrayListOf() }.add(ColorPickerSheet.encodeOwnerLine(target.slotKey, word, code))
                continue
            }
            target.state.select(target.index, code, ColorValue.Exact(code, rgb))
            changed[target.fieldId] = target.state
        }
        val data = Bundle().apply {
            if (owned.isNotEmpty()) putBundle(RESULT_OWNER, Bundle().apply {
                owned.forEach { (id, lines) -> putStringArrayList(id.toString(), lines) }
            })
            changed.forEach { (id, state) -> putString(id.toString(), state.apply().raw) }
            putBundle(RESULT_EDITORS, Bundle().apply {
                changed.forEach { (id, state) -> putString(id.toString(), state.snapshot()) }
            })
        }
        parentFragmentManager.setFragmentResult(key, data)
        dismiss()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBundle("lock_overrides", Bundle(lockOverrides))
        outState.putInt("relation", relationIndex)
        outState.putInt("seed", drawSeed)
        outState.putBundle("ranges", Bundle().apply { ranges.forEach { (key, range) -> putString(key, range.name) } })
    }

    companion object {
        const val RESULT_EDITORS = "editor_snapshots"
        /** 필드 id → 짝 줄 목록([ColorPickerSheet.encodeOwnerLine]). 말로 적힌 칸에 적용한 색. */
        const val RESULT_OWNER = "owner_colors"
        fun lockResultKey(key: String) = key + "_locks"

        fun open(
            manager: FragmentManager, key: String, title: String, fields: List<FieldDefinition>,
            lockOverrides: Bundle?, read: (FieldDefinition) -> String,
            editorSnapshot: (FieldDefinition) -> String? = { null },
            ownerRows: ((FieldDefinition) -> List<com.novelcharacter.app.data.model.ColorOverrideRow>)? = null
        ) {
            if (manager.isStateSaved || manager.findFragmentByTag(key) != null) return
            ColorPaletteSheet().apply {
                arguments = bundleOf("title" to title, "key" to key, "ordered" to fields.map { it.id }.toLongArray(),
                    "lock_overrides" to lockOverrides, "owner" to (ownerRows != null),
                    "fields" to Bundle().apply {
                        fields.forEach { field -> putBundle(field.id.toString(),
                            bundleOf("name" to field.name, "raw" to read(field), "config" to field.config, "editor_snapshot" to editorSnapshot(field),
                                "owner_rows" to ownerRows?.invoke(field)?.let(ColorPickerSheet::encodeOwnerRows))) }
                    })
            }.show(manager, key)
        }
    }
}
