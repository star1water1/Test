package com.novelcharacter.app.ui.character

import android.content.Context
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import android.os.Bundle
import android.view.LayoutInflater
import java.util.Collections
import android.view.View
import android.widget.ArrayAdapter
import android.widget.AutoCompleteTextView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavController
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.slider.Slider
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.novelcharacter.app.R
import com.novelcharacter.app.util.DetailListSort
import com.novelcharacter.app.util.RelationshipLabels
import com.novelcharacter.app.util.navigateSafe
import com.novelcharacter.app.util.dismissSafely
import com.novelcharacter.app.util.setValidatedPositiveButton
import com.novelcharacter.app.util.showInlineError
import com.novelcharacter.app.data.model.Character
import com.novelcharacter.app.data.model.CharacterRelationship
import com.novelcharacter.app.data.model.CharacterRelationshipChange
import com.novelcharacter.app.databinding.SectionCharacterRelationshipsBinding
import com.novelcharacter.app.ui.adapter.RelationshipAdapter
import com.novelcharacter.app.ui.adapter.RelationshipDisplayItem
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import com.novelcharacter.app.ui.common.setAdapterWithRowLimit

class RelationshipHelper(
    private val binding: SectionCharacterRelationshipsBinding,
    private val viewModel: CharacterViewModel,
    private val viewLifecycleOwner: LifecycleOwner,
    private val characterId: Long,
    private val contextGetter: () -> Context,
    private val getString: (Int) -> String,
    private val getFormattedString: (Int, Array<out Any>) -> String,
    private val navController: () -> NavController,
    private val isBindingAlive: () -> Boolean = { true },
    /**
     * 줄을 짧게 눌렀을 때 상대 캐릭터의 상세로 넘어가는가.
     *
     * 캐릭터 **편집** 화면에서는 끈다 — 저장하지 않은 폼을 두고 다른 캐릭터로 넘어가게 되기 때문이다
     * (`navigateSafe`가 출발지가 상세가 아니면 그냥 무시해서, 켜 두면 눌러도 반응이 없는 줄이 된다).
     * 끄면 짧게 눌러도 길게 누른 것과 같은 선택지(편집·관계 변화·삭제)가 뜬다.
     */
    private val openOtherOnTap: Boolean = true
) {
    private lateinit var relationshipAdapter: RelationshipAdapter
    private var relationshipJob: Job? = null
    private var currentRelationships: List<CharacterRelationship> = emptyList()
    private var currentDisplayItems: MutableList<RelationshipDisplayItem> = mutableListOf()

    /**
     * 보기 정렬(B-85). 기본은 저장된 수동 순서이며, **그때만 드래그 재정렬이 열린다** —
     * 정렬된 화면에서 드래그를 허용하면 그 위치가 그대로 `displayOrder`로 저장되어
     * 사용자가 손으로 잡아 둔 순서가 지워지기 때문이다(판정 근거는 `DetailListSort`).
     */
    private var sortMode = DetailListSort.RelationshipMode.MANUAL

    /** 정렬 적용 전의 순서 = DB의 `displayOrder` 순서. 저장은 언제나 이 목록을 기준으로 한다. */
    private var manualOrderItems: List<RelationshipDisplayItem> = emptyList()

    fun setup() {
        relationshipAdapter = RelationshipAdapter(
            onClick = { item ->
                if (openOtherOnTap) {
                    val bundle = Bundle().apply { putLong("characterId", item.otherCharacterId) }
                    navController().navigateSafe(R.id.characterDetailFragment, R.id.characterDetailFragment, bundle)
                } else {
                    showRelationshipOptionsDialog(item)
                }
            },
            onLongClick = { item ->
                showRelationshipOptionsDialog(item)
            }
        )
        binding.relationshipsRecyclerView.layoutManager = LinearLayoutManager(contextGetter())
        binding.relationshipsRecyclerView.adapter = relationshipAdapter

        // 드래그앤드롭 정렬
        val touchHelper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0
        ) {
            // 비기본 정렬에서는 드래그 자체를 닫는다. onMove에서 막으면 항목이 손에 붙었다가
            // 제자리로 튀어 "되는데 안 먹는" 것처럼 보이므로, 잡히지도 않게 하는 쪽이 정직하다.
            override fun getDragDirs(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder
            ): Int = if (sortMode.allowsManualReorder) super.getDragDirs(recyclerView, viewHolder) else 0

            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ): Boolean {
                val from = viewHolder.bindingAdapterPosition
                val to = target.bindingAdapterPosition
                if (from < 0 || to < 0 || from >= currentDisplayItems.size || to >= currentDisplayItems.size) return false
                Collections.swap(currentDisplayItems, from, to)
                relationshipAdapter.submitList(currentDisplayItems.toList())
                return true
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {}

            override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
                super.clearView(recyclerView, viewHolder)
                // 드래그 종료 시 순서를 DB에 저장
                saveDisplayOrder()
            }
        })
        touchHelper.attachToRecyclerView(binding.relationshipsRecyclerView)

        binding.btnAddRelationship.setOnClickListener {
            showAddRelationshipDialog()
        }
        sortMode = CharacterDetailSortPrefs.relationshipMode(contextGetter())
        binding.btnSortRelationships.setOnClickListener { showSortMenu(it) }
        updateSortUi()
    }

    // ── 보기 정렬(B-85) ──

    private fun showSortMenu(anchor: View) {
        val context = try { contextGetter() } catch (_: Exception) { return }
        val modes = DetailListSort.RelationshipMode.values()
        android.widget.PopupMenu(context, anchor).apply {
            modes.forEachIndexed { i, m -> menu.add(0, i, i, sortLabelRes(m)) }
            setOnMenuItemClickListener { item ->
                sortMode = modes[item.itemId]
                CharacterDetailSortPrefs.setRelationshipMode(context, sortMode)
                updateSortUi()
                render()
                true
            }
            show()
        }
    }

    private fun updateSortUi() {
        binding.btnSortRelationships.setText(sortLabelRes(sortMode))
        // 드래그가 닫힌 사유와 되돌릴 길을 함께 보여 준다 — 잠근 사실만 알면 "왜 안 되지"가 남는다.
        binding.textRelationshipSortNote.visibility =
            if (sortMode.allowsManualReorder) View.GONE else View.VISIBLE
    }

    private fun sortLabelRes(mode: DetailListSort.RelationshipMode): Int = when (mode) {
        // 캐릭터 목록의 수동 정렬과 같은 라벨을 쓴다 — 드래그로 순서를 잡는 목록이 둘뿐인데
        // 서로 다른 이름을 쓰면 같은 것을 다른 것으로 읽는다(sort_default_order는 정렬이 없는 화면의 말이다).
        DetailListSort.RelationshipMode.MANUAL -> R.string.sort_manual
        DetailListSort.RelationshipMode.NAME -> R.string.sort_name
        DetailListSort.RelationshipMode.INTENSITY -> R.string.sort_intensity
        DetailListSort.RelationshipMode.TYPE -> R.string.sort_relationship_type
    }

    /**
     * 화면 다시 그리기 — 저장 순서([manualOrderItems])는 그대로 두고 보이는 순서만 만든다.
     * 정렬을 바꿔도 DB를 읽지 않는다(원칙 04) — 재정렬은 보기 설정이지 데이터 변경이 아니다.
     */
    private fun render() {
        val cmp = DetailListSort.relationships<RelationshipDisplayItem>(
            sortMode, { it.otherCharacterName }, { it.intensity }, { it.relationshipType }
        )
        val shown = if (cmp == null) manualOrderItems else manualOrderItems.sortedWith(cmp)
        // 드래그가 열린 기본 순서에서만 이 목록이 저장 대상이 된다(getDragDirs가 그것을 보장).
        currentDisplayItems = shown.toMutableList()
        relationshipAdapter.submitList(shown)
        if (!isBindingAlive()) return
        binding.textNoRelationships.visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
        binding.relationshipsRecyclerView.visibility = if (shown.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun saveDisplayOrder() {
        // 보기 정렬 중에는 저장하지 않는다 — 그때 화면 순서는 저장 순서가 아니라 정렬 결과이고,
        // 그대로 쓰면 사용자가 손으로 잡아 둔 순서를 덮어 버린다. getDragDirs가 이미 드래그를
        // 닫아 두었지만 **쓰는 자리에서 한 번 더** 막는다 — 순서 유실은 되돌릴 방법이 없다.
        if (!sortMode.allowsManualReorder) return
        val updatedRelationships = currentDisplayItems.mapIndexedNotNull { index, displayItem ->
            currentRelationships.find { it.id == displayItem.relationshipId }
                ?.copy(displayOrder = index)
        }
        if (updatedRelationships.isNotEmpty()) {
            viewModel.updateRelationshipOrders(updatedRelationships)
        }
    }

    fun observe() {
        viewModel.getRelationshipsForCharacter(characterId).observe(viewLifecycleOwner) { relationships ->
            relationshipJob?.cancel()
            relationshipJob = viewLifecycleOwner.lifecycleScope.launch {
                currentRelationships = relationships
                val displayItems = relationships.mapNotNull { rel ->
                    val otherId = if (rel.characterId1 == characterId) rel.characterId2 else rel.characterId1
                    val otherChar = viewModel.getCharacterByIdSuspend(otherId)
                    if (otherChar != null) {
                        RelationshipDisplayItem(
                            relationshipId = rel.id,
                            otherCharacterName = otherChar.name,
                            otherCharacterId = otherId,
                            relationshipType = rel.relationshipType,
                            description = rel.description,
                            intensity = rel.intensity,
                            isBidirectional = rel.isBidirectional,
                            // **방향을 돌리는 자리는 여기 하나다** — 저장은 캐릭터1/캐릭터2
                            // 축이고 목록은 보고 있는 캐릭터 축이다(`RelationshipLabels`).
                            labelSummary = RelationshipLabels.summary(
                                RelationshipLabels.orient(
                                    rel.labelFrom1, rel.labelFrom2,
                                    viewerIsFirst = rel.characterId1 == characterId
                                )
                            )
                        )
                    } else null
                }
                // DAO가 준 순서(displayOrder)가 곧 저장 순서다 — 정렬은 이 목록을 건드리지 않는다.
                manualOrderItems = displayItems
                render()
            }
        }
    }

    fun cancelJob() {
        relationshipJob?.cancel()
        relationshipJob = null
    }

    /**
     * **호칭 구역 한 벌** (2026.11.29) — 추가 창과 편집 창이 **같은 배선**을 쓴다.
     *
     * 두 창이 각자 배선하면 한쪽에만 추천이 붙거나 방향이 한쪽에서만 뒤집히는데,
     * 그 어긋남은 **아무 신호도 내지 않는다**(`RelationshipLabels`의 KDoc). 그래서 창이
     * 보는 축(나/상대)과 저장 축(캐릭터1/캐릭터2)을 잇는 일을 이 클래스 하나가 든다.
     *
     * @param viewerIsFirst 보고 있는 캐릭터가 이 관계의 캐릭터1인가. **추가 창에서는 늘 참이다**
     *   (새 관계의 캐릭터1이 곧 보고 있는 캐릭터다 — `insertRelationship`이 그렇게 넣는다).
     */
    private inner class LabelSection(
        view: View,
        private val viewerIsFirst: Boolean,
        private val viewerName: String,
        private val pairsInUse: List<RelationshipLabels.Pair>
    ) {
        private val scroll: View = view.findViewById(R.id.scrollLabelSuggestions)
        private val chips: ChipGroup = view.findViewById(R.id.chipsLabelPairs)
        private val layoutMine: TextInputLayout = view.findViewById(R.id.layoutLabelMine)
        private val layoutTheirs: TextInputLayout = view.findViewById(R.id.layoutLabelTheirs)
        private val editMine: AutoCompleteTextView = view.findViewById(R.id.autoCompleteLabelMine)
        private val editTheirs: AutoCompleteTextView = view.findViewById(R.id.autoCompleteLabelTheirs)
        private val swap: View = view.findViewById(R.id.buttonSwapLabels)

        /** 상대 이름 — 추가 창에서는 고르기 전까지 모른다(그때는 '상대'로 둔다). */
        private var otherName: String = getString(R.string.relationship_label_other_placeholder)

        init {
            swap.setOnClickListener {
                val mine = editMine.text?.toString().orEmpty()
                editMine.setText(editTheirs.text?.toString().orEmpty(), false)
                editTheirs.setText(mine, false)
            }
            renderHints()
        }

        /** 저장된 값을 싣는다(편집 창). 추가 창은 부르지 않는다. */
        fun load(relationship: CharacterRelationship) {
            val oriented = RelationshipLabels.orient(
                relationship.labelFrom1, relationship.labelFrom2, viewerIsFirst
            )
            // **filter = false** — `setText(CharSequence)`는 어댑터가 붙은 칸에서 필터를 돌려
            // 드롭다운을 열어 버린다. 창을 열자마자(그리고 칩을 누를 때마다) 목록이 덮이면
            // 그것이 마찰이다(원칙 04). 아래 두 자리도 같은 이유로 같은 모양을 쓴다.
            editMine.setText(oriented.mine, false)
            editTheirs.setText(oriented.theirs, false)
        }

        /** 상대가 정해졌을 때 칸 라벨을 그 이름으로 바꾼다(추가 창의 캐릭터 선택). */
        fun setOtherName(name: String) {
            otherName = name.ifBlank { getString(R.string.relationship_label_other_placeholder) }
            renderHints()
        }

        /**
         * 관계 유형이 정해졌을 때 추천을 다시 짓는다. 칩 한 번 = 양쪽 완성(마찰 1탭).
         *
         * 자동완성 후보도 함께 갈아 끼운다 — 칩에 없는 말은 드롭다운이 든다.
         */
        fun applyType(relationshipType: String?) {
            val context = editMine.context
            val pairs = RelationshipLabels.pairsFor(relationshipType, pairsInUse)
            chips.removeAllViews()
            for (pair in pairs) {
                val chip = Chip(context).apply {
                    text = getFormattedString(
                        R.string.relationship_label_pair_chip, arrayOf(pair.from1, pair.from2)
                    )
                    isCheckable = false
                    setOnClickListener {
                        // 보는 축으로 돌려 넣는다 — 칩의 짝은 저장 축(캐릭터1→2)으로 적혀 있다.
                        val oriented = RelationshipLabels.orient(pair.from1, pair.from2, viewerIsFirst)
                        editMine.setText(oriented.mine, false)
                        editTheirs.setText(oriented.theirs, false)
                    }
                }
                chips.addView(chip)
            }
            scroll.visibility = if (pairs.isEmpty()) View.GONE else View.VISIBLE

            val candidates = RelationshipLabels.candidates(
                relationshipType,
                pairsInUse.flatMap { listOf(it.from1, it.from2) }
            )
            for (field in listOf(editMine, editTheirs)) {
                // 줄 수를 묶는다 — 펼침 단추가 후보 전체를 열면 목록이 창을 통째로 덮었다
                // (실기기 2026.12.04, `setAdapterWithRowLimit`).
                field.setAdapterWithRowLimit(
                    ArrayAdapter(context, android.R.layout.simple_dropdown_item_1line, candidates)
                )
                field.threshold = 1
            }
        }

        /** 지금 적힌 것을 **저장 축**으로 돌려 준다. */
        fun toStorage(): RelationshipLabels.Pair = RelationshipLabels.toStorage(
            editMine.text?.toString(), editTheirs.text?.toString(), viewerIsFirst
        )

        private fun renderHints() {
            layoutMine.hint = getFormattedString(R.string.relationship_label_mine_hint, arrayOf(viewerName))
            layoutTheirs.hint = getFormattedString(R.string.relationship_label_theirs_hint, arrayOf(otherName))
        }
    }

    private fun showAddRelationshipDialog() {
        viewLifecycleOwner.lifecycleScope.launch {
            val allCharacters = viewModel.getAllCharactersList()
            val currentChar = viewModel.getCharacterByIdSuspend(characterId)
            val currentNovelId = currentChar?.novelId
            val otherCharacters = allCharacters.filter { it.id != characterId }

            val context = try { contextGetter() } catch (_: Exception) { return@launch }

            if (otherCharacters.isEmpty()) {
                Toast.makeText(context, getString(R.string.no_other_characters), Toast.LENGTH_SHORT).show()
                return@launch
            }

            // 같은 작품 캐릭터를 상단에, 나머지는 작품명과 함께 표시
            val novels = viewModel.getAllNovelsList()
            val novelMap = novels.associate { it.id to it.title }
            val sorted = otherCharacters.sortedWith(compareBy<Character> {
                if (it.novelId == currentNovelId && currentNovelId != null) 0 else 1
            }.thenBy { it.name })
            val charDisplayNames = sorted.map { char ->
                val novelName = char.novelId?.let { novelMap[it] }
                if (novelName != null && char.novelId != currentNovelId) "${char.name} ($novelName)"
                else char.name
            }
            val typeNames = viewModel.getRelationshipTypesForCharacter(characterId).toTypedArray()
            val labelPairsInUse = viewModel.getRelationshipLabelPairsInUse()
            val dialogView = LayoutInflater.from(context).inflate(R.layout.dialog_relationship_edit, null)

            // AutoCompleteTextView 설정
            val layoutCharSearch = dialogView.findViewById<TextInputLayout>(R.id.layoutCharacterSearch)
            val autoComplete = dialogView.findViewById<AutoCompleteTextView>(R.id.autoCompleteCharacter)
            val textTargetName = dialogView.findViewById<TextView>(R.id.textTargetCharacterName)
            val spinnerType = dialogView.findViewById<android.widget.Spinner>(R.id.spinnerRelType)
            val editDesc = dialogView.findViewById<TextInputEditText>(R.id.editRelDescription)
            val sliderIntensity = dialogView.findViewById<Slider>(R.id.sliderIntensity)
            val textIntensityValue = dialogView.findViewById<TextView>(R.id.textIntensityValue)
            val checkBidirectional = dialogView.findViewById<MaterialCheckBox>(R.id.checkBidirectional)

            // 추가 모드: AutoComplete 표시, 편집 모드 텍스트 숨김
            textTargetName.visibility = View.GONE
            layoutCharSearch.visibility = View.VISIBLE

            val charAdapter = ArrayAdapter(context, android.R.layout.simple_dropdown_item_1line, charDisplayNames)
            autoComplete.setAdapterWithRowLimit(charAdapter)
            autoComplete.threshold = 1

            // 호칭 — 추가 창의 새 관계는 보고 있는 캐릭터가 캐릭터1이다(아래 insert가 그렇게 넣는다).
            val labels = LabelSection(
                dialogView, viewerIsFirst = true,
                viewerName = currentChar?.name.orEmpty()
                    .ifBlank { getString(R.string.relationship_label_other_placeholder) },
                pairsInUse = labelPairsInUse
            )
            labels.applyType(typeNames.firstOrNull())
            // 유형을 고르면 추천이 그 유형의 어휘로 바뀐다.
            spinnerType.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                    labels.applyType(typeNames.getOrNull(position))
                }
                override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
            }

            spinnerType.adapter = ArrayAdapter(
                context, android.R.layout.simple_spinner_item, typeNames
            ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }

            sliderIntensity.addOnChangeListener { _, value, _ ->
                textIntensityValue.text = value.toInt().toString()
            }

            var selectedCharIndex = -1
            autoComplete.setOnItemClickListener { _, _, position, _ ->
                // position은 필터링된 어댑터 내 위치 → 원본 리스트에서 인덱스를 찾아야 함
                val selectedName = charAdapter.getItem(position) ?: return@setOnItemClickListener
                selectedCharIndex = charDisplayNames.indexOf(selectedName)
                // 호칭 칸의 라벨이 '상대'가 아니라 그 사람 이름을 말하게 한다(방향을 읽는 데
                // 생각이 들지 않게 — 뒤집히면 신호가 없는 자리라 이름이 곧 검산이다).
                sorted.getOrNull(selectedCharIndex)?.let { labels.setOtherName(it.name) }
            }
            // 텍스트 변경 시 이전 선택을 무효화하여, 직접 입력 시 올바른 매칭이 이루어지도록 함
            autoComplete.addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    selectedCharIndex = -1
                }
                override fun afterTextChanged(s: android.text.Editable?) {}
            })

            // B-28: 상대 미매칭도, 중복 관계도 창을 닫아 버려서 고른 유형·설명·강도가 사라졌다.
            // 중복 판정은 비동기라 닫힘이 판정보다 **먼저** 왔다 — 이제 판정을 받고 나서 닫는다.
            val dialog = MaterialAlertDialogBuilder(context)
                .setTitle(getString(R.string.add_relationship))
                .setView(dialogView)
                .setPositiveButton(getString(R.string.save), null)
                .setNegativeButton(getString(R.string.cancel), null)
                .create()

            var saving = false
            dialog.setValidatedPositiveButton {
                if (saving) return@setValidatedPositiveButton false
                // AutoComplete에서 텍스트로 직접 입력한 경우 매칭 시도
                if (selectedCharIndex < 0) {
                    val typed = autoComplete.text.toString().trim()
                    selectedCharIndex = charDisplayNames.indexOfFirst {
                        it.equals(typed, ignoreCase = true)
                    }
                }
                if (selectedCharIndex < 0 || selectedCharIndex >= sorted.size) {
                    // 종전 문구는 '다른 캐릭터가 없습니다'였는데 실제 사유는 '적은 이름이 목록에 없다'다.
                    layoutCharSearch.showInlineError(getString(R.string.relationship_target_not_found))
                    return@setValidatedPositiveButton false
                }

                val selectedType = typeNames[spinnerType.selectedItemPosition]
                val desc = editDesc.text.toString().trim()
                val intensity = sliderIntensity.value.toInt()
                val bidirectional = checkBidirectional.isChecked
                val otherChar = sorted[selectedCharIndex]

                saving = true
                viewLifecycleOwner.lifecycleScope.launch {
                    // finally로 되돌린다 — 조회가 예외로 끝나면 잠금이 남아 창이 영영 반응하지 않는다.
                    val alreadyExists = try {
                        val existingRels = viewModel.getRelationshipsForCharacterList(characterId)
                        existingRels.any {
                            ((it.characterId1 == characterId && it.characterId2 == otherChar.id) ||
                            (it.characterId1 == otherChar.id && it.characterId2 == characterId)) &&
                            it.relationshipType == selectedType
                        }
                    } finally {
                        saving = false
                    }
                    if (alreadyExists) {
                        // 창을 살려 둔다 — 상대는 그대로 두고 유형만 바꿔 다시 저장할 수 있다.
                        layoutCharSearch.showInlineError(getString(R.string.relationship_already_exists))
                        return@launch
                    }
                    val labelPair = labels.toStorage()
                    viewModel.insertRelationship(
                        CharacterRelationship(
                            characterId1 = characterId,
                            characterId2 = otherChar.id,
                            relationshipType = selectedType,
                            description = desc,
                            intensity = intensity,
                            isBidirectional = bidirectional,
                            // 빈 호칭은 null로 담는다 — 빈 글자와 null이 같은 뜻인 칸을 두 모양으로
                            // 저장하면 왕복·비교가 자리마다 갈린다(엑셀의 «열 없음 ≠ 빈칸»과 같은 부류).
                            labelFrom1 = labelPair.from1.ifBlank { null },
                            labelFrom2 = labelPair.from2.ifBlank { null }
                        )
                    )
                    // 중단 뒤라 뷰가 사라졌을 수 있다 — 윈도우 분리 예외를 무해화한다.
                    dialog.dismissSafely()
                }
                // 저장 여부는 위 코루틴이 정한다 — 여기서 닫으면 중복 판정을 받을 창이 사라진다.
                false
            }
            dialog.show()
        }
    }

    private fun showRelationshipOptionsDialog(item: RelationshipDisplayItem) {
        val context = try { contextGetter() } catch (_: Exception) { return }
        val options = arrayOf(
            getString(R.string.relationship_options_edit),
            getString(R.string.relationship_changes_title),
            getString(R.string.relationship_options_delete)
        )
        MaterialAlertDialogBuilder(context)
            .setTitle(getFormattedString(R.string.relationship_title_format, arrayOf(item.otherCharacterName, item.relationshipType)))
            .setItems(options) { _, which ->
                when (which) {
                    0 -> showEditRelationshipDialog(item)
                    1 -> showRelationshipChangesDialog(item)
                    2 -> confirmDeleteRelationship(item)
                }
            }
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
    }

    private fun showEditRelationshipDialog(item: RelationshipDisplayItem) {
        viewLifecycleOwner.lifecycleScope.launch {
            val relationship = viewModel.getRelationshipById(item.relationshipId) ?: return@launch
            val context = try { contextGetter() } catch (_: Exception) { return@launch }

            val typeNames = viewModel.getRelationshipTypesForCharacter(characterId).toTypedArray()
            val labelPairsInUse = viewModel.getRelationshipLabelPairsInUse()
            val viewerName = viewModel.getCharacterByIdSuspend(characterId)?.name.orEmpty()
            val dialogView = LayoutInflater.from(context).inflate(R.layout.dialog_relationship_edit, null)

            // 편집 모드: 대상 캐릭터 읽기 전용
            val layoutCharSearch = dialogView.findViewById<TextInputLayout>(R.id.layoutCharacterSearch)
            val textTargetName = dialogView.findViewById<TextView>(R.id.textTargetCharacterName)
            val spinnerType = dialogView.findViewById<android.widget.Spinner>(R.id.spinnerRelType)
            val editDesc = dialogView.findViewById<TextInputEditText>(R.id.editRelDescription)
            val sliderIntensity = dialogView.findViewById<Slider>(R.id.sliderIntensity)
            val textIntensityValue = dialogView.findViewById<TextView>(R.id.textIntensityValue)
            val checkBidirectional = dialogView.findViewById<MaterialCheckBox>(R.id.checkBidirectional)

            layoutCharSearch.visibility = View.GONE
            textTargetName.visibility = View.VISIBLE
            textTargetName.text = item.otherCharacterName

            // **스피너가 저장된 유형을 표현할 수 있어야 한다**(`SpinnerChoice`) — 목록에 없는
            // 유형(엑셀로 들여온 것 · 세계관 목록에서 지운 것)이면 끼워 넣고 그 자리를 고른다.
            // 종전에는 못 찾으면 0번에 선 채였고 [저장]이 그 자리를 그대로 읽어,
            // **설명만 고치러 온 사용자가 관계 유형을 잃었다**(고지도 없었다).
            val typeChoice = com.novelcharacter.app.util.SpinnerChoice
                .resolve(typeNames.toList(), relationship.relationshipType)
            spinnerType.adapter = ArrayAdapter(
                context, android.R.layout.simple_spinner_item, typeChoice.items
            ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }

            // 현재 값으로 초기화
            if (typeChoice.index >= 0) spinnerType.setSelection(typeChoice.index)
            editDesc.setText(relationship.description)
            sliderIntensity.value = relationship.intensity.toFloat().coerceIn(1f, 10f)
            textIntensityValue.text = relationship.intensity.toString()
            checkBidirectional.isChecked = relationship.isBidirectional

            sliderIntensity.addOnChangeListener { _, value, _ ->
                textIntensityValue.text = value.toInt().toString()
            }

            // 호칭 — **방향은 저장된 행이 정한다.** 보고 있는 캐릭터가 캐릭터2인 관계도 있으므로
            // (관계는 쌍마다 한 행이다) 그 판정을 창이 추측하지 않고 행에서 읽는다.
            val labels = LabelSection(
                dialogView,
                viewerIsFirst = relationship.characterId1 == characterId,
                viewerName = viewerName.ifBlank { getString(R.string.relationship_label_other_placeholder) },
                pairsInUse = labelPairsInUse
            )
            labels.applyType(relationship.relationshipType)
            labels.setOtherName(item.otherCharacterName)
            labels.load(relationship)
            spinnerType.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                    labels.applyType(typeChoice.items.getOrNull(position))
                }
                override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
            }

            MaterialAlertDialogBuilder(context)
                .setTitle(getString(R.string.edit_relationship))
                .setView(dialogView)
                .setPositiveButton(getString(R.string.save)) { _, _ ->
                    val selectedType = typeChoice.items.getOrNull(spinnerType.selectedItemPosition)
                        ?: relationship.relationshipType
                    val desc = editDesc.text.toString().trim()
                    val intensity = sliderIntensity.value.toInt()
                    val bidirectional = checkBidirectional.isChecked

                    val labelPair = labels.toStorage()
                    viewModel.updateRelationship(
                        relationship.copy(
                            relationshipType = selectedType,
                            description = desc,
                            intensity = intensity,
                            isBidirectional = bidirectional,
                            labelFrom1 = labelPair.from1.ifBlank { null },
                            labelFrom2 = labelPair.from2.ifBlank { null }
                        )
                    )
                }
                .setNegativeButton(getString(R.string.cancel), null)
                .show()
        }
    }

    private fun showRelationshipChangesDialog(item: RelationshipDisplayItem) {
        viewLifecycleOwner.lifecycleScope.launch {
            val changes = viewModel.getRelationshipChangesList(item.relationshipId)
            val context = try { contextGetter() } catch (_: Exception) { return@launch }

            if (changes.isEmpty()) {
                // 변화 없으면 바로 추가 다이얼로그
                MaterialAlertDialogBuilder(context)
                    .setTitle(getString(R.string.relationship_changes_title))
                    .setMessage(getString(R.string.no_relationship_changes))
                    .setPositiveButton(getString(R.string.add_relationship_change)) { _, _ ->
                        showAddRelationshipChangeDialog(item.relationshipId)
                    }
                    .setNegativeButton(getString(R.string.cancel), null)
                    .show()
                return@launch
            }

            // 변화 목록 표시
            val changeLabels = changes.sortedBy { it.year }.map { change ->
                val eventInfo = if (change.eventId != null) " [사건 연결됨]" else ""
                "${change.year}년: ${change.relationshipType} (강도 ${change.intensity})$eventInfo"
            }.toTypedArray()

            MaterialAlertDialogBuilder(context)
                .setTitle(getString(R.string.relationship_changes_title))
                .setItems(changeLabels) { _, which ->
                    showEditRelationshipChangeDialog(changes.sortedBy { it.year }[which])
                }
                .setPositiveButton(getString(R.string.add_relationship_change)) { _, _ ->
                    showAddRelationshipChangeDialog(item.relationshipId)
                }
                .setNegativeButton(getString(R.string.cancel), null)
                .show()
        }
    }

    private fun showAddRelationshipChangeDialog(relationshipId: Long) {
        viewLifecycleOwner.lifecycleScope.launch {
            val context = try { contextGetter() } catch (_: Exception) { return@launch }
            val typeNames = viewModel.getRelationshipTypesForCharacter(characterId).toTypedArray()

            // 연결 가능한 사건 목록 로드
            val character = viewModel.getCharacterByIdSuspend(characterId)
            val events = if (character?.novelId != null) {
                viewModel.getEventsForNovelList(character.novelId)
            } else emptyList()

            val dialogView = LayoutInflater.from(context).inflate(R.layout.dialog_relationship_change_edit, null)
            val layoutYear = dialogView.findViewById<TextInputLayout>(R.id.layoutChangeYear)
            val editYear = dialogView.findViewById<TextInputEditText>(R.id.editYear)
            val spinnerType = dialogView.findViewById<android.widget.Spinner>(R.id.spinnerChangeType)
            val editDesc = dialogView.findViewById<TextInputEditText>(R.id.editChangeDescription)
            val slider = dialogView.findViewById<Slider>(R.id.sliderChangeIntensity)
            val textValue = dialogView.findViewById<TextView>(R.id.textChangeIntensityValue)
            val checkBi = dialogView.findViewById<MaterialCheckBox>(R.id.checkChangeBidirectional)
            val spinnerEvent = dialogView.findViewById<android.widget.Spinner>(R.id.spinnerLinkedEvent)

            spinnerType.adapter = ArrayAdapter(context, android.R.layout.simple_spinner_item, typeNames)
                .also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }

            // 사건 스피너 (첫 항목: "없음")
            val eventLabels = mutableListOf(getString(R.string.rel_change_no_event))
            events.forEach { eventLabels.add("${it.description} (${it.year}년)") }
            spinnerEvent.adapter = ArrayAdapter(context, android.R.layout.simple_spinner_item, eventLabels)
                .also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }

            slider.addOnChangeListener { _, value, _ -> textValue.text = value.toInt().toString() }

            // S-12: 연도 검증 실패가 입력 전체를 무통보 폐기하지 않게 — 자동 닫힘을 막고
            // 인라인 오류로 교정 경로를 준다(검증→알림→교정). 성공 시에만 저장·닫힘.
            val dialog = MaterialAlertDialogBuilder(context)
                .setTitle(getString(R.string.add_relationship_change))
                .setView(dialogView)
                .setPositiveButton(getString(R.string.save), null)
                .setNegativeButton(getString(R.string.cancel), null)
                .create()
            dialog.setValidatedPositiveButton {
                val year = validateChangeYear(editYear, layoutYear) ?: return@setValidatedPositiveButton false
                val type = typeNames[spinnerType.selectedItemPosition]
                val desc = editDesc.text.toString().trim()
                val intensity = slider.value.toInt()
                val bidirectional = checkBi.isChecked
                val eventIdx = spinnerEvent.selectedItemPosition
                val eventId = if (eventIdx > 0 && eventIdx <= events.size) events[eventIdx - 1].id else null

                viewModel.insertRelationshipChange(
                    CharacterRelationshipChange(
                        relationshipId = relationshipId,
                        year = year,
                        relationshipType = type,
                        description = desc,
                        intensity = intensity,
                        isBidirectional = bidirectional,
                        eventId = eventId
                    )
                )
                true
            }
            dialog.show()
        }
    }

    /**
     * 연도 파싱 — 실패 시 인라인 오류를 걸고 null(다이얼로그 유지, 입력 보존 — S-12).
     * 오류 표시·해제는 `showInlineError`가 단일 소스다(B-28) — 여기서 TextWatcher를 다시 짜지 않는다.
     */
    private fun validateChangeYear(editYear: TextInputEditText, layoutYear: TextInputLayout): Int? {
        val yearText = editYear.text.toString().trim()
        val year = yearText.toIntOrNull()
        if (year == null) {
            layoutYear.showInlineError(
                getString(if (yearText.isEmpty()) R.string.year_required else R.string.enter_valid_year)
            )
        }
        return year
    }

    /** 다른 화면이 고른 관계 변화를 연다. @return 그 기록이 아직 있는가. */
    suspend fun openChange(changeId: Long): Boolean {
        showEditRelationshipChangeDialog(viewModel.getRelationshipChange(changeId) ?: return false)
        return true
    }

    private fun showEditRelationshipChangeDialog(change: CharacterRelationshipChange) {
        viewLifecycleOwner.lifecycleScope.launch {
            val context = try { contextGetter() } catch (_: Exception) { return@launch }
            val typeNames = viewModel.getRelationshipTypesForCharacter(characterId).toTypedArray()

            val character = viewModel.getCharacterByIdSuspend(characterId)
            val events = if (character?.novelId != null) {
                viewModel.getEventsForNovelList(character.novelId)
            } else emptyList()

            val dialogView = LayoutInflater.from(context).inflate(R.layout.dialog_relationship_change_edit, null)
            val layoutYear = dialogView.findViewById<TextInputLayout>(R.id.layoutChangeYear)
            val editYear = dialogView.findViewById<TextInputEditText>(R.id.editYear)
            val spinnerType = dialogView.findViewById<android.widget.Spinner>(R.id.spinnerChangeType)
            val editDesc = dialogView.findViewById<TextInputEditText>(R.id.editChangeDescription)
            val slider = dialogView.findViewById<Slider>(R.id.sliderChangeIntensity)
            val textValue = dialogView.findViewById<TextView>(R.id.textChangeIntensityValue)
            val checkBi = dialogView.findViewById<MaterialCheckBox>(R.id.checkChangeBidirectional)
            val spinnerEvent = dialogView.findViewById<android.widget.Spinner>(R.id.spinnerLinkedEvent)

            // 유형 — 관계 편집 창과 같은 규칙(목록에 없는 유형도 표현한다).
            val typeChoice = com.novelcharacter.app.util.SpinnerChoice
                .resolve(typeNames.toList(), change.relationshipType)
            spinnerType.adapter = ArrayAdapter(context, android.R.layout.simple_spinner_item, typeChoice.items)
                .also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }

            // 사건 — **id가 진실이고 라벨은 그 옆에 선다.** 위치 산수(`idx - 1`)로 읽던 종전
            // 코드는 *스피너가 못 그린 것*과 *사용자가 '없음'을 고른 것*을 같은 값으로 만들었다:
            // 연결된 사건이 이 작품 밖이면(캐릭터의 작품이 바뀌었거나 다른 작품의 사건이면)
            // 목록에 없어 0번에 선 채였고, [저장]이 그 자리를 읽어 **손대지 않은 연결을 끊었다.**
            val eventChoice = com.novelcharacter.app.util.SpinnerChoice
                .resolve(listOf<Long?>(null) + events.map { it.id }, change.eventId)
            val eventLabels = eventChoice.items.map { id ->
                if (id == null) getString(R.string.rel_change_no_event)
                else events.firstOrNull { it.id == id }?.let { "${it.description} (${it.year}년)" }
                    ?: getFormattedString(R.string.rel_change_event_outside, arrayOf(id))
            }
            spinnerEvent.adapter = ArrayAdapter(context, android.R.layout.simple_spinner_item, eventLabels)
                .also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }

            // 기존 값 세팅
            editYear.setText(change.year.toString())
            if (typeChoice.index >= 0) spinnerType.setSelection(typeChoice.index)
            editDesc.setText(change.description)
            slider.value = change.intensity.toFloat().coerceIn(1f, 10f)
            textValue.text = change.intensity.toString()
            checkBi.isChecked = change.isBidirectional

            // 연결된 사건 선택 — 목록 밖 사건이면 위에서 끼워 넣은 자리다.
            if (eventChoice.index >= 0) spinnerEvent.setSelection(eventChoice.index)

            slider.addOnChangeListener { _, value, _ -> textValue.text = value.toInt().toString() }

            // S-12: 추가 다이얼로그와 같은 검증 구조 — 한쪽만 고치면 방편식 패치다.
            val dialog = MaterialAlertDialogBuilder(context)
                .setTitle(getString(R.string.edit_relationship_change))
                .setView(dialogView)
                .setPositiveButton(getString(R.string.save), null)
                // 편집창의 중립 [삭제]도 한 단계를 더 거친다 — 이 삭제는 휴지통을 지나지
                // 않으므로 즉시 삭제는 되돌릴 길이 없다(형제 자리 `DuelMatchesFragment`와 같은 모양).
                .setNeutralButton(getString(R.string.delete)) { _, _ ->
                    confirmDeleteRelationshipChange(change)
                }
                .setNegativeButton(getString(R.string.cancel), null)
                .create()
            dialog.setValidatedPositiveButton {
                val year = validateChangeYear(editYear, layoutYear) ?: return@setValidatedPositiveButton false
                val type = typeChoice.items.getOrNull(spinnerType.selectedItemPosition)
                    ?: change.relationshipType
                val desc = editDesc.text.toString().trim()
                val intensity = slider.value.toInt()
                val bidirectional = checkBi.isChecked
                // 고른 자리가 곧 id다 — 산수로 되짚지 않는다(0번이 `null` = 없음).
                val eventId = eventChoice.items.getOrNull(spinnerEvent.selectedItemPosition)

                viewModel.updateRelationshipChange(
                    change.copy(
                        year = year,
                        relationshipType = type,
                        description = desc,
                        intensity = intensity,
                        isBidirectional = bidirectional,
                        eventId = eventId
                    )
                )
                true
            }
            dialog.show()
        }
    }

    /**
     * 관계 변화 하나를 지우기 전 확인 — **저장소에서 이 삭제만 확인 없이 즉시 돌고 있었다.**
     * 휴지통을 지나지 않는 삭제라 되돌릴 길이 없으므로, 그 사실을 말하는 것이 R-4다.
     */
    private fun confirmDeleteRelationshipChange(change: CharacterRelationshipChange) {
        val context = try { contextGetter() } catch (_: Exception) { return }
        MaterialAlertDialogBuilder(context)
            .setIcon(R.drawable.ic_warning)
            .setTitle(getString(R.string.rel_change_delete_title))
            .setMessage(getString(R.string.rel_change_delete_confirm))
            .setPositiveButton(getString(R.string.delete)) { _, _ ->
                viewModel.deleteRelationshipChange(change)
            }
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
    }

    /**
     * 관계 삭제 확인 — **함께 사라지는 것을 센 뒤에 묻는다** (R-4).
     *
     * 관계를 지우면 그 관계에 쌓인 관계 변화가 CASCADE로 함께 사라지는데 종전 문구는
     * 그것도, 휴지통을 지나지 않는다는 것도 말하지 않았다. 세는 장치는 이 파일이
     * 이미 `showRelationshipChangesDialog`에서 쓰는 그것이다.
     */
    private fun confirmDeleteRelationship(item: RelationshipDisplayItem) {
        viewLifecycleOwner.lifecycleScope.launch {
            val changeCount = viewModel.getRelationshipChangesList(item.relationshipId).size
            // 컨텍스트는 **정지점 뒤에** 잡는다 — 기다리는 사이에 화면이 사라질 수 있다.
            val context = try { contextGetter() } catch (_: Exception) { return@launch }
            val message = if (changeCount > 0) {
                getFormattedString(R.string.confirm_delete_relationship_changes, arrayOf(changeCount))
            } else {
                getString(R.string.confirm_delete_relationship)
            }
            MaterialAlertDialogBuilder(context)
                .setIcon(R.drawable.ic_warning)
                .setTitle(getFormattedString(R.string.relationship_title_format, arrayOf(item.otherCharacterName, item.relationshipType)))
                .setMessage(message)
                .setPositiveButton(getString(R.string.delete)) { _, _ ->
                    viewModel.deleteRelationshipById(item.relationshipId)
                }
                .setNegativeButton(getString(R.string.cancel), null)
                .show()
        }
    }
}
