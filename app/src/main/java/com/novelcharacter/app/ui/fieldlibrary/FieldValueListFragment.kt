package com.novelcharacter.app.ui.fieldlibrary

import android.content.Context
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.novelcharacter.app.NovelCharacterApp
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.FieldType
import com.novelcharacter.app.data.model.FieldValueEntry
import com.novelcharacter.app.data.model.FieldValueLibraryConfig
import com.novelcharacter.app.data.repository.FieldValueLibraryRepository
import com.novelcharacter.app.databinding.FragmentFieldValueListBinding
import com.novelcharacter.app.databinding.ItemFieldValueEntryBinding
import com.novelcharacter.app.databinding.SheetFieldValueDetailBinding
import com.novelcharacter.app.ui.character.ColorSwatchDrawable
import com.novelcharacter.app.util.MultiValueInput
import com.novelcharacter.app.util.color.ColorNames
import com.novelcharacter.app.util.color.ColorValue
import com.novelcharacter.app.util.notifyResult
import com.novelcharacter.app.util.setValidatedPositiveButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 한 필드의 값 카탈로그 화면 — 검색/정렬/필터, 직접 편집(라벨·별칭·분류·설명),
 * 이름 변경·병합·삭제(전파 확인), 사용처 드릴다운, 입력 모드 설정, AI 정리.
 */
class FieldValueListFragment : Fragment() {

    private var _binding: FragmentFieldValueListBinding? = null
    private val binding get() = _binding!!
    private val viewModel: FieldValueLibraryViewModel by viewModels()

    private var field: FieldDefinition? = null
    private var allEntries: List<FieldValueEntry> = emptyList()
    private var resolveColorName: (String) -> Int? = { null }
    private lateinit var adapter: EntryAdapter

    private var searchQuery = ""
    private var sortMode = SORT_USAGE
    // 선택 상태는 **뷰모델이 든다** — 화면이 들면 회전 한 번에 고른 값이 전부 풀린다.
    // 이름을 그대로 둔 것은 이 화면의 여러 자리가 이 두 이름을 부르기 때문이다(자리는 하나다).
    private var selectionMode: Boolean
        get() = viewModel.selectionMode
        set(value) { viewModel.selectionMode = value }
    private val selectedIds: LinkedHashSet<Long> get() = viewModel.selectedIds
    private var backCallback: androidx.activity.OnBackPressedCallback? = null

    private val prefs by lazy {
        requireContext().getSharedPreferences("field_library_ui_state", Context.MODE_PRIVATE)
    }

    /**
     * 정렬 상태를 읽는다 — **옛 설치본이 이 키에 String을 넣어 두었을 수 있다.**
     *
     * 종전에는 `FieldLibraryHomeFragment`가 같은 파일의 같은 키(`sort_mode`)를 String으로
     * 쓰고 이 화면은 Int로 읽어, 두 화면을 오가면 읽는 순간 `ClassCastException`으로 죽었다.
     * 홈 화면은 이제 `home_sort_mode`로 갈라 두었지만, **이미 잘못된 타입이 저장된 기기는
     * 갱신만으로 낫지 않는다** — 그 값이 그대로 남아 있기 때문이다.
     *
     * 그래서 잘못된 타입을 만나면 **조용히 무시하지 않고 그 자리에서 지우고** 기본값으로
     * 돌아온다(다음 실행부터는 정상 경로다). 사용자에게 알릴 것은 없다 — 유실되는 것은
     * 데이터가 아니라 정렬 선택 하나이고, 그것은 화면에 즉시 보인다.
     */
    private fun readSortMode(): Int = try {
        prefs.getInt(KEY_SORT, SORT_USAGE)
    } catch (_: ClassCastException) {
        prefs.edit().remove(KEY_SORT).apply()
        SORT_USAGE
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        _binding = FragmentFieldValueListBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        sortMode = readSortMode()

        binding.toolbar.setNavigationIcon(R.drawable.ic_arrow_back)
        binding.toolbar.setNavigationOnClickListener {
            if (selectionMode) exitSelectionMode()
            else requireActivity().onBackPressedDispatcher.onBackPressed()
        }
        // 시스템 뒤로가기도 선택 모드를 먼저 해제 — 선택 중 화면 이탈로 선택이 유실되지 않게
        backCallback = object : androidx.activity.OnBackPressedCallback(false) {
            override fun handleOnBackPressed() {
                exitSelectionMode()
            }
        }
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, backCallback!!)
        binding.toolbar.inflateMenu(R.menu.menu_field_value_list)
        binding.toolbar.setOnMenuItemClickListener { onMenuItem(it.itemId) }

