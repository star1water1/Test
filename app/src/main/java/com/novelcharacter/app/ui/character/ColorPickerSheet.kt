package com.novelcharacter.app.ui.character

import android.app.Dialog
import android.content.Context
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.core.os.bundleOf
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import com.google.android.material.textfield.TextInputEditText
import com.novelcharacter.app.NovelCharacterApp
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.ColorFieldConfig
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.FieldValueEntry
import com.novelcharacter.app.util.CharacterImageLoader
import com.novelcharacter.app.util.ContrastText
import com.novelcharacter.app.util.color.ColorDictionary
import com.novelcharacter.app.util.color.ColorFamily
import com.novelcharacter.app.util.color.ColorHarmony
import com.novelcharacter.app.util.color.ColorNames
import com.novelcharacter.app.util.color.ColorPickerState
import com.novelcharacter.app.util.color.ColorRandom
import com.novelcharacter.app.util.color.ColorSpace
import com.novelcharacter.app.util.color.ColorValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ColorPickerSheet : BottomSheetDialogFragment() {
    private enum class Tab(val title: Int) {
        FAMILY(R.string.color_family), WHEEL(R.string.color_wheel_tab), MINE(R.string.color_my_values),
        IMAGE(R.string.color_image_tab), RANDOM(R.string.color_random_tab)
    }

    private val app get() = requireContext().applicationContext as NovelCharacterApp
    private lateinit var state: ColorPickerState
    private var initialDrafts = emptyMap<Int, ColorPickerState.Draft>()
    private lateinit var prefs: ColorPickerPrefs
    private lateinit var targets: LinearLayout
    private lateinit var quick: LinearLayout
    private lateinit var tabs: LinearLayout
    private lateinit var body: LinearLayout
    private lateinit var footer: LinearLayout
    private lateinit var search: TextInputEditText
    private lateinit var scroll: ScrollView
    private var catalog: ColorDictionary? = null
    private var library: List<FieldValueEntry> = emptyList()
    private var personalNames: Map<String, Int> = emptyMap()
    private var target = 0
    private var tab = Tab.FAMILY
    private var family = ColorFamily.RED
    private var familyHue: Double? = null
    private var snap = false
    private var reference: String? = null
    private var range: ColorFieldConfig.Range? = null
    private var image = 0
    private val zoom = ArrayList<Int>()
    private var draws: List<Int> = emptyList()
    private var loadFailed = false
    private var renderJob: Job? = null
    private var imageSampleJob: Job? = null
    private var imageSamplePending = false
    private var nearbyJob: Job? = null
    private var searchJob: Job? = null

    // ── 주인의 색(설계 color_owner_override 6-1) — 폼에서 열 때만 ──
    private lateinit var scopeRow: LinearLayout
    /** 저장된 짝 + 폼의 저장 전 편집: (칸, 말 키) → 색. */
    private var ownerStored: Map<Pair<String, String>, Int> = emptyMap()
    /** 창 안에서 '이 캐릭터만'으로 고른 색 — `""`이면 '기본 색으로 되돌리기'. */
    private val ownerDrafts = LinkedHashMap<Int, String>()
    /** 창 안에서 '공통 기본색'으로 고른 색 — 적용 때 범위를 보이고 바로 저장한다. */
    private val commonDrafts = LinkedHashMap<Int, String>()
    private var scopeOwner = true
    private val ownerEnabled get() = requireArguments().containsKey("owner_rows")

    private val fieldId get() = requireArguments().getLong("field")
    private val config get() = state.config
    private var packs: Set<String>? = null
    private var searchablePacks: Set<String>? = null
    private val imagePaths get() = requireArguments().getStringArrayList("images").orEmpty()
    private val query get() = search.text?.toString()?.trim().orEmpty()

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val args = requireArguments()
        prefs = ColorPickerPrefs(app)
        val configuration = ColorFieldConfig.fromConfig(args.getString("config").orEmpty())
        state = ColorPickerState.restore(args.getString("editor_snapshot"), configuration)
            ?.takeIf { it.apply().raw == args.getString("raw").orEmpty() }
            ?: ColorPickerState(args.getString("raw").orEmpty(), configuration)
        initialDrafts = state.drafts.toMap()
        ownerStored = decodeOwnerRows(args.getString("owner_rows"))
        restore(savedInstanceState)
        val root = column().apply {
            setPadding(dp(16), dp(8), dp(16), dp(12))
            isFocusableInTouchMode = true
        }
        // 머리 줄 = 제목 · 칸 탭(칸이 여럿일 때) · 닫기. 칸 탭을 따로 한 줄로 두면 고정 층이 여섯이 되어
        // 탭 내용(격자·원판)의 높이를 깎는다(설계 10-4 층 구성 규칙). 칸 탭은 줄 안에서 가로로 스크롤한다.
        val headline = line()
        val title = label(args.getString("title").orEmpty(), 18).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        targets = line()
        if (state.targets.size > 1) {
            title.maxWidth = resources.displayMetrics.widthPixels * 2 / 5
            headline.addView(title, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            headline.addView(horizontal(targets), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(8) })
        } else {
            headline.addView(title, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }
        headline.addView(button(getString(R.string.close), action = ::closeSafely))
        root.addView(headline)
        // 폼에서 열면 고른 색은 폼에만 들어간다. 값 목록에서 말에 색을 정할 때는 적용이 곧 저장이다.
        root.addView(label(getString(if (args.getBoolean("savesDirectly")) R.string.color_picker_saves_directly else R.string.color_picker_form_only), 12))
        scopeRow = column()
        root.addView(scopeRow)
        search = TextInputEditText(requireContext()).apply {
            hint = getString(R.string.color_picker_search_hint)
            isSingleLine = true
            minHeight = dp(48)
            setText(savedInstanceState?.getString("query").orEmpty())
        }
        root.addView(search)
        quick = line()
        tabs = line()
        root.addView(horizontal(quick))
        root.addView(horizontal(tabs))
        body = column()
        // scroll-cap-exempt: 전체 높이 시트에서 머리와 적용 줄을 뺀 높이를 weight로 받는다.
        scroll = ScrollView(requireContext()).apply { addView(body) }
        root.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        footer = line()
        root.addView(footer)
        root.requestFocus()
        search.doAfterTextChanged {
            searchJob?.cancel()
            searchJob = lifecycleScope.launch {
                if (query.isNotEmpty()) delay(100)
                draw()
            }
        }
        draw()
        val application = app
        val id = fieldId
        lifecycleScope.launch {
            val (dictionary, entries, filters) = withContext(Dispatchers.IO) {
                val dictionary = runCatching { application.colorPackRepository.dictionary }
                    .onFailure { android.util.Log.e("ColorPickerSheet", "Could not load color packs", it) }.getOrNull()
                val filters = dictionary?.let {
                    application.colorPackRepository.eligibleIds(config.packs) to
                        application.colorPackRepository.eligibleIds(it.packs.map { pack -> pack.id })
                }
                Triple(dictionary, application.fieldValueLibraryRepository.entriesForField(id), filters)
            }
            catalog = dictionary
            packs = filters?.first
            searchablePacks = filters?.second
            loadFailed = dictionary == null
            library = entries
            personalNames = ColorNames.owned(entries)
            if (savedInstanceState == null && state.drafts == initialDrafts) chooseFamily()
            draw()
        }
        return BottomSheetDialog(requireContext(), theme).apply {
            setContentView(root)
            setCanceledOnTouchOutside(false)
            window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            setOnShowListener {
                findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)?.let {
                    it.layoutParams.height = MATCH_PARENT
                    it.requestLayout()
                }
                behavior.state = BottomSheetBehavior.STATE_EXPANDED
                behavior.isDraggable = false
                findViewById<View>(com.google.android.material.R.id.touch_outside)?.setOnClickListener { closeSafely() }
            }
            onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    when {
                        query.isNotEmpty() -> clearSearch()
                        tab == Tab.FAMILY && zoom.isNotEmpty() -> { zoom.removeAt(zoom.lastIndex); drawBody() }
                        else -> closeSafely()
                    }
                }
            })
        }
    }

    private fun parse(raw: String): ColorValue = ColorValue.parse(raw) { name ->
        personalNames[ColorNames.key(name)] ?: catalog?.named(name)?.entry?.rgb
    }

    private fun slotKeyOf(i: Int): String =
        com.novelcharacter.app.util.color.OwnerColorEdits.slotKey(config.mode, state.targets.getOrNull(i)?.slot)

    /** 짝을 붙일 수 있는 칸이면 그 말 — 글자로 적은 말이고, 이 창에서 값 글자를 바꾸지 않았을 때. */
    private fun wordOf(i: Int): String? {
        if (!ownerEnabled || i !in state.targets.indices || i in state.drafts) return null
        val raw = state.current(i).trim()
        return raw.takeIf { it.isNotEmpty() && ColorValue.exactRgb(it) == null }
    }

    /** 이 칸에 지금 보일 주인의 색 — 창 안의 편집이 먼저다. */
    private fun ownerRgb(i: Int): Int? {
        val word = wordOf(i) ?: return null
        ownerDrafts[i]?.let { return if (it.isEmpty()) null else ColorValue.exactRgb(it) }
        return ownerStored[slotKeyOf(i) to com.novelcharacter.app.data.model.ColorOverrideKeys.wordKey(word)]
    }

    /** 칸의 실제 색 — 주인의 색 → (창 안의) 공통 기본색 → 말의 색·사전. */
    private fun shown(i: Int): ColorValue {
        val raw = state.current(i)
        // 주인의 색은 사용자가 고른 색이라 정확으로 보인다(설계 6-2) — 공통 기본색은 말의 색이라 종전대로 대략.
        ownerRgb(i)?.let { return ColorValue.Exact(raw, it) }
        val rgb = commonDrafts[i]?.takeIf { wordOf(i) != null }?.let(ColorValue::exactRgb)
        return if (rgb != null) ColorValue.Approximate(raw, rgb, ColorFamily.of(rgb)) else parse(raw)
    }

    private fun ownerChanges(): Int = ownerDrafts.size + commonDrafts.size

    private fun drawScope() {
        if (!::scopeRow.isInitialized) return
        scopeRow.removeAllViews()
        val word = wordOf(target)
        if (word == null) { scopeRow.visibility = View.GONE; return }
        scopeRow.visibility = View.VISIBLE
        val choices = line()
        choices.addView(button(getString(R.string.color_scope_owner_character), scopeOwner) { scopeOwner = true; drawScope(); drawFooter() })
        choices.addView(button(getString(R.string.color_scope_common), !scopeOwner) { scopeOwner = false; drawScope(); drawFooter() })
        val own = ownerRgb(target)
        if (own != null) {
            choices.addView(button(getString(R.string.color_owner_revert)) {
                // 폼이 넘긴 짝(저장된 것·저장 전 편집)이 있으면 지움 표시, 이 창에서만 고른 색이면 그 선택을 버린다.
                val word = wordOf(target).orEmpty()
                val inherited = ownerStored[slotKeyOf(target) to com.novelcharacter.app.data.model.ColorOverrideKeys.wordKey(word)]
                if (inherited != null) ownerDrafts[target] = "" else ownerDrafts.remove(target)
                draw()
            })
        }
        scopeRow.addView(horizontal(choices))
        val base = parse(word)
        val fromCommon = personalNames[ColorNames.key(word)] != null
        val baseText = when (base) {
            is ColorValue.Exact -> ColorValue.format(base.rgb)
            is ColorValue.Approximate -> ColorValue.format(base.rgb)
            is ColorValue.Unreadable -> null
        }
        val source = when {
            own != null && baseText != null && fromCommon -> getString(R.string.color_source_owner_with_common, baseText)
            own != null -> getString(R.string.color_source_owner)
            fromCommon && baseText != null -> getString(R.string.color_source_common, baseText)
            baseText != null -> getString(R.string.color_source_dictionary)
            else -> getString(R.string.color_source_none)
        }
        scopeRow.addView(label(source, 12))
        if (!scopeOwner && own != null) scopeRow.addView(label(getString(R.string.color_scope_common_owner_note), 12))
    }

    private fun draw() {
        drawScope()
        drawTargets()
        drawQuick()
        tabs.removeAllViews()
        if (query.isEmpty()) {
            for (choice in Tab.entries) {
                if (choice == Tab.IMAGE && imagePaths.isEmpty() || choice == Tab.RANDOM && !config.random.enabled) continue
                tabs.addView(button(getString(choice.title), tab == choice) { tab = choice; draw() })
            }
        }
        tabs.visibility = if (query.isEmpty()) View.VISIBLE else View.GONE
        drawBody()
        drawFooter()
    }

    private fun drawTargets() {
        targets.removeAllViews()
        if (state.targets.size <= 1) return
        state.targets.forEachIndexed { i, slot ->
            if (state.drafts[i]?.raw == "" && i >= config.slots.size) return@forEachIndexed
            val name = slot.slot ?: slot.original.ifBlank { getString(R.string.color_add_value) }
            targets.addView(button(name + if (state.drafts[i] != initialDrafts[i]) " ·" else "", target == i) {
                target = i
                zoom.clear()
                draws = emptyList()
                range = null
                chooseFamily()
                draw()
            }.apply { showSwatch(shown(i)) })
        }
    }

    private fun related(): List<Pair<String, String>> {
        val extra = requireArguments().getBundle("related")
        return state.targets.mapIndexedNotNull { i, slot ->
            val raw = state.current(i)
            if (i == target || raw.isBlank()) null
            // 참고색은 글자가 아니라 그 칸의 실제 색(주인의 색 포함)이다(설계 5장 ColorPickerSheet).
            else (slot.slot ?: getString(R.string.color_numbered_value, i + 1)) to (ownerRgb(i)?.let(ColorValue::format) ?: raw)
        } + extra?.keySet().orEmpty().mapNotNull { key -> extra?.getString(key)?.let { key to it } }
    }

    private fun drawQuick() {
        quick.removeAllViews()
        if (query.isEmpty()) {
            for ((name, raw) in related()) quick.addView(button(name) { pick(raw); drawBody() }.apply { showSwatch(parse(raw)) })
            for (rgb in prefs.recent()) {
                val code = ColorValue.format(rgb)
                quick.addView(button(code) { pick(code); drawBody() }.apply { showSwatch(ColorValue.Exact(code, rgb)) })
            }
        }
        quick.visibility = if (quick.childCount == 0) View.GONE else View.VISIBLE
    }

    private fun drawBody() {
        renderJob?.cancel()
        nearbyJob?.cancel()
        imageSampleJob?.cancel()
        if (imageSamplePending) {
            imageSamplePending = false
            drawFooter()
        }
        body.removeAllViews()
        scroll.scrollTo(0, 0)
        val slots = state.availableSlotsFor(target)
        if (slots.isNotEmpty() && query.isEmpty()) {
            body.addView(button(getString(R.string.color_assign_slot)) {
                MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.color_assign_slot)
                    .setItems(slots.map { config.slots[it] }.toTypedArray()) { _, index ->
                        state.assignSlot(target, slots[index])
                        target = slots[index]
                        zoom.clear()
                        draws = emptyList()
                        range = null
                        chooseFamily()
                        draw()
                    }.show()
            })
        }
        if (query.isNotEmpty()) showSearch(query)
        else when (tab) {
            Tab.FAMILY -> showFamily()
            Tab.WHEEL -> showWheel()
            Tab.MINE -> showMine()
            Tab.IMAGE -> showImage()
            Tab.RANDOM -> showRandom()
        }
    }

    private fun showSearch(query: String) {
        val color = parse(query)
        if (color is ColorValue.Exact) {
            body.addView(row(getString(R.string.color_search_exact, ColorValue.format(color.rgb)), color) {
                pick(query); clearSearch()
            })
            return
        }
        if (color is ColorValue.Approximate) {
            body.addView(button(getString(R.string.color_open_family, color.family.label)) {
                tab = Tab.FAMILY
                family = color.family
                zoom.clear()
                prefs.setFamily(fieldId, family)
                clearSearch()
            })
            body.addView(row(getString(R.string.color_keep_approximate, query), color) { pick(query); clearSearch() })
        }
        val matches = column()
        body.addView(matches)
        if (color is ColorValue.Unreadable) body.addView(row(getString(R.string.color_keep_unreadable, query), color) {
            pick(query); clearSearch()
        })
        renderJob = lifecycleScope.launch {
            val found = withContext(Dispatchers.Default) { catalog?.search(query, searchablePacks).orEmpty() }
            // 읽을 수 없고 이름 결과도 없으면 왜 비었는지 말한다 — 바로 아래가 '그대로 넣기'다(설계 10-4 검색 표).
            if (found.isEmpty() && color is ColorValue.Unreadable && catalog != null) matches.addView(label(getString(R.string.color_search_no_names, query)))
            for (match in found) matches.addView(matchRow(match) { pick(ColorValue.format(match.entry.rgb)); clearSearch() })
        }
    }

    private fun clearSearch() {
        requireContext().getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(search.windowToken, 0)
        search.text?.clear()
        search.clearFocus()
        draw()
    }

    private fun showFamily() {
        val families = line()
        for (item in ColorFamily.entries) {
            families.addView(button(item.label, item == family) {
                family = item
                familyHue = null
                zoom.clear()
                prefs.setFamily(fieldId, family)
                drawBody()
            }.apply { showSwatch(ColorValue.Exact("", item.representative)) })
        }
        body.addView(horizontal(families).apply {
            post { families.getChildAt(family.ordinal)?.let { scrollTo(it.left, 0) } }
        })
        val dictionary = catalog
        if (dictionary == null) {
            body.addView(label(getString(if (loadFailed) R.string.color_dictionary_failed else R.string.color_dictionary_loading)))
            if (!loadFailed) repeat(5) {
                body.addView(line().apply {
                    repeat(5) {
                        addView(View(requireContext()).apply { setBackgroundColor(requireContext().getColor(R.color.outline_variant)) },
                            LinearLayout.LayoutParams(0, dp(48), 1f).apply { setMargins(dp(1), dp(1), dp(1), dp(1)) })
                    }
                })
            }
            return
        }
        val anchor = zoom.lastOrNull()
        val grid = column()
        val columns = if (anchor == null) 5 else (6 - zoom.size).coerceAtLeast(3)
        if (anchor == null) {
            body.addView(label(getString(R.string.color_variant_axes), 12))
            dictionary.familyHueRange(family, packs)?.let { hueRange ->
                val center = ColorSpace.toLch(family.representative).h
                val current = shown(target)
                val start = familyHue ?: when (current) {
                    is ColorValue.Exact -> current.rgb.takeIf { ColorFamily.of(it) == family }
                    is ColorValue.Approximate -> current.rgb.takeIf { current.family == family }
                    is ColorValue.Unreadable -> null
                }?.let { ColorSpace.toLch(it).h } ?: center
                val adjustedHue = (center + ColorDictionary.hueOffset(start, center)).coerceIn(hueRange)
                familyHue = adjustedHue
                body.addView(label(getString(R.string.color_variant_hue), 12))
                body.addView(Slider(requireContext()).apply {
                    valueFrom = hueRange.start.toFloat()
                    valueTo = hueRange.endInclusive.toFloat()
                    value = adjustedHue.toFloat()
                    contentDescription = getString(R.string.color_variant_hue)
                    labelBehavior = com.google.android.material.slider.LabelFormatter.LABEL_GONE
                    addOnChangeListener { _, adjusted, fromUser ->
                        if (fromUser) {
                            familyHue = adjusted.toDouble()
                            renderVariantGrid(grid, dictionary.variants(family, packs, familyHue), 5, spatial = true)
                        }
                    }
                })
            }
        }
        body.addView(grid)
        val matches = if (anchor == null) dictionary.variants(family, packs, familyHue)
            else dictionary.nearby(anchor, packs, columns * columns)
        renderVariantGrid(grid, matches, columns, spatial = anchor == null)
        if (anchor != null) {
            val location = family.label + " › " + zoom.joinToString(" › ") {
                dictionary.entry(it, packs)?.entry?.name ?: ColorValue.format(it)
            }
            body.addView(button(location) { zoom.removeAt(zoom.lastIndex); drawBody() })
        }
        body.addView(button(getString(R.string.color_zoom_nearby)) {
            val rgb = rgbOf(shown(target)) ?: return@button
            if (zoom.size < 3) {
                zoom.add(rgb)
                drawBody()
            }
        }.apply { isEnabled = rgbOf(shown(target)) != null && zoom.size < 3 })
    }

    private fun renderVariantGrid(grid: LinearLayout, matches: List<ColorDictionary.Match?>, columns: Int, spatial: Boolean) {
        grid.removeAllViews()
        val current = shown(target)
        val rgb = rgbOf(current)
        val activeCell = when (current) {
            is ColorValue.Exact -> current.rgb.takeIf { ColorFamily.of(it) == family }
            is ColorValue.Approximate -> current.rgb.takeIf { current.family == family }
            is ColorValue.Unreadable -> null
        }?.let(ColorDictionary::variantCell)
        val exactInGrid = current is ColorValue.Exact && matches.any { it?.entry?.rgb == rgb }
        val customCell = activeCell.takeIf { spatial && current is ColorValue.Exact && !exactInGrid }
        if (matches.none { it != null } && customCell == null) {
            grid.addView(label(getString(R.string.color_dictionary_empty)))
            return
        }
        for ((row, group) in matches.chunked(columns).withIndex()) {
            if (group.all { it == null } && customCell?.div(columns) != row) continue
            grid.addView(line().apply {
                for (col in 0 until columns) {
                    val index = row * columns + col
                    val match = group.getOrNull(col)
                    val custom = index == customCell
                    val sample = if (custom) rgb else match?.entry?.rgb
                    val selected = sample != null && current is ColorValue.Exact && sample == rgb
                    val approximateRow = current is ColorValue.Approximate && spatial && activeCell?.div(columns) == row
                    val cell = if (sample == null) View(requireContext()) else {
                        val code = ColorValue.format(sample)
                        val name = if (custom) entryName(sample) ?: code else match?.entry?.name ?: code
                        label(name, 11).apply {
                            gravity = Gravity.CENTER
                            minHeight = dp(48)
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                            val ink = ContrastText.on(sample)
                            setTextColor(ink)
                            isSelected = selected
                            contentDescription = if (custom) getString(R.string.color_current_value) + " · " + code
                                else name + " · " + code + " · " + match?.pack?.name.orEmpty()
                            background = ColorSwatchDrawable.of(context, ColorValue.Exact(code, sample))?.apply {
                                if (selected) setStroke(dp(3), ink)
                                if (approximateRow) setStroke(dp(2), ink, dp(3).toFloat(), dp(2).toFloat())
                            }
                            setOnClickListener { pick(code); drawBody() }
                        }
                    }
                    addView(cell, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                        setMargins(dp(1), dp(1), dp(1), dp(1))
                    })
                }
            })
        }
    }

    private fun showMine() {
        val visible = library.filterNot { it.isHidden }
        if (visible.isEmpty()) body.addView(label(getString(R.string.color_my_values_empty)))
        for (entry in visible) body.addView(row(
            entry.displayLabel.ifBlank { entry.value } + " · " + entry.value, parse(entry.value)
        ) { pick(entry.value) })
    }

    private fun exactReferences(): List<Pair<String, Int>> = related().mapNotNull { (name, raw) ->
        (parse(raw) as? ColorValue.Exact)?.let { name to it.rgb }
    }

    private fun activeReference(references: List<Pair<String, Int>>): Pair<String, Int>? =
        if (reference == "") null else references.firstOrNull { it.first == reference } ?: references.firstOrNull()

    private fun showWheel() {
        val references = exactReferences()
        if (!reference.isNullOrEmpty() && references.none { it.first == reference }) reference = null
        val active = activeReference(references)
        if (references.isNotEmpty()) {
            val line = line()
            for ((name, rgb) in references) line.addView(button(name, active?.first == name) {
                reference = name
                drawBody()
                drawFooter()
            }.apply { showSwatch(ColorValue.Exact("", rgb)) })
            line.addView(button(getString(R.string.color_no_reference), active == null) {
                reference = ""
                drawBody()
                drawFooter()
            })
            body.addView(horizontal(line))
        }
        body.addView(snapControl())
        val value = shown(target)
        val wheel = ColorWheelView(requireContext()).apply {
            showColor(rgbOf(value), value is ColorValue.Approximate)
            reference = active
            otherColors = references
            onShowGroup = { names ->
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.color_grouped_wheel_colors)
                    .setItems(names.toTypedArray(), null)
                    .setPositiveButton(R.string.close, null)
                    .show()
            }
        }
        body.addView(wheel, LinearLayout.LayoutParams(MATCH_PARENT, dp(224)))
        val legend = label("", 12)
        fun updateLegend() {
            val text = when {
                wheel.isGuideHiddenByBrightness -> R.string.color_harmony_hidden_dark
                active != null && ColorHarmony.isChromatic(ColorSpace.toLch(active.second)) -> R.string.color_harmony_legend
                else -> null
            }
            legend.visibility = if (text == null) View.GONE else View.VISIBLE
            text?.let(legend::setText)
        }
        body.addView(legend)
        updateLegend()
        val brightness = Slider(requireContext()).apply {
            valueFrom = 0f; valueTo = 1f; this.value = wheel.brightness
            contentDescription = getString(R.string.color_lightness)
        }
        body.addView(label(getString(R.string.color_wheel_brightness_axis), 12))
        body.addView(brightness)
        val results = column()
        body.addView(results)
        fun nearest(rgb: Int) {
            nearbyJob?.cancel()
            nearbyJob = lifecycleScope.launch {
                val matches = withContext(Dispatchers.Default) { catalog?.nearby(rgb, packs).orEmpty() }
                results.removeAllViews()
                if (matches.isNotEmpty()) results.addView(label(getString(R.string.color_nearby), 12))
                val lab = ColorSpace.toLab(rgb)
                for (match in matches) {
                    val sample = match.entry.rgb
                    val code = ColorValue.format(sample)
                    val distance = lab.distanceSquared(ColorSpace.toLab(sample))
                    val closeness = when {
                        distance <= 0.025 * 0.025 -> R.string.color_distance_almost_same
                        distance <= 0.09 * 0.09 -> R.string.color_distance_close
                        else -> R.string.color_distance_different
                    }
                    val caption = match.entry.name + " · " + getString(closeness) + " · " + code + " · " + match.pack.name
                    results.addView(row(caption, ColorValue.Exact(code, sample)) { pick(code); drawBody() })
                }
            }
        }
        wheel.onPick = { rgb, finished ->
            val actual = freePick(rgb, finished)
            if (actual != rgb) {
                wheel.showColor(actual, false)
                brightness.value = wheel.brightness
            }
            updateLegend()
            nearest(actual)
        }
        var draggingBrightness = false
        brightness.addOnChangeListener { _, next, fromUser -> if (fromUser) wheel.changeBrightness(next, !draggingBrightness) }
        brightness.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {
                draggingBrightness = true
                wheel.startBrightnessDrag()
            }
            override fun onStopTrackingTouch(slider: Slider) {
                draggingBrightness = false
                wheel.changeBrightness(slider.value, true)
            }
        })
        nearest(wheel.rgb)
    }

    private fun showImage() {
        val thumbnails = ArrayList<MaterialButton>()
        if (imagePaths.size > 1) {
            val line = line()
            imagePaths.indices.forEach { i ->
                val choice = button(getString(R.string.color_image_number, i + 1), image == i) {
                    image = i
                    drawBody()
                }.apply { iconSize = dp(40) }
                thumbnails.add(choice)
                line.addView(choice)
            }
            body.addView(horizontal(line).apply { post { thumbnails.getOrNull(image)?.let { scrollTo(it.left, 0) } } })
        }
        body.addView(snapControl())
        val path = imagePaths.getOrNull(image) ?: return
        val appFiles = app.filesDir
        val notice = label(getString(R.string.color_image_pick_hint), 12)
        body.addView(notice)
        val sampler = ColorImageSampler(requireContext()).apply {
            contentDescription = getString(R.string.color_image_pick_hint)
            onPick = { horizontal, vertical ->
                imageSampleJob?.cancel()
                imageSamplePending = true
                notice.setText(R.string.color_image_sampling)
                drawFooter()
                imageSampleJob = lifecycleScope.launch {
                    val rgb = withContext(Dispatchers.IO) {
                        runCatching { ColorImageSampler.sampleSource(path, appFiles, horizontal, vertical) }.getOrNull()
                    }
                    imageSamplePending = false
                    if (rgb == null) {
                        notice.setText(R.string.color_image_sample_failed)
                        drawFooter()
                    } else {
                        notice.setText(R.string.color_image_pick_hint)
                        freePick(rgb, finished = true)
                    }
                }
            }
        }
        body.addView(sampler, LinearLayout.LayoutParams(MATCH_PARENT, dp(280)))
        renderJob = lifecycleScope.launch {
            sampler.bitmap = withContext(Dispatchers.IO) { CharacterImageLoader.decodeThumbnail(path, appFiles, 1080) }
            if (sampler.bitmap == null) notice.setText(R.string.color_image_unavailable)
            for ((index, choice) in thumbnails.withIndex()) {
                val preview = withContext(Dispatchers.IO) { CharacterImageLoader.decodeThumbnail(imagePaths[index], appFiles, dp(40)) }
                if (preview != null) choice.icon = android.graphics.drawable.BitmapDrawable(resources, preview)
            }
        }
    }

    private fun showRandom() {
        val active = range ?: config.random.range
        val intent = parse(state.approximateIntent[target] ?: state.targets[target].original) as? ColorValue.Approximate
        val ranges = line()
        for (item in ColorFieldConfig.Range.entries) ranges.addView(button(
            colorRangeLabel(requireContext(), item), active == item
        ) {
            range = item; draws = emptyList(); drawBody()
        })
        body.addView(horizontal(ranges))
        if (intent != null) body.addView(label(getString(R.string.color_family_restriction, intent.family.label)))
        val results = column()
        body.addView(results)
        val redraw = button(getString(R.string.color_draw_again)) { draws = emptyList(); drawBody() }
        body.addView(redraw)
        fun show(colors: List<Int>) {
            results.removeAllViews()
            redraw.isEnabled = colors.isNotEmpty()
            if (colors.isEmpty()) {
                results.addView(label(getString(R.string.color_no_candidates), 16))
                val rangeName = colorRangeLabel(requireContext(), active)
                val reason = if (intent == null) {
                    getString(R.string.color_candidate_range_empty, rangeName)
                } else {
                    getString(R.string.color_candidate_reason, intent.raw, intent.family.label, rangeName)
                }
                results.addView(label(reason))
                if (active != ColorFieldConfig.Range.ALL) {
                    results.addView(button(getString(R.string.color_change_range)) {
                        range = ColorFieldConfig.Range.ALL
                        draws = emptyList()
                        drawBody()
                    })
                }
            }
            val emptySlots = config.slots.indices.filter { state.current(it).isBlank() }
            if (config.mode == ColorFieldConfig.Mode.SLOTS && target in emptySlots && emptySlots.size > 1 && colors.isNotEmpty()) {
                results.addView(button(getString(R.string.color_fill_empty_slots)) {
                    for ((index, slot) in emptySlots.withIndex()) {
                        val rgb = colors[index % colors.size]
                        val code = ColorValue.format(rgb)
                        state.select(slot, code, ColorValue.Exact(code, rgb))
                    }
                    draw()
                })
            }
            for (rgb in colors) {
                val code = ColorValue.format(rgb)
                val name = entryName(rgb) ?: catalog?.entry(rgb, packs)?.entry?.name
                results.addView(row(if (name == null) code else name + " · " + code, ColorValue.Exact(code, rgb)) { pick(code) })
            }
        }
        if (draws.isNotEmpty()) show(draws)
        else renderJob = lifecycleScope.launch {
            draws = withContext(Dispatchers.Default) {
                val pool = ColorRandom.candidates(
                    catalog?.colors(packs) ?: emptySequence(),
                    library.asSequence().filterNot { it.isHidden }.mapNotNull { ColorValue.exactRgb(it.value) },
                    config.random.copy(range = active), intent?.family
                )
                ColorRandom.draw(pool).map { it.rgb }
            }
            show(draws)
        }
    }

    private fun snapControl() = MaterialSwitch(requireContext()).apply {
        setText(R.string.color_settings_snap)
        isChecked = snap
        setOnCheckedChangeListener { _, checked -> snap = checked; prefs.setSnap(fieldId, checked) }
    }

    private fun chooseFamily() {
        familyHue = null
        family = when (val color = shown(target)) {
            is ColorValue.Exact -> ColorFamily.of(color.rgb)
            is ColorValue.Approximate -> color.family
            is ColorValue.Unreadable -> prefs.family(fieldId)
        }
    }

    private fun pick(raw: String) {
        val color = parse(raw)
        // 글자로 적은 말이면 값은 그대로 두고 색만 단다 — '이 캐릭터만'은 짝, '공통 기본색'은 말의 색(설계 6-1).
        if (wordOf(target) != null) {
            val rgb = rgbOf(color) ?: return
            if (scopeOwner) ownerDrafts[target] = ColorValue.format(rgb) else commonDrafts[target] = ColorValue.format(rgb)
            drawScope()
            drawTargets()
            drawQuick()
            drawFooter()
            return
        }
        state.select(target, raw, color)
        if (color is ColorValue.Approximate) {
            family = color.family
            familyHue = null
            zoom.clear()
            draws = emptyList()
            prefs.setFamily(fieldId, family)
        }
        drawTargets()
        drawQuick()
        drawFooter()
    }

    /**
     * 연속 면(색상환·이미지)에서 고른 색. '사전 색에 맞추기'는 **이번 조작이 만든 선택에만** 건다 —
     * 고른 결과가 지금 값과 같아 초안이 없으면(미리보기) 맞추지 않는다(설계 10-4 · 10-4-a v0.22).
     */
    private fun freePick(rgb: Int, finished: Boolean): Int {
        pick(ColorValue.format(rgb))
        if (!snap || !finished || target !in state.drafts) return rgb
        val snapped = catalog?.nearest(rgb, packs)?.entry?.rgb ?: return rgb
        if (snapped != rgb) pick(ColorValue.format(snapped))
        return snapped
    }

    private fun entryName(rgb: Int): String? =
        library.firstOrNull { ColorValue.exactRgb(it.value) == rgb }?.displayLabel?.takeIf(String::isNotBlank)

    private fun drawFooter() {
        footer.removeAllViews()
        val raw = state.current(target)
        val color = shown(target)
        var title = raw.ifBlank { getString(R.string.color_choose_hint) }
        var details = ""
        val ownedHere = ownerRgb(target) != null
        val commonHere = !ownedHere && wordOf(target) != null && target in commonDrafts
        if (ownedHere || commonHere) {
            title += " · " + getString(if (ownedHere) R.string.color_scope_owner_character else R.string.color_scope_common)
            details = ColorValue.format(rgbOf(color) ?: 0)
        } else when (color) {
            is ColorValue.Exact -> {
                val code = ColorValue.format(color.rgb)
                val name = state.drafts[target]?.name ?: entryName(color.rgb)
                val nearby = if (name.isNullOrBlank()) catalog?.nearest(color.rgb, packs)?.entry else null
                title = name?.takeIf(String::isNotBlank) ?: nearby?.let {
                    if (it.rgb == color.rgb) it.name else "≈ " + it.name
                } ?: code
                details = code
                if (tab == Tab.WHEEL && query.isEmpty()) {
                    val base = activeReference(exactReferences())
                    val relation = base?.let { ColorHarmony.relationOf(ColorSpace.toLch(it.second), ColorSpace.toLch(color.rgb)) }
                    if (relation != null) details += " · " + getString(R.string.color_reference_relation, base.first, relation.label)
                }
            }
            is ColorValue.Approximate -> {
                title += " (" + getString(R.string.color_approximate) + ")"
                details = getString(R.string.color_proxy_swatch)
            }
            is ColorValue.Unreadable -> if (raw.isNotBlank()) details = getString(R.string.color_value_unreadable)
        }
        if (target !in state.drafts && raw.isNotBlank()) details += " · " + getString(R.string.color_current_value)
        val info = column()
        info.addView(label(title).apply { showSwatch(color); maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
        if (details.isNotBlank()) info.addView(label(details, 12))
        footer.addView(info, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        // 주인의 색은 말에 붙은 색이지 이름 지을 색 코드가 아니다 — 정확으로 보여도 이름 짓기는 값이 색 코드일 때만.
        if (color is ColorValue.Exact && !ownedHere && requireArguments().getBoolean("allowName", true)) {
            footer.addView(button("✎") { nameColor(color.rgb) }.apply { contentDescription = getString(R.string.color_name_action) })
        }
        val changed = (state.drafts.keys + initialDrafts.keys).filter { state.drafts[it] != initialDrafts[it] }
        val count = changed.size + ownerChanges()
        val slot = changed.singleOrNull()?.let { state.targets[it].slot }
        val caption = when {
            count > 1 -> getString(R.string.color_apply_count, count)
            slot != null -> getString(R.string.color_apply_slot, slot)
            else -> getString(R.string.color_apply)
        }
        footer.addView(button(caption, action = ::applyDrafts).apply { isEnabled = count > 0 && !imageSamplePending })
    }

    private fun nameColor(rgb: Int) {
        val index = target
        val entry = TextInputEditText(requireContext()).apply {
            isSingleLine = true
            setText(state.drafts[index]?.name ?: entryName(rgb).orEmpty())
        }
        MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.color_name_action).setView(entry)
            .setPositiveButton(R.string.confirm) { _, _ ->
                state.name(index, entry.text?.toString().orEmpty())
                drawTargets()
                drawFooter()
            }.setNegativeButton(R.string.cancel, null).show()
    }

    private fun applyDrafts() {
        val common = commonDrafts.filterKeys { wordOf(it) != null }
        if (common.isEmpty()) { finishApply(false); return }
        val application = app
        val id = fieldId
        val ownerId = requireArguments().getLong("owner_id", -1L)
        lifecycleScope.launch {
            val field = withContext(Dispatchers.IO) { application.database.fieldDefinitionDao().getFieldById(id) } ?: return@launch
            val scopes = withContext(Dispatchers.IO) {
                common.mapValues { (i, _) ->
                    application.fieldValueLibraryRepository.commonColorScope(field, wordOf(i).orEmpty(), ownerId.takeIf { it > 0 })
                }
            }
            if (!isAdded) return@launch
            val lines = common.map { (i, code) ->
                val scope = scopes.getValue(i)
                val word = wordOf(i).orEmpty()
                when {
                    scope.entry == null -> getString(R.string.color_common_not_in_library, word)
                    else -> buildString {
                        append(getString(R.string.color_common_scope, word, code, scope.universes))
                        if (scope.keptOwners > 0) append(' ').append(getString(R.string.color_common_scope_kept, scope.keptOwners))
                        if (ownerRgb(i) != null) append(' ').append(getString(R.string.color_common_scope_this_kept))
                    }
                }
            }
            MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.color_scope_common)
                .setMessage(lines.joinToString("\n"))
                .setPositiveButton(R.string.color_common_save_now) { _, _ ->
                    lifecycleScope.launch {
                        val saved = withContext(Dispatchers.IO) {
                            common.count { (i, code) ->
                                val entry = scopes.getValue(i).entry ?: return@count false
                                application.fieldValueLibraryRepository.setWordColor(field, entry, code)
                                true
                            }
                        }
                        if (isAdded) finishApply(saved > 0)
                    }
                }
                .setNegativeButton(R.string.cancel, null).show()
        }
    }

    private fun finishApply(commonSaved: Boolean) {
        val result = state.apply()
        prefs.record(state.drafts.values.mapNotNull { ColorValue.exactRgb(it.raw) } + ownerDrafts.values.mapNotNull(ColorValue::exactRgb))
        val owned = ArrayList<String>()
        for ((i, code) in ownerDrafts) {
            val word = wordOf(i) ?: continue
            owned.add(encodeOwnerLine(slotKeyOf(i), word, code.ifEmpty { null }))
        }
        parentFragmentManager.setFragmentResult(arguments?.getString(RESULT_CHANNEL) ?: resultKey(fieldId), bundleOf(
            RESULT_VALUE to result.raw, RESULT_EDITOR to state.snapshot(), RESULT_NAMES to Bundle().apply { result.names.forEach(::putString) },
            RESULT_OWNER to owned, RESULT_COMMON_SAVED to commonSaved
        ))
        dismiss()
    }

    private fun closeSafely() {
        if (state.drafts == initialDrafts) dismiss()
        else MaterialAlertDialogBuilder(requireContext()).setMessage(getString(R.string.color_discard_drafts, (state.drafts.keys + initialDrafts.keys).count { state.drafts[it] != initialDrafts[it] }))
            .setPositiveButton(R.string.close) { _, _ -> dismiss() }.setNegativeButton(R.string.cancel, null).show()
    }

    private fun matchRow(match: ColorDictionary.Match, action: () -> Unit): TextView {
        val code = ColorValue.format(match.entry.rgb)
        return row(match.entry.name + " · " + code + " · " + match.pack.name, ColorValue.Exact(code, match.entry.rgb), action)
    }

    private fun row(title: String, color: ColorValue, action: () -> Unit) = label(title).apply {
        minHeight = dp(48)
        gravity = Gravity.CENTER_VERTICAL
        showSwatch(color)
        setOnClickListener { action() }
    }

    private fun TextView.showSwatch(color: ColorValue) {
        val size = dp(16)
        val swatch = ColorSwatchDrawable.of(context, color)?.apply { setBounds(0, 0, size, size) }
        compoundDrawablePadding = dp(6)
        setCompoundDrawablesRelative(swatch, null, null, null)
    }

    private fun rgbOf(value: ColorValue): Int? = when (value) {
        is ColorValue.Exact -> value.rgb
        is ColorValue.Approximate -> value.rgb
        is ColorValue.Unreadable -> null
    }

    private fun label(value: String, sp: Int = 14) = TextView(requireContext()).apply {
        text = value
        textSize = sp.toFloat()
    }

    private fun button(label: String, selected: Boolean = false, action: () -> Unit) =
        MaterialButton(requireContext(), null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = label
            isCheckable = selected
            isChecked = selected
            minHeight = dp(48)
            isSingleLine = true
            minimumWidth = 0
            minWidth = 0
            setPadding(dp(12), paddingTop, dp(12), paddingBottom)
            setOnClickListener { action() }
        }

    private fun column() = LinearLayout(requireContext()).apply { orientation = LinearLayout.VERTICAL }
    private fun line() = LinearLayout(requireContext()).apply { gravity = Gravity.CENTER_VERTICAL }
    // scroll-cap-exempt: 칸·탭·후보의 한 줄씩 가로로 스크롤한다.
    private fun horizontal(line: LinearLayout) = HorizontalScrollView(requireContext()).apply {
        isHorizontalScrollBarEnabled = false
        addView(line)
    }
    private fun dp(value: Int) = (resources.displayMetrics.density * value).toInt()

    private fun restore(saved: Bundle?) {
        val initialTarget = requireArguments().takeIf { it.containsKey("initial_target") }?.getInt("initial_target")
        target = (saved?.getInt("target") ?: initialTarget ?: if (config.mode == ColorFieldConfig.Mode.LIST) state.targets.lastIndex else 0)
            .coerceIn(state.targets.indices)
        family = saved?.getString("family")?.let { name -> ColorFamily.entries.firstOrNull { it.name == name } } ?: prefs.family(fieldId)
        tab = saved?.getString("tab")?.let { name -> Tab.entries.firstOrNull { it.name == name } }
            ?: if (requireArguments().getBoolean("random")) Tab.RANDOM else Tab.FAMILY
        range = saved?.getString("range")?.let { name -> ColorFieldConfig.Range.entries.firstOrNull { it.name == name } }
        snap = saved?.getBoolean("snap") ?: prefs.snap(fieldId, config)
        reference = saved?.getString("reference")
        image = saved?.getInt("image") ?: 0
        zoom.addAll(saved?.getIntArray("zoom")?.toList().orEmpty())
        familyHue = saved?.takeIf { it.containsKey("family_hue") }?.getDouble("family_hue")
        draws = saved?.getIntArray("draws")?.toList().orEmpty()
        scopeOwner = saved?.getBoolean("scope_owner", true) ?: true
        saved?.getBundle("owner_drafts")?.let { b -> b.keySet().forEach { k -> k.toIntOrNull()?.let { ownerDrafts[it] = b.getString(k).orEmpty() } } }
        saved?.getBundle("common_drafts")?.let { b -> b.keySet().forEach { k -> k.toIntOrNull()?.let { commonDrafts[it] = b.getString(k).orEmpty() } } }
        val drafts = saved?.getBundle("drafts")
        if (drafts != null) state.drafts.clear()
        val intents = saved?.getBundle("intents")
        for (i in state.targets.indices) {
            drafts?.getBundle(i.toString())?.let { state.drafts[i] = ColorPickerState.Draft(it.getString("raw").orEmpty(), it.getString("name")) }
            intents?.getString(i.toString())?.let { state.approximateIntent[i] = it }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("target", target)
        outState.putString("family", family.name)
        outState.putString("tab", tab.name)
        outState.putString("query", search.text?.toString())
        outState.putString("range", range?.name)
        outState.putString("reference", reference)
        outState.putBoolean("snap", snap)
        outState.putInt("image", image)
        outState.putIntArray("zoom", zoom.toIntArray())
        familyHue?.let { outState.putDouble("family_hue", it) }
        outState.putIntArray("draws", draws.toIntArray())
        outState.putBoolean("scope_owner", scopeOwner)
        outState.putBundle("owner_drafts", Bundle().apply { ownerDrafts.forEach { (i, c) -> putString(i.toString(), c) } })
        outState.putBundle("common_drafts", Bundle().apply { commonDrafts.forEach { (i, c) -> putString(i.toString(), c) } })
        outState.putBundle("drafts", Bundle().apply {
            state.drafts.forEach { (i, draft) -> putBundle(i.toString(), bundleOf("raw" to draft.raw, "name" to draft.name)) }
        })
        outState.putBundle("intents", Bundle().apply {
            state.approximateIntent.forEach { (i, raw) -> putString(i.toString(), raw) }
        })
    }

    companion object {
        const val RESULT_EDITOR = "editor_snapshot"
        const val RESULT_VALUE = "value"
        private const val RESULT_CHANNEL = "result_channel"
        const val RESULT_NAMES = "color_names"
        /** '이 캐릭터만'·'되돌림' — [encodeOwnerLine] 줄의 목록. */
        const val RESULT_OWNER = "owner_colors"
        /** 공통 기본색을 바로 저장했는가 — 폼이 말의 색을 다시 읽는다. */
        const val RESULT_COMMON_SAVED = "common_saved"

        /** 폼에서 열 때의 주인 — [rows]는 이 필드의 짝(저장된 것 + 저장 전 편집). */
        data class Owner(val characterId: Long, val rows: List<com.novelcharacter.app.data.model.ColorOverrideRow>)

        private const val SEP = '\u001F'

        fun encodeOwnerLine(slot: String, word: String, color: String?): String = slot + SEP + word + SEP + color.orEmpty()

        /** (칸, 말, 색 — null이면 되돌림) */
        fun decodeOwnerLine(line: String): Triple<String, String, String?>? {
            val parts = line.split(SEP)
            if (parts.size != 3 || parts[1].isBlank()) return null
            return Triple(parts[0], parts[1], parts[2].ifEmpty { null })
        }

        internal fun encodeOwnerRows(rows: List<com.novelcharacter.app.data.model.ColorOverrideRow>): String =
            org.json.JSONArray().apply {
                rows.forEach { put(org.json.JSONArray().put(it.slot).put(it.wordKey).put(it.colorCode)) }
            }.toString()

        internal fun decodeOwnerRows(encoded: String?): Map<Pair<String, String>, Int> {
            if (encoded.isNullOrBlank()) return emptyMap()
            return runCatching {
                val array = org.json.JSONArray(encoded)
                buildMap {
                    for (i in 0 until array.length()) {
                        val row = array.getJSONArray(i)
                        val rgb = ColorValue.exactRgb(row.getString(2)) ?: continue
                        put(row.getString(0) to row.getString(1), rgb)
                    }
                }
            }.getOrDefault(emptyMap())
        }

        fun resultKey(fieldId: Long): String = "color_picker_" + fieldId

        fun open(
            manager: FragmentManager, field: FieldDefinition, raw: String,
            images: List<String> = emptyList(), related: Map<String, String> = emptyMap(),
            random: Boolean = false, allowName: Boolean = true, initialTarget: Int? = null, editorSnapshot: String? = null,
            savesDirectly: Boolean = false, owner: Owner? = null, resultChannel: String = resultKey(field.id)
        ) {
            val key = resultChannel
            if (manager.isStateSaved || manager.findFragmentByTag(key) != null) return
            ColorPickerSheet().apply {
                arguments = bundleOf(
                    "editor_snapshot" to editorSnapshot, "field" to field.id, "config" to field.config, "raw" to raw, "title" to field.name,
                    "images" to ArrayList(images), "random" to random, "allowName" to allowName, "savesDirectly" to savesDirectly,
                    "related" to Bundle().apply { related.forEach(::putString) }, RESULT_CHANNEL to key
                ).apply {
                    initialTarget?.let { putInt("initial_target", it) }
                    if (owner != null) {
                        putLong("owner_id", owner.characterId)
                        putString("owner_rows", encodeOwnerRows(owner.rows))
                    }
                }
            }.show(manager, key)
        }
    }
}