        adapter = EntryAdapter()
        binding.entryRecyclerView.layoutManager = LinearLayoutManager(requireContext())
        binding.entryRecyclerView.adapter = adapter

        setupSearchAndFilters()

        val fieldDefId = arguments?.getLong("fieldDefinitionId") ?: -1L
        viewLifecycleOwner.lifecycleScope.launch {
            val fd = viewModel.getField(fieldDefId)
            if (fd == null) {
                requireActivity().onBackPressedDispatcher.onBackPressed()
                return@launch
            }
            field = fd
            val isColorField = fd.fieldType == FieldType.COLOR
            binding.toolbar.menu.findItem(R.id.action_ai_organize)?.isVisible = !isColorField
            binding.toolbar.title = fd.name
            binding.toolbar.subtitle = inputModeLabel(fd)
            // 진입 시 usageCount 최신화 (diff-only)
            viewModel.refreshUsage(fd.id)
            val dictionary = if (isColorField) {
                val app = requireActivity().application as NovelCharacterApp
                withContext(Dispatchers.IO) { app.colorPackRepository.dictionary }
            } else null
            viewModel.entriesLive(fd.id).observe(viewLifecycleOwner) { entries ->
                allEntries = entries
                if (isColorField) resolveColorName = ColorNames.resolver(entries, dictionary)
                render()
            }
        }

        binding.fabAddValue.setOnClickListener { showAddDialog() }

        // 말에 색 짝짓기 — 색 고르기 창의 결과(회전 뒤에도 이 화면에 닿게 뷰 수명에 잇는다).
        childFragmentManager.setFragmentResultListener(
            com.novelcharacter.app.ui.character.ColorPickerSheet.resultKey(fieldDefId), viewLifecycleOwner
        ) { _, bundle ->
            onWordColorPicked(bundle.getString(com.novelcharacter.app.ui.character.ColorPickerSheet.RESULT_VALUE).orEmpty())
        }

        // AI 정리의 유료 응답은 ViewModel이 든다 — **여기서 잇지 않으면 회전 뒤 되살아난
        // 화면에 그 응답이 닿지 못하고, 사용자는 결제한 제안을 다시 볼 길이 없다**(R-38 · B-155).
        AiOrganizeSheet.observe(this, viewModel)

        viewModel.result.observe(viewLifecycleOwner) { r ->
            r?.let {
                notifyResult(it)
                viewModel.clearResult()
            }
        }
    }

    // ===== 목록 렌더 =====

    private fun setupSearchAndFilters() {
        var searchJob: Job? = null
        binding.searchEdit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {
                searchJob?.cancel()
                searchJob = viewLifecycleOwner.lifecycleScope.launch {
                    delay(300)
                    searchQuery = s.toString()
                    render()
                }
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        listOf(binding.chipIncludeUnused, binding.chipIncludeHidden, binding.chipUncategorizedOnly)
            .forEach { chip -> chip.setOnCheckedChangeListener { _, _ -> render() } }
    }

    private fun render() {
        if (_binding == null) return
        var list = allEntries
        if (!binding.chipIncludeUnused.isChecked) list = list.filter { it.usageCount > 0 }
        if (!binding.chipIncludeHidden.isChecked) list = list.filter { !it.isHidden }
        if (binding.chipUncategorizedOnly.isChecked) list = list.filter { it.category.isBlank() }
        if (searchQuery.isNotBlank()) {
            list = list.filter { e ->
                e.value.contains(searchQuery, true) ||
                    e.displayLabel.contains(searchQuery, true) ||
                    e.category.contains(searchQuery, true) ||
                    e.aliases().any { it.contains(searchQuery, true) }
            }
        }
        list = when (sortMode) {
            SORT_NAME -> list.sortedBy { it.value }
            SORT_UPDATED -> list.sortedByDescending { it.updatedAt }
            else -> list.sortedWith(compareByDescending<FieldValueEntry> { it.usageCount }.thenBy { it.value })
        }
        adapter.submit(list)
        binding.emptyText.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
    }

    // ===== 메뉴 =====

    private fun onMenuItem(id: Int): Boolean {
        val fd = field ?: return false
        when (id) {
            R.id.action_merge_selected -> startMergeFlow(fd)
            R.id.action_ai_organize -> {
                if (fd.fieldType == FieldType.COLOR) return false
                AiOrganizeSheet.show(this, fd, viewModel)
            }
            R.id.action_sort -> showSortDialog()
            R.id.action_input_mode -> showInputModeDialog(fd)
            R.id.action_prune_unused -> showPruneDialog(fd)
            else -> return false
        }
        return true
    }

    private fun showSortDialog() {
        val labels = arrayOf(
            getString(R.string.field_library_sort_usage),
            getString(R.string.field_library_sort_name),
            getString(R.string.field_library_sort_updated)
        )
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.field_library_menu_sort)
            .setSingleChoiceItems(labels, sortMode) { dialog, which ->
                sortMode = which
                prefs.edit().putInt(KEY_SORT, which).apply()
                render()
                dialog.dismiss()
            }
            .show()
    }

    private fun inputModeLabel(fd: FieldDefinition): String {
        return when (FieldValueLibraryConfig.fromConfig(fd.config).inputMode) {
            FieldValueLibraryConfig.MODE_FREE -> getString(R.string.field_library_input_mode_free)
            FieldValueLibraryConfig.MODE_RESTRICTED -> getString(R.string.field_library_input_mode_restricted)
            else -> getString(R.string.field_library_input_mode_suggest)
        }.substringBefore(" —")
    }

    private fun showInputModeDialog(fd: FieldDefinition) {
        val modes = FieldValueLibraryConfig.MODES
        val labels = arrayOf(
            getString(R.string.field_library_input_mode_suggest),
            getString(R.string.field_library_input_mode_free),
            getString(R.string.field_library_input_mode_restricted)
        )
        val current = modes.indexOf(FieldValueLibraryConfig.fromConfig(fd.config).inputMode)
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(getString(R.string.field_library_input_mode_title, fd.name))
            .setSingleChoiceItems(labels, current) { dialog, which ->
                val mode = modes[which]
                if (mode == FieldValueLibraryConfig.MODE_RESTRICTED && allEntries.isEmpty()) {
                    // 변수 제어: 허용 값 0개인 제한 모드는 모든 입력을 막는다 — 사유를 알리고 진행은 허용
                    //
                    // **할 일은 `detail`로 넘긴다.** 요약 한 줄에 사유와 처방을 다 담으면
                    // 스낵바가 두 줄에서 잘려 처방이 사라진다(같은 문구를 쓰는 형제 자리가
                    // 토스트에서 그렇게 잘렸다 — 2026.11.07 S3 관찰). `detail`이 있으면
                    // [상세]로 전문을 볼 수 있다(ResultNotify 규약).
                    notifyResult(com.novelcharacter.app.util.OpResult.failure(
                        com.novelcharacter.app.util.OpResult.CAT_FIELD_LIBRARY,
                        getString(R.string.field_library_restricted_no_values),
                        getString(R.string.field_library_restricted_no_values_how)))
                }
                viewModel.setInputMode(fd, mode) { updated ->
                    field = updated
                    if (_binding != null) binding.toolbar.subtitle = inputModeLabel(updated)
                }
                dialog.dismiss()
            }
            .show()
    }

    private fun showPruneDialog(fd: FieldDefinition) {
        viewLifecycleOwner.lifecycleScope.launch {
            val count = viewModel.countPrunable(fd)
            if (count == 0) {
                notifyResult(com.novelcharacter.app.util.OpResult.success(
                    com.novelcharacter.app.util.OpResult.CAT_FIELD_LIBRARY,
                    getString(R.string.field_library_prune_none)))
                return@launch
            }
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.field_library_menu_prune)
                .setMessage(getString(R.string.field_library_prune_confirm, count))
                .setPositiveButton(R.string.delete) { _, _ -> viewModel.pruneUnused(fd) }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
    }

    // ===== 값 추가 =====

    private fun showAddDialog() {
        val fd = field ?: return
        val input = TextInputEditText(requireContext()).apply {
            hint = getString(R.string.field_library_value_hint)
        }
        val container = android.widget.FrameLayout(requireContext()).apply {
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, 0, pad, 0)
            addView(input)
        }
        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(getString(R.string.field_library_add_title, fd.name))
            .setView(container)
            .setPositiveButton(R.string.save, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.setValidatedPositiveButton {
            val value = input.text.toString().trim()
            if (value.isEmpty()) return@setValidatedPositiveButton false
            // 비동기 검증: 중복이면 다이얼로그를 유지한 채 오류 표시, 성공 시에만 닫는다
            viewModel.addValue(fd, value,
                onAdded = { if (dialog.isShowing) dialog.dismiss() },
                onDuplicate = { message ->
                    if (dialog.isShowing) input.error = message
                    else notifyResult(com.novelcharacter.app.util.OpResult.failure(
                        com.novelcharacter.app.util.OpResult.CAT_FIELD_LIBRARY, message))
                })
            false
        }
        dialog.show()
    }

    // ===== 선택/병합 =====

    private fun enterSelectionMode(initial: FieldValueEntry) {
        selectionMode = true
        selectedIds.clear()
        selectedIds.add(initial.id)
        backCallback?.isEnabled = true
        binding.toolbar.menu.findItem(R.id.action_merge_selected)?.isVisible = true
        binding.toolbar.title = getString(R.string.field_library_select_mode_hint)
        adapter.notifyDataSetChanged()
    }

    private fun exitSelectionMode() {
        selectionMode = false
        selectedIds.clear()
        backCallback?.isEnabled = false
        binding.toolbar.menu.findItem(R.id.action_merge_selected)?.isVisible = false
        binding.toolbar.title = field?.name ?: ""
        adapter.notifyDataSetChanged()
    }

    private fun startMergeFlow(fd: FieldDefinition) {
        val selected = allEntries.filter { it.id in selectedIds }
        if (selected.size < 2) return
        val labels = selected.map { "${it.value} (${getString(R.string.field_library_usage_count, it.usageCount)})" }
            .toTypedArray()
        var targetIndex = selected.indices.maxByOrNull { selected[it].usageCount } ?: 0
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.field_library_merge_target_title)
            .setSingleChoiceItems(labels, targetIndex) { _, which -> targetIndex = which }
            .setPositiveButton(R.string.field_library_menu_merge) { _, _ ->
                val target = selected[targetIndex]
                val sources = selected.filter { it.id != target.id }
                confirmMerge(fd, target, sources)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun confirmMerge(fd: FieldDefinition, target: FieldValueEntry, sources: List<FieldValueEntry>) {
        viewLifecycleOwner.lifecycleScope.launch {
            val tokens = sources.flatMap { listOf(it.value) + it.aliases() }.toSet()
            val preview = viewModel.previewPropagation(fd, tokens)
            val message = getString(
                R.string.field_library_merge_confirm, sources.size, target.value,
                getString(R.string.field_library_propagation_message,
                    preview.characterValues, preview.eventValues, preview.stateChanges,
                    preview.novelValues)
            ) + joinNoticeIfMulti(fd) + requireContext().unattributedHistoryLine(preview)
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.field_library_menu_merge)
                .setMessage(message)
                .setPositiveButton(R.string.field_library_menu_merge) { _, _ ->
                    viewModel.mergeValues(fd, target.id, sources.map { it.id })
                    exitSelectionMode()
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
    }

    private fun joinNoticeIfMulti(fd: FieldDefinition): String =
        if (com.novelcharacter.app.util.FieldValueTokenizer.isMultiToken(fd))
            getString(R.string.field_library_propagation_join_notice) else ""

    // ===== 상세 시트 =====

    private fun showDetailSheet(entry: FieldValueEntry) {
        val fd = field ?: return
        val sheet = BottomSheetDialog(requireContext())
        val sb = SheetFieldValueDetailBinding.inflate(layoutInflater)
        sheet.setContentView(sb.root)

        sb.valueTitle.text = entry.value
        sb.usageSummary.text = listOfNotNull(
            getString(R.string.field_library_usage_count, entry.usageCount),
            entry.source.takeIf { it != FieldValueEntry.SOURCE_AUTO },
            getString(R.string.field_library_meta_hidden).takeIf { entry.isHidden }
        ).joinToString(" · ")
        sb.editDisplayLabel.setText(entry.displayLabel)
        sb.editCategory.setText(entry.category)
        sb.editAliases.setText(MultiValueInput.format(entry.aliases()))
        sb.editDescription.setText(entry.description)
        sb.switchHidden.isChecked = entry.isHidden

        // 카테고리 자동완성 — 같은 필드의 기존 카테고리 제안 (일관 분류 유도)
        val categories = allEntries.map { it.category }.filter { it.isNotBlank() }.distinct().sorted()
        if (categories.isNotEmpty()) {
            sb.editCategory.setAdapter(android.widget.ArrayAdapter(
                requireContext(), android.R.layout.simple_dropdown_item_1line, categories))
        }

        sb.btnSave.setOnClickListener {
            val aliases = MultiValueInput.parse(sb.editAliases.text.toString())
            val updated = entry.copy(
                displayLabel = sb.editDisplayLabel.text.toString().trim(),
                category = sb.editCategory.text.toString().trim(),
                description = sb.editDescription.text.toString().trim(),
                aliasesJson = FieldValueEntry.aliasesToJson(aliases),
                isHidden = sb.switchHidden.isChecked
            )
            // 별칭 충돌은 시트를 유지한 채 입력 필드에 표시 — 편집 내용이 조용히 유실되지 않게 한다
            viewModel.saveEntry(updated,
                onSaved = { if (sheet.isShowing) sheet.dismiss() },
                onAliasConflict = { message ->
                    if (sheet.isShowing) {
                        sb.editAliases.error = message
                    } else {
                        notifyResult(com.novelcharacter.app.util.OpResult.failure(
                            com.novelcharacter.app.util.OpResult.CAT_FIELD_LIBRARY, message))
                    }
                })
        }
        bindWordColor(sb, sheet, fd, entry)
        sb.btnRename.setOnClickListener {
            sheet.dismiss()
            showRenameDialog(fd, entry)
        }
        sb.btnUsage.setOnClickListener {
            sheet.dismiss()
            showUsageDialog(fd, entry)
        }
        sb.btnDelete.setOnClickListener {
            sheet.dismiss()
            showDeleteDialog(fd, entry)
        }
        sheet.show()
    }

    /**
     * **말에 색 짝짓기** (2026.12.05 사용자 요청) — 색상 필드에서 글자로 적은 값(`금발`·`물빛 푸른색`)에
     * 사용자가 색을 정한다. 글자는 그대로 두고, 견본·통계·색 검색이 그 색으로 읽는다.
     * 값이 색 코드인 엔트리는 그 값이 곧 색이라 이 줄을 보이지 않는다(이름은 표시명 칸이 든다).
     */
    private fun bindWordColor(sb: SheetFieldValueDetailBinding, sheet: BottomSheetDialog, fd: FieldDefinition, entry: FieldValueEntry) {
        if (fd.fieldType != FieldType.COLOR || ColorValue.exactRgb(entry.value) != null) return
        sb.colorRow.visibility = View.VISIBLE
        val own = ColorNames.wordColor(entry)
        val shown: ColorValue
        sb.colorStatus.text = if (own != null) {
            shown = ColorValue.Exact(entry.colorCode.orEmpty(), own)
            getString(R.string.color_word_status_set, ColorValue.format(own))
        } else {
            shown = ColorValue.parse(entry.value, resolveColorName)
            if (shown is ColorValue.Approximate) getString(R.string.color_word_status_dictionary)
            else getString(R.string.color_word_status_none)
        }
        val swatch = ColorSwatchDrawable.of(requireContext(), shown)?.apply {
            val size = (18 * resources.displayMetrics.density).toInt()
            setBounds(0, 0, size, size)
        }
        sb.colorStatus.setCompoundDrawablesRelative(swatch, null, null, null)
        sb.btnClearColor.visibility = if (own != null) View.VISIBLE else View.GONE
        sb.btnPickColor.setOnClickListener {
            sheet.dismiss()
            viewModel.pendingColorEntryId = entry.id
            com.novelcharacter.app.ui.character.ColorPickerSheet.open(
                childFragmentManager, fd.copy(config = singleColorConfig(fd.config)),
                raw = own?.let(ColorValue::format).orEmpty(), allowName = false, savesDirectly = true
            )
        }
        sb.btnClearColor.setOnClickListener {
            sheet.dismiss()
            viewModel.setWordColor(fd, entry, null)
        }
        bindOwnerColors(sb, sheet, fd, entry)
    }

    /**
     * 이 말에 따로 색을 붙인 주인들(설계 6-3) — 한 줄로 수를 보이고, 누르면 주인·색 목록과 지우기를 연다.
     * 없으면 줄을 보이지 않는다.
     */
    private fun bindOwnerColors(sb: SheetFieldValueDetailBinding, sheet: BottomSheetDialog, fd: FieldDefinition, entry: FieldValueEntry) {
        val listLabel = when (fd.entityType) {
            FieldDefinition.ENTITY_EVENT -> R.string.color_owner_list_event
            FieldDefinition.ENTITY_NOVEL -> R.string.color_owner_list_novel
            else -> R.string.color_owner_list_character
        }
        viewModel.loadOwnerColors(fd, entry.value) { items ->
            if (items.isEmpty() || !sheet.isShowing || !isAdded) return@loadOwnerColors
            val count = items.map { it.ownerId }.distinct().size
            sb.colorRow.addView(com.google.android.material.button.MaterialButton(
                requireContext(), null, com.google.android.material.R.attr.borderlessButtonStyle
            ).apply {
                text = getString(listLabel, count)
                setOnClickListener {
                    sheet.dismiss()
                    showOwnerColorList(fd, entry, getString(listLabel, count), items)
                }
            })
        }
    }

    private fun showOwnerColorList(
        fd: FieldDefinition, entry: FieldValueEntry, title: String,
        items: List<com.novelcharacter.app.data.repository.FieldValueLibraryRepository.OwnerColorItem>
    ) {
        val context = requireContext()
        val density = resources.displayMetrics.density
        val pad = (16 * density).toInt()
        val list = android.widget.LinearLayout(context).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            addView(android.widget.TextView(context).apply {
                setText(R.string.color_owner_list_hint)
                textSize = 12f
            })
        }
        var dialog: androidx.appcompat.app.AlertDialog? = null
        for (item in items) {
            list.addView(android.widget.LinearLayout(context).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                addView(android.widget.TextView(context).apply {
                    val name = item.ownerName.ifBlank { "#" + item.ownerId }
                    text = listOfNotNull(name, item.slot.takeIf { it.isNotEmpty() }, item.colorCode).joinToString(" · ")
                    val size = (18 * density).toInt()
                    val swatch = ColorSwatchDrawable.of(context, ColorValue.parse(item.colorCode))?.apply { setBounds(0, 0, size, size) }
                    setCompoundDrawablesRelative(swatch, null, null, null)
                    compoundDrawablePadding = (6 * density).toInt()
                }, android.widget.LinearLayout.LayoutParams(0, -2, 1f))
                addView(com.google.android.material.button.MaterialButton(
                    context, null, com.google.android.material.R.attr.borderlessButtonStyle
                ).apply {
                    setText(R.string.color_owner_delete)
                    setOnClickListener {
                        isEnabled = false
                        viewModel.deleteOwnerColor(fd, item) {
                            dialog?.dismiss()
                            val rest = items - item
                            if (rest.isNotEmpty() && isAdded) showOwnerColorList(fd, entry, title, rest)
                        }
                    }
                })
            })
        }
        dialog = MaterialAlertDialogBuilder(context)
            .setTitle(entry.value + " · " + title)
            .setView(com.novelcharacter.app.util.cappedScrollView(context).apply { addView(list) })
            .setPositiveButton(R.string.close, null)
            .show()
    }

    /** 색 고르기 창은 색 하나를 고르게 한다 — 필드가 여러 색·칸 방식이어도 짝은 한 색이다. */
    private fun singleColorConfig(config: String): String {
        val json = runCatching { org.json.JSONObject(config) }.getOrElse { org.json.JSONObject() }
        com.novelcharacter.app.data.model.ColorFieldConfig.fromConfig(config)
            .copy(mode = com.novelcharacter.app.data.model.ColorFieldConfig.Mode.SINGLE, slots = emptyList())
            .writeTo(json)
        return json.toString()
    }

    /**
     * 고른 결과를 짝으로 적는다. 창은 이름(`파랑`)이나 글자 그대로를 돌려줄 수도 있다 —
     * 이름이면 그 대표색을 적고, 색으로 읽을 수 없으면 적지 않고 알린다(조용히 버리지 않는다).
     */
    private fun onWordColorPicked(raw: String) {
        val fd = field ?: return
        val entryId = viewModel.pendingColorEntryId ?: return
        viewModel.pendingColorEntryId = null
        val entry = allEntries.firstOrNull { it.id == entryId } ?: return
        val rgb = when (val picked = ColorValue.parse(raw, resolveColorName)) {
            is ColorValue.Exact -> picked.rgb
            is ColorValue.Approximate -> picked.rgb
            is ColorValue.Unreadable -> null
        }
        if (rgb == null) {
            notifyResult(com.novelcharacter.app.util.OpResult.failure(
                com.novelcharacter.app.util.OpResult.CAT_FIELD_LIBRARY, getString(R.string.color_word_not_a_color, raw)))
            return
        }
        viewModel.setWordColor(fd, entry, ColorValue.format(rgb))
    }

    private fun showRenameDialog(fd: FieldDefinition, entry: FieldValueEntry) {
        val layout = LayoutInflater.from(requireContext())
            .inflate(R.layout.dialog_field_value_rename, null)
        val input = layout.findViewById<EditText>(R.id.editNewValue)
        val keepAlias = layout.findViewById<CheckBox>(R.id.checkKeepAlias)
        input.setText(entry.value)
        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.field_library_rename_title)
            .setView(layout)
            .setPositiveButton(R.string.field_library_rename, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.setValidatedPositiveButton {
            val newValue = input.text.toString().trim()
            if (newValue.isEmpty() || newValue == entry.value) return@setValidatedPositiveButton false
            confirmRename(fd, entry, newValue, keepAlias.isChecked)
            true
        }
        dialog.show()
    }

    private fun confirmRename(fd: FieldDefinition, entry: FieldValueEntry, newValue: String, keepAlias: Boolean) {
        viewLifecycleOwner.lifecycleScope.launch {
            val preview = viewModel.previewPropagation(fd, setOf(entry.value))
            val message = getString(R.string.field_library_propagation_message,
                preview.characterValues, preview.eventValues, preview.stateChanges,
                preview.novelValues) +
                joinNoticeIfMulti(fd) +
                (if (preview.whitespaceNormalized > 0)
                    getString(R.string.field_library_propagation_whitespace) else "") +
                requireContext().unattributedHistoryLine(preview)
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("'${entry.value}' → '$newValue'")
                .setMessage(message)
                .setPositiveButton(R.string.field_library_rename) { _, _ ->
                    viewModel.renameValue(fd, entry, newValue, keepAlias) { conflict ->
                        // 이미 존재하는 값 → 병합 제안 (변수 제어: 막다른 길 대신 교정 경로)
                        MaterialAlertDialogBuilder(requireContext())
                            .setMessage(getString(R.string.field_library_rename_conflict_merge, conflict.value))
                            .setPositiveButton(R.string.field_library_menu_merge) { _, _ ->
                                confirmMerge(fd, conflict, listOf(entry))
                            }
                            .setNegativeButton(R.string.cancel, null)
                            .show()
                    }
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
    }

    private fun showUsageDialog(fd: FieldDefinition, entry: FieldValueEntry) {
        viewLifecycleOwner.lifecycleScope.launch {
            val usage = viewModel.usageDrilldown(fd, entry)
            val lines = buildList {
                if (usage.characters.isNotEmpty()) {
                    add(getString(R.string.field_library_usage_characters, usage.characters.size))
                    usage.characters.take(30).forEach { add("  · ${it.displayName}") }
                    if (usage.characters.size > 30) add("  · … 외 ${usage.characters.size - 30}명")
                }
                if (usage.events.isNotEmpty()) {
                    add(getString(R.string.field_library_usage_events, usage.events.size))
                    usage.events.take(15).forEach { add("  · ${it.getFormattedDate()} ${it.description}") }
                    if (usage.events.size > 15) add("  · … 외 ${usage.events.size - 15}건")
                }
                if (usage.novels.isNotEmpty()) {
                    add(getString(R.string.field_library_usage_novels, usage.novels.size))
                    usage.novels.take(15).forEach { add("  · ${it.title}") }
                    if (usage.novels.size > 15) add("  · … 외 ${usage.novels.size - 15}개")
                }
                if (usage.stateChangeCount > 0) {
                    add(getString(R.string.field_library_usage_state_changes, usage.stateChangeCount))
                }
            }
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(getString(R.string.field_library_usage_title, entry.display()))
                .setMessage(if (lines.isEmpty()) getString(R.string.field_library_usage_empty)
                    else lines.joinToString("\n"))
                .setPositiveButton(R.string.confirm, null)
                .show()
        }
    }

    private fun showDeleteDialog(fd: FieldDefinition, entry: FieldValueEntry) {
        viewLifecycleOwner.lifecycleScope.launch {
            val tokens = setOf(entry.value) + entry.aliases()
            val preview = viewModel.previewPropagation(fd, tokens)
            // **백업 범위를 사실대로 말한다**(R-4 — 동의는 사실 위에서만 성립한다).
            // 파괴는 네 종류를 건드리는데 휴지통 스냅샷은 캐릭터 축(값·이력)만 든다 —
            // 사건·작품 값은 되살릴 자리가 없다(그 축의 되돌리기 경로가 아직 없다).
            // 그래서 그 둘이 실제로 걸릴 때만 한 줄을 덧붙인다(0건이면 군더더기다).
            val withData = buildString {
                append(
                    getString(
                        R.string.field_library_delete_with_data,
                        preview.characterValues, preview.eventValues, preview.stateChanges,
                        preview.novelValues
                    )
                )
                if (preview.eventValues + preview.novelValues > 0) {
                    append(getString(R.string.field_library_delete_no_backup))
                }
                append(requireContext().unattributedHistoryLine(preview))
            }
            val options = arrayOf(getString(R.string.field_library_delete_entry_only), withData)
            var choice = 0
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(getString(R.string.field_library_delete_title, entry.value))
                .setSingleChoiceItems(options, 0) { _, which -> choice = which }
                .setPositiveButton(R.string.delete) { _, _ ->
                    viewModel.deleteEntry(fd, entry, alsoClearData = choice == 1)
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    // ===== 어댑터 =====

    private inner class EntryAdapter : RecyclerView.Adapter<EntryAdapter.Holder>() {
        private val items = mutableListOf<FieldValueEntry>()

        fun submit(newItems: List<FieldValueEntry>) {
            items.clear()
            items.addAll(newItems)
            notifyDataSetChanged()
        }

        inner class Holder(val b: ItemFieldValueEntryBinding) : RecyclerView.ViewHolder(b.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(ItemFieldValueEntryBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun getItemCount() = items.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val e = items[position]
            val b = holder.b
            b.valueText.text = if (e.displayLabel.isNotBlank()) "${e.value} → ${e.displayLabel}" else e.value
            b.valueText.alpha = if (e.isHidden) 0.5f else 1f
            val sample = if (field?.fieldType == FieldType.COLOR) {
                val value = ColorValue.parse(e.value, resolveColorName)
                ColorSwatchDrawable.of(b.root.context, value)?.apply {
                    val size = (16 * b.root.resources.displayMetrics.density).toInt()
                    setBounds(0, 0, size, size)
                }
            } else null
            b.valueText.compoundDrawablePadding = (6 * b.root.resources.displayMetrics.density).toInt()
            b.valueText.setCompoundDrawablesRelative(sample, null, null, null)
            b.metaText.text = buildList {
                if (e.category.isNotBlank()) add(e.category)
                val aliasCount = e.aliases().size
                if (aliasCount > 0) add(getString(R.string.field_library_meta_alias_count, aliasCount))
                if (e.isHidden) add(getString(R.string.field_library_meta_hidden))
                if (e.source != FieldValueEntry.SOURCE_AUTO) add(e.source)
                if (e.description.isNotBlank()) add(e.description)
            }.joinToString(" · ")
            b.metaText.visibility = if (b.metaText.text.isBlank()) View.GONE else View.VISIBLE
            b.usageText.text = getString(R.string.field_library_usage_count, e.usageCount)

            b.selectCheckBox.visibility = if (selectionMode) View.VISIBLE else View.GONE
            b.selectCheckBox.setOnCheckedChangeListener(null)
            b.selectCheckBox.isChecked = e.id in selectedIds
            b.selectCheckBox.setOnCheckedChangeListener { _, checked ->
                if (checked) selectedIds.add(e.id) else selectedIds.remove(e.id)
            }

            b.root.setOnClickListener {
                if (selectionMode) {
                    b.selectCheckBox.isChecked = !b.selectCheckBox.isChecked
                } else {
                    showDetailSheet(e)
                }
            }
            b.root.setOnLongClickListener {
                if (!selectionMode) enterSelectionMode(e)
                true
            }
        }
    }

    companion object {
        private const val KEY_SORT = "sort_mode"
        private const val SORT_USAGE = 0
        private const val SORT_NAME = 1
        private const val SORT_UPDATED = 2
    }
}
